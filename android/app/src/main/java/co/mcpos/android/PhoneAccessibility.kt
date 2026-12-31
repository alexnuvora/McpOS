package co.mcpos.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit local session approval and active package boundary. */
class PhoneAccessibility: AccessibilityService() {
    companion object {
        @Volatile internal var instance:PhoneAccessibility?=null
    }
    private val main=Handler(Looper.getMainLooper())
    override fun onServiceConnected(){super.onServiceConnected();instance=this}
    override fun onAccessibilityEvent(event:AccessibilityEvent?){}
    private var previousKeyboardMode:Int?=null
    internal fun restoreKeyboardMode(){
        val previous=previousKeyboardMode?:return
        previousKeyboardMode=null
        runCatching{
            val controller=softKeyboardController
            if(controller.showMode==SHOW_MODE_HIDDEN)controller.setShowMode(previous)
        }
    }
    override fun onInterrupt(){restoreKeyboardMode();if(instance===this)instance=null}
    override fun onDestroy(){restoreKeyboardMode();if(instance===this)instance=null;super.onDestroy()}
    private fun protectedNode(node:AccessibilityNodeInfo):Boolean{
        if(node.isPassword)return true
        if(!node.isEditable && AutoPolicy.sensitiveStaticLabel(node.text?.toString().orEmpty()))return true
        if(Build.VERSION.SDK_INT>=34 && node.isAccessibilityDataSensitive)return true
        val type=node.inputType and 0xfff
        if(type==129 || type==145 || type==225 || type==18)return true
        val label=(node.viewIdResourceName.orEmpty()+" "+(node.contentDescription?.toString() ?: "")+" "+(node.hintText?.toString() ?: "")).lowercase()
        return listOf("password","passcode","pin code","pincode","security code","verification code","one-time code","otp","payment card","credit card","card number","cvv","cvc","biometric").any{label.contains(it)}
    }
    private fun treeRejection(root:AccessibilityNodeInfo):String? {
        var visited=0
        fun scan(n:AccessibilityNodeInfo,depth:Int):String? {
            if(++visited>500 || depth>32)return "Target accessibility tree limit reached; no action performed."
            if(protectedNode(n))return "Target contains protected content; no action performed."
            for(i in 0 until n.childCount){
                val c=n.getChild(i)?:continue
                try{scan(c,depth+1)?.let{return it}}finally{c.recycle()}
            }
            return null
        }
        return scan(root,0)
    }
    // Reasons are fixed strings only. Never include labels, text or other screen contents.
    private fun rootFor(s:ControlSession,r:LocalRequest,rejected:(String)->Unit={}):AccessibilityNodeInfo? {
        fun fail(reason:String):AccessibilityNodeInfo? { rejected(reason);return null }
        val pkg=r.payload.optString("package")
        if(!s.valid(r)||!s.allowedPackage(pkg)||instance!==this)return fail("Local permission unavailable.")
        return try {
            val ws=windows
            try {
                val states=ws.map{window->
                    val node=window.root
                    try{AutoPolicy.Window(window.id,window.type,window.isActive,window.isFocused,node?.packageName?.toString())}
                    finally{node?.recycle()}
                }
                val id=AutoPolicy.appWindow(states,pkg)?:return fail("Target app not active or window focus is ambiguous.")
                val root=ws.singleOrNull{it.id==id}?.root?:return fail("Target window unavailable.")
                var keep=false
                try {
                    if(root.packageName?.toString()!=pkg)return fail("Target app not active or window focus is ambiguous.")
                    treeRejection(root)?.let{return fail(it)}
                    keep=true
                    root
                }finally{if(!keep)root.recycle()}
            }finally{ws.forEach{it.recycle()}}
        }catch(_:Exception){fail("Target window unavailable.")}
    }
    private fun bounds(node:AccessibilityNodeInfo)=Rect().also{node.getBoundsInScreen(it)}
    private fun validFocusedEditor(n:AccessibilityNodeInfo,root:AccessibilityNodeInfo,pkg:String):Boolean =
        n.isFocused&&n.isEditable&&n.isEnabled&&n.isVisibleToUser&&!protectedNode(n)&&
            n.packageName?.toString()==pkg&&n.windowId==root.windowId
    private fun focusedEditor(root:AccessibilityNodeInfo,pkg:String):AccessibilityNodeInfo?{
        val direct=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if(direct!=null){
            if(validFocusedEditor(direct,root,pkg))return direct
            direct.recycle()
        }
        // Some virtual web nodes expose input focus through their tree flag but not findFocus.
        var match:AccessibilityNodeInfo?=null
        var ambiguous=false
        var visited=0
        fun scan(n:AccessibilityNodeInfo,depth:Int){
            if(++visited>500||depth>32){ambiguous=true;return}
            if(validFocusedEditor(n,root,pkg)){
                if(match!=null){ambiguous=true;return}
                match=AccessibilityNodeInfo.obtain(n)
            }
            for(i in 0 until n.childCount){
                if(ambiguous)return
                val child=n.getChild(i)?:continue
                try{scan(child,depth+1)}finally{child.recycle()}
            }
        }
        scan(root,0)
        if(ambiguous){match?.recycle();return null}
        return match
    }
    private fun hideKeyboardForRecovery():Boolean{
        if(previousKeyboardMode!=null)return false
        val ws=windows
        val visible=try{ws.any{it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD}}finally{ws.forEach{it.recycle()}}
        if(!visible)return false
        return runCatching{
            val controller=softKeyboardController
            val mode=controller.showMode
            if(mode==SHOW_MODE_HIDDEN)return@runCatching false
            previousKeyboardMode=mode
            if(!controller.setShowMode(SHOW_MODE_HIDDEN)){previousKeyboardMode=null;false}else true
        }.getOrElse{restoreKeyboardMode();false}
    }
    @android.annotation.TargetApi(33)
    private fun nativeBrowserText(s:ControlSession,r:LocalRequest,windowId:Int,text:String,done:(Boolean,String?)->Unit){
        val pkg=r.payload.optString("package")
        fun fail(reason:String){done(false,"Native browser input "+reason)}
        if(!s.browserInputAllowed(r)||pkg!="com.sec.android.app.sbrowser"){fail("permission denied");return}
        val im=getInputMethod()
        if(im==null){fail("method missing");return}
        if(!im.getCurrentInputStarted()){fail("not started");return}
        val info=im.getCurrentInputEditorInfo()
        if(info==null){fail("editor info missing");return}
        if(info.packageName!=pkg){fail("package mismatch");return}
        if(!AutoPolicy.browserEditorAllowed(pkg,info.inputType,info.imeOptions,listOfNotNull(info.fieldName,info.hintText,info.label).joinToString(" "))){fail("editor policy rejected");return}
        val connection=im.getCurrentInputConnection()
        if(connection==null){fail("connection missing");return}
        val editor=object:BrowserTextReplacement.Editor {
            override fun current():Boolean {
                val root=rootFor(s,r)
                val same=try{root!=null&&root.windowId==windowId}finally{root?.recycle()}
                return same&&s.browserInputAllowed(r)&&im.getCurrentInputStarted()&&im.getCurrentInputEditorInfo()===info&&
                    info.packageName==pkg&&AutoPolicy.browserEditorAllowed(pkg,info.inputType,info.imeOptions,
                        listOfNotNull(info.fieldName,info.hintText,info.label).joinToString(" "))
            }
            override fun sample():BrowserTextReplacement.Sample? {
                val sample=connection.getSurroundingText(BrowserTextReplacement.LIMIT+1,BrowserTextReplacement.LIMIT+1,0)
                    ?:connection.getSurroundingText(1,1,0)?.takeIf{
                        it.offset==0&&it.selectionStart==0&&it.selectionEnd==0&&it.text.isEmpty()
                    }?:return null
                return BrowserTextReplacement.Sample(sample.text.toString(),sample.offset,sample.selectionStart,sample.selectionEnd)
            }
            override fun select(start:Int,end:Int){connection.setSelection(start,end)}
            override fun commit(text:String){connection.commitText(text,1,null)}
        }
        when(BrowserTextReplacement.replace(editor,text)){
            BrowserTextReplacement.Outcome.UNAVAILABLE -> {fail("editor changed");return}
            BrowserTextReplacement.Outcome.SAMPLE_UNAVAILABLE -> {fail("sample missing");return}
            BrowserTextReplacement.Outcome.SAMPLE_INCOMPLETE -> {fail("sample incomplete");return}
            BrowserTextReplacement.Outcome.SELECTION_CHANGED -> {done(false,"Native browser input selection could not be confirmed; no text dispatched.");return}
            BrowserTextReplacement.Outcome.DISPATCH_UNCERTAIN -> {done(false,"Native browser input dispatch uncertain; do not replay.");return}
            BrowserTextReplacement.Outcome.DISPATCHED -> Unit
        }
        main.postDelayed({
            val verified=runCatching{BrowserTextReplacement.verified(editor,text)}.getOrDefault(false)
            done(verified,null)
        },400)
    }
    @android.annotation.TargetApi(33)
    private fun pressVisibleKey(s:ControlSession,r:LocalRequest,windowId:Int,key:String,text:String):String?{
        val pkg=r.payload.optString("package")
        val labels=AutoPolicy.keyboardLabels(key,text)
        if(!s.visibleKeyboardAllowed(r)||pkg!="com.sec.android.app.sbrowser"||labels.isEmpty())
            return "Keyboard key action is not approved or invalid."
        val im=getInputMethod()
        val info=im?.getCurrentInputEditorInfo()
        fun editorSafe():Boolean = im!=null&&info!=null&&im.getCurrentInputStarted()&&
            im.getCurrentInputEditorInfo()===info&&info.packageName==pkg&&
            AutoPolicy.browserEditorAllowed(pkg,info.inputType,info.imeOptions,listOfNotNull(info.fieldName,info.hintText,info.label).joinToString(" "))
        if(!editorSafe())return "Keyboard editor is unavailable or sensitive."
        val selected=android.provider.Settings.Secure.getString(contentResolver,android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore("/")
        if(selected!="com.samsung.android.honeyboard")return "Keyboard window is not the supported selected Samsung keyboard."
        val ws=windows
        try{
            val candidates=ws.filter{it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD}
            if(candidates.size!=1)return "Keyboard window is unavailable or ambiguous."
            val keyboard=candidates.single()
            val keyboardRoot=keyboard.root?:return "Keyboard window has no accessible controls."
            var match:AccessibilityNodeInfo?=null
            var ambiguous=false
            var visited=0
            val keyboardBounds=Rect().also{keyboard.getBoundsInScreen(it)}
            fun validKey(n:AccessibilityNodeInfo):Boolean =
                n.packageName?.toString()==selected&&n.windowId==keyboard.id&&!protectedNode(n)&&
                    keyboardBounds.contains(bounds(n))&&!bounds(n).isEmpty&&
                    AutoPolicy.recognisedKeyboardButton(n.text?.toString().orEmpty(),n.contentDescription?.toString().orEmpty(),
                        n.className?.toString().orEmpty(),n.isEnabled,n.isVisibleToUser,n.isClickable,labels)
            fun scan(n:AccessibilityNodeInfo,depth:Int){
                if(++visited>500||depth>24){ambiguous=true;return}
                if(validKey(n)){
                    if(match!=null){ambiguous=true;return}
                    match=AccessibilityNodeInfo.obtain(n)
                }
                for(i in 0 until n.childCount){
                    if(ambiguous)return
                    val child=n.getChild(i)?:continue
                    try{scan(child,depth+1)}finally{child.recycle()}
                }
            }
            try{
                if(keyboardRoot.packageName?.toString()!=selected)return "Keyboard window package mismatch."
                scan(keyboardRoot,0)
                val node=match
                if(ambiguous||node==null)return "Keyboard key is unavailable or ambiguous."
                val active=rootFor(s,r)
                val same=try{active!=null&&active.windowId==windowId}finally{active?.recycle()}
                if(!same||!s.visibleKeyboardAllowed(r)||!editorSafe()||!node.refresh()||!validKey(node))
                    return "Keyboard editor or key changed before dispatch."
                if(!node.performAction(AccessibilityNodeInfo.ACTION_CLICK))return "Keyboard dispatch failed."
                return null
            }finally{match?.recycle();keyboardRoot.recycle()}
        }finally{ws.forEach{it.recycle()}}
    }
    private fun snapshot(root:AccessibilityNodeInfo):JSONObject{
        val items=JSONArray()
        var visited=0
        fun visit(n:AccessibilityNodeInfo,depth:Int){
            if(++visited>180||depth>20||items.length()>=80)return
            if(n.isVisibleToUser && !protectedNode(n)){
                val b=bounds(n)
                val item=JSONObject().put("class",n.className?.toString()?.take(100)).put("clickable",n.isClickable).put("editable",n.isEditable)
                    .put("scrollable",n.isScrollable).put("enabled",n.isEnabled).put("focused",n.isFocused).put("set_text_supported",n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_SET_TEXT}).put("bounds",JSONArray(listOf(b.left,b.top,b.right,b.bottom)))
                if(!n.isEditable)item.put("label",(n.contentDescription?:n.text)?.toString()?.take(120))
                items.put(item)
            }
            for(i in 0 until n.childCount){
                val c=n.getChild(i)?:continue
                try{visit(c,depth+1)}finally{c.recycle()}
                if(visited>180||items.length()>=80)break
            }
        }
        visit(root,0)
        val b=bounds(root)
        return JSONObject().put("platform","android").put("package",root.packageName?.toString()).put("bounds",JSONArray(listOf(b.left,b.top,b.right,b.bottom))).put("elements",items)
    }
    private fun gesture(root:AccessibilityNodeInfo,p:JSONObject,swipe:Boolean,callback:(Boolean)->Unit,stillAllowed:()->Boolean={true}){
        val b=bounds(root)
        fun point(k:String,l:String):Pair<Float,Float>?{
            val x=p.optDouble(k,Double.NaN);val y=p.optDouble(l,Double.NaN)
            if(!x.isFinite()||!y.isFinite()||x<0.03||x>0.97||y<0.03||y>0.97||b.width()<20||b.height()<20)return null
            return Pair((b.left+b.width()*x).toFloat(),(b.top+b.height()*y).toFloat())
        }
        val start=point("x","y")?:run{callback(false);return}
        val end=if(swipe)point("endX","endY")?:run{callback(false);return}else start
        // Refuse gestures when another interactive window overlaps the path.
        val area=Rect(minOf(start.first,end.first).toInt(),minOf(start.second,end.second).toInt(),maxOf(start.first,end.first).toInt()+1,maxOf(start.second,end.second).toInt()+1)
        val ws=windows
        try{
            val states=ws.map{window->
                val node=window.root
                try{AutoPolicy.Window(window.id,window.type,window.isActive,window.isFocused,node?.packageName?.toString())}
                finally{node?.recycle()}
            }
            val target=ws.singleOrNull{it.id==root.windowId}
            if(target==null||AutoPolicy.appWindow(states,root.packageName?.toString().orEmpty())!=root.windowId||
                bounds(root)!=b){callback(false);return}
            if(ws.any{it.id!=target.id&&it.layer>target.layer&&Rect.intersects(area,Rect().also{b->it.getBoundsInScreen(b)})}){callback(false);return}
        }finally{ws.forEach{it.recycle()}}
        val path=Path().apply{moveTo(start.first,start.second);if(swipe)lineTo(end.first,end.second)}
        // Drag uses a slower, continuous touch path (no lifting between start and destination).
        val fast=p.optBoolean("fastVisual")
        val duration=if(p.optString("action")=="drag")p.optLong("durationMs",900).coerceIn(if(fast)200L else 400L,1800L)
            else if(swipe)p.optLong("durationMs",350).coerceIn(150L,1000L) else 75L
        if(!stillAllowed()){callback(false);return}
        // Hold down before dragging, then continue the same touch without lifting.
        if(p.optString("action")=="drag"){
            val holdPath=Path().apply{moveTo(start.first,start.second)}
            val hold=GestureDescription.StrokeDescription(holdPath,0,if(fast)50L else 180L,true)
            val g=GestureDescription.Builder().addStroke(hold).build()
            val accepted=dispatchGesture(g,object:GestureResultCallback(){
                override fun onCompleted(gestureDescription:GestureDescription){
                    try{
                        val permitted=stillAllowed()
                        val movement=if(permitted)path else holdPath
                        val continuation=hold.continueStroke(movement,0,if(permitted)duration else 1L,false)
                        val sent=dispatchGesture(GestureDescription.Builder().addStroke(continuation).build(),object:GestureResultCallback(){
                            override fun onCompleted(gestureDescription:GestureDescription){callback(permitted)}
                            override fun onCancelled(gestureDescription:GestureDescription){callback(false)}
                        },main)
                        if(!sent)callback(false)
                    }catch(_:Exception){callback(false)}
                }
                override fun onCancelled(gestureDescription:GestureDescription){callback(false)}
            },main)
            if(!accepted)callback(false)
            return
        }
        val g=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,duration)).build()
        val ok=dispatchGesture(g,object:GestureResultCallback(){
            override fun onCompleted(gestureDescription:GestureDescription){callback(true)}
            override fun onCancelled(gestureDescription:GestureDescription){callback(false)}
        },main)
        if(!ok)callback(false)
    }
    private fun visualSample(s:ControlSession,r:LocalRequest,regions:List<JSONObject>,windowId:Int,originalBounds:Rect,done:(List<IntArray>?)->Unit){
        val once=AtomicBoolean(false)
        fun finish(pixels:List<IntArray>?){if(once.compareAndSet(false,true))done(pixels)}
        if(Build.VERSION.SDK_INT<34){finish(null);return}
        val root=rootFor(s,r)
        val matches=root!=null&&root.windowId==windowId&&bounds(root)==originalBounds
        root?.recycle()
        if(!matches){finish(null);return}
        try{
            takeScreenshotOfWindow(windowId,mainExecutor,object:TakeScreenshotCallback{
                override fun onFailure(errorCode:Int){finish(null)}
                override fun onSuccess(result:ScreenshotResult){
                    val buffer=result.hardwareBuffer
                    try{
                        if(once.get())return
                        val check=rootFor(s,r)
                        val ok=check!=null&&check.windowId==windowId&&bounds(check)==originalBounds
                        check?.recycle()
                        if(!ok){finish(null);return}
                        val bitmap=Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.copy(Bitmap.Config.ARGB_8888,false)
                        if(bitmap==null){finish(null);return}
                        try{
                            val samples=regions.map{region->
                            val left=region.optDouble("left");val top=region.optDouble("top")
                            val right=region.optDouble("right");val bottom=region.optDouble("bottom")
                            val n=VisualFeedback.GRID
                            val pixels=IntArray(n*n){i->
                                val x=((left+(right-left)*((i%n)+0.5)/n)*bitmap.width).toInt().coerceIn(0,bitmap.width-1)
                                val y=((top+(bottom-top)*((i/n)+0.5)/n)*bitmap.height).toInt().coerceIn(0,bitmap.height-1)
                                bitmap.getPixel(x,y)
                            }
                            pixels
                            }
                            finish(samples)
                        }finally{bitmap.recycle()}
                    }catch(_:Exception){finish(null)}finally{buffer.close()}
                }
            })
            main.postDelayed({finish(null)},1800)
        }catch(_:Exception){finish(null)}
    }

    internal fun execute(s:ControlSession,r:LocalRequest,after:Boolean,done:(JSONObject,String?)->Unit){
        val once=AtomicBoolean(false)
        fun finish(value:JSONObject=JSONObject(),error:String?=null){if(once.compareAndSet(false,true))done(value,error)}
        val pkg=r.payload.optString("package")
        if(!s.valid(r)||!s.allowedPackage(pkg)||instance!==this){finish(error="Local permission unavailable.");return}
        val p=r.payload
        val action=p.optString("action")
        val guarded=action=="visual_batch"
        if((guarded||action=="batch")&&r.command=="input.pointer.scroll"){
            if(guarded&&(!after||Build.VERSION.SDK_INT<34)){finish(error="Visual verification requires Android 14+ and approved app screenshot sharing.");return}
            val steps=p.optJSONArray("steps")
            if(steps==null||steps.length() !in 1..(if(guarded)30 else 6)){finish(error="Invalid batch length.");return}
            val parsed=(0 until steps.length()).mapNotNull{steps.optJSONObject(it)}
            fun coord(step:JSONObject,k:String)=step.optDouble(k,Double.NaN).let{it.isFinite()&&it in 0.03..0.97}
            if(parsed.size!=steps.length()||parsed.any{step->
                val a=step.optString("action")
                a !in setOf("tap","swipe","drag","scroll") ||
                if(a=="scroll")step.optString("direction") !in setOf("up","down")
                else !coord(step,"x")||!coord(step,"y")||(a!="tap"&&(!coord(step,"endX")||!coord(step,"endY")))
            }){finish(error="Invalid batch step.");return}
            val fast=guarded&&p.optBoolean("fastMode")
            val checkpoint=p.optJSONObject("checkpointTap")
            fun validRegion(v:JSONObject?):Boolean{
                if(v==null||!VisualFeedback.validRegion(v.optDouble("left"),v.optDouble("top"),v.optDouble("right"),v.optDouble("bottom"),v.optDouble("minChanged",0.12)))return false
                if(listOf("beforeColor","afterColor").any{v.has(it)&&!VisualFeedback.validColor(v.optString(it))})return false
                return v.optDouble("minColorMatch",0.65) in 0.1..1.0 && v.optInt("colorTolerance",90) in 0..150
            }
            fun colorMatch(v:JSONObject,pixels:IntArray,key:String)=VisualFeedback.matchesColor(pixels,if(v.has(key))v.optString(key) else null,v.optInt("colorTolerance",90),v.optDouble("minColorMatch",0.65))
            fun regions(step:JSONObject)=listOfNotNull(step.optJSONObject("verifyRegion"),step.optJSONObject("alsoVerifyRegion"))
            if(guarded&&parsed.any{step->!validRegion(step.optJSONObject("verifyRegion"))||(step.has("alsoVerifyRegion")&&!validRegion(step.optJSONObject("alsoVerifyRegion")))}){finish(error="Each visual step needs valid verification regions.");return}
            if(!guarded&&(p.optBoolean("fastMode")||p.has("checkpointTap")||parsed.any{it.has("verifyRegion")||it.has("alsoVerifyRegion")})){finish(error="Enhanced guards require visual_batch.");return}
            if(p.has("checkpointTap")&&(checkpoint==null||!coord(checkpoint,"x")||!coord(checkpoint,"y")||!validRegion(checkpoint.optJSONObject("beforeRegion"))||!validRegion(checkpoint.optJSONObject("afterRegion"))||!checkpoint.getJSONObject("beforeRegion").has("beforeColor")||!checkpoint.getJSONObject("afterRegion").has("afterColor"))){finish(error="Invalid checkpoint guards.");return}
            if(parsed.any{it.optString("action")=="drag"&&it.has("durationMs")&&it.optLong("durationMs") !in (if(fast)200L else 400L)..1800L}){finish(error="Invalid drag duration.");return}
            val results=JSONArray()
            val batchStarted=android.os.SystemClock.elapsedRealtime()
            var verifiedCount=0
            var dispatchedCount=0
            var checkpointStatus=if(checkpoint==null)"not_requested" else "not_attempted"
            fun endBatch(ok:Boolean,reason:String?=null,last:JSONObject?=null){
                val out=JSONObject().put("platform","android").put("package",pkg).put("action",action)
                    .put("completed",ok).put("steps_completed",if(guarded)verifiedCount else results.length()).put("steps_dispatched",dispatchedCount)
                    .put("visual_verification",guarded).put("steps_verified",verifiedCount).put("step_count",parsed.size).put("steps",results)
                    .put("elapsed_ms",android.os.SystemClock.elapsedRealtime()-batchStarted).put("checkpoint_status",checkpointStatus)
                if(reason!=null)out.put("stopped_reason",reason)
                if(last!=null)for(k in listOf("image_base64","mime_type","width","height","screenshot"))if(last.has(k))out.put(k,last.get(k))
                if(checkpoint!=null)out.put("screenshot_stage","before_checkpoint")
                finish(out)
            }
            var rejection="Target window unavailable."
            val initial=rootFor(s,r){rejection=it}?:run{finish(error=rejection);return}
            val originalWindow=initial.windowId
            val originalBounds=bounds(initial);initial.recycle()
            fun sameWindow():Boolean{
                val current=rootFor(s,r)
                val same=current!=null&&current.windowId==originalWindow&&bounds(current)==originalBounds
                current?.recycle()
                return same
            }
            fun finishVisual(ok:Boolean,reason:String?=null){
                if(!s.valid(r)||!sameWindow()){endBatch(false,reason?:"Target or session ended.");return}
                s.reauthorizeStep(r){allowed->
                    if(!allowed){endBatch(false,"Authorization ended.");return@reauthorizeStep}
                    val observe=LocalRequest(r.id,"desktop.accessibility",JSONObject().put("android",true).put("package",pkg).put("action","observe"),r.expiry)
                    execute(s,observe,true){value,error->
                        if(checkpoint==null||error!=null||!value.has("image_base64")||!sameWindow()){endBatch(ok,reason?:error,value);return@execute}
                        val pre=checkpoint.getJSONObject("beforeRegion")
                        val post=checkpoint.getJSONObject("afterRegion")
                        fun checkpointBaseline(attempt:Int){
                        visualSample(s,r,listOf(pre,post),originalWindow,originalBounds){samples->
                            if(samples==null){
                                if(attempt<3&&sameWindow())main.postDelayed({checkpointBaseline(attempt+1)},350)
                                else{checkpointStatus="precondition_failed";endBatch(ok,reason,value)}
                                return@visualSample
                            }
                            if(colorMatch(post,samples[1],"afterColor")){
                                checkpointStatus="already_matches";endBatch(ok,reason,value);return@visualSample
                            }
                            if(!colorMatch(pre,samples[0],"beforeColor")){
                                checkpointStatus="precondition_failed";endBatch(ok,reason,value);return@visualSample
                            }
                            s.reauthorizeStep(r){permitted->
                                if(!permitted||!sameWindow()){checkpointStatus="authorization_or_target_ended";endBatch(false,reason?:"Checkpoint authorization ended.",value);return@reauthorizeStep}
                                val tap=JSONObject().put("android",true).put("package",pkg).put("action","tap").put("x",checkpoint.getDouble("x")).put("y",checkpoint.getDouble("y"))
                                val req=LocalRequest(r.id,"input.pointer.click",tap,r.expiry)
                                execute(s,req,false){_,tapError->
                                    if(tapError!=null){checkpointStatus="dispatch_failed";endBatch(ok,reason,value);return@execute}
                                    checkpointStatus="dispatched_unverified"
                                    fun check(attempt:Int){
                                        visualSample(s,r,listOf(post),originalWindow,originalBounds){afterSamples->
                                            if(afterSamples!=null&&colorMatch(post,afterSamples[0],"afterColor")){
                                                checkpointStatus="verified";endBatch(ok,reason,value)
                                            }else if(attempt<3&&sameWindow())main.postDelayed({check(attempt+1)},350)
                                            else endBatch(ok,reason,value)
                                        }
                                    }
                                    main.postDelayed({check(1)},350)
                                }
                            }
                        }
                        }
                        checkpointBaseline(1)
                    }
                }
            }
            fun clock()=android.os.SystemClock.elapsedRealtime()
            fun requestPermit():MovePermit {
                val permit=MovePermit()
                s.reauthorizeStep(r){allowed->permit.resolve(clock(),allowed)}
                return permit
            }
            var lastDispatch:Long?=null
            fun next(i:Int,prepared:MovePermit?=null,frame:List<IntArray>?=null){
                if(once.get())return
                if(!s.valid(r)){endBatch(false,"Session ended or command expired.");return}
                fun authorizedStep(authorized:Boolean){
                    if(!authorized||once.get()){endBatch(false,"Authorization ended.");return}
                    if(!sameWindow()){endBatch(false,"Target window changed or is protected.");return}
                    val stepStarted=android.os.SystemClock.elapsedRealtime()
                    val step=parsed[i]
                    val actionName=step.optString("action")
                    val payload=JSONObject(step.toString()).put("android",true).put("package",pkg).put("fastVisual",fast)
                    val sub=LocalRequest(r.id,if(actionName=="tap")"input.pointer.click" else "input.pointer.scroll",payload,r.expiry)
                    val checks=regions(step)
                    fun perform(before:List<IntArray>?=null){
                        if(!s.valid(r)){endBatch(false,"Session ended.");return}
                        val dispatchedAt=clock()
                        val interval=lastDispatch?.let{dispatchedAt-it}
                        lastDispatch=dispatchedAt
                        // Start authorization at gesture completion so it overlaps the
                        // verification frame without expiring during the drag.
                        var upcoming:MovePermit?=null
                        execute(s,sub,!guarded&&after&&i==parsed.lastIndex){value,error->
                            if(error!=null){if(guarded)finishVisual(false,error) else endBatch(false,error);return@execute}
                            dispatchedCount++
                            val item=JSONObject().put("index",i).put("action",actionName).put("dispatched",value.optBoolean("dispatched"))
                            if(fast){
                                item.put("dispatch_offset_ms",dispatchedAt-batchStarted)
                                interval?.let{item.put("dispatch_interval_ms",it)}
                                item.put("gesture_ms",clock()-dispatchedAt)
                                if(i<parsed.lastIndex)upcoming=requestPermit()
                            }
                            results.put(item)
                            if(!guarded){
                                if(i==parsed.lastIndex)endBatch(true,last=value)
                                else main.postDelayed({next(i+1)},200)
                                return@execute
                            }
                            val following=if(fast&&i<parsed.lastIndex)regions(parsed[i+1]) else emptyList()
                            val verificationStart=clock()
                            fun compare(attempt:Int){
                                if(once.get())return
                                if(!s.valid(r)||!sameWindow()){endBatch(false,"Target or session ended.");return}
                                item.put("frame_attempts",attempt)
                                visualSample(s,r,checks+following,originalWindow,originalBounds){pixels->
                                    if(once.get())return@visualSample
                                    val fractions=if(pixels!=null&&before!=null)checks.indices.map{j->VisualFeedback.changedFraction(before[j],pixels[j])} else emptyList()
                                    val matched=pixels!=null&&fractions.size==checks.size&&checks.indices.all{j->fractions[j]>=checks[j].optDouble("minChanged",0.12)&&colorMatch(checks[j],pixels[j],"afterColor")}
                                    if(fractions.isNotEmpty())item.put("changed_fraction",fractions[0]).put("changed_fractions",JSONArray(fractions))
                                    if(matched){
                                        item.put("verified",true).put("elapsed_ms",android.os.SystemClock.elapsedRealtime()-stepStarted);verifiedCount++
                                        if(i==parsed.lastIndex)finishVisual(true)
                                        else if(fast)next(i+1,upcoming,pixels?.drop(checks.size))
                                        else main.postDelayed({next(i+1)},350L)
                                    }else if((if(fast) clock()-verificationStart<1250L else attempt<3) && sameWindow()){
                                        // Sample only while a guarded step is outstanding. Never replay the gesture.
                                        val retry=if(!fast)450L else if(pixels==null)100L else 32L
                                        main.postDelayed({compare(attempt+1)},retry)
                                    }
                                    else{item.put("verified",false);finishVisual(false,if(pixels==null)"Verification capture unavailable." else "Visual postconditions did not match.")}
                                }
                            }
                            main.postDelayed({compare(1)},if(fast)32L else 350L)
                        }
                    }
                    if(fast){
                        // Keep only region samples. A matched frame can also be the
                        // next baseline when the next permit is already fresh.
                        var permit=prepared
                        var captures=0
                        fun watch(samples:List<IntArray>?){
                            if(once.get())return
                            if(!s.valid(r)||!sameWindow()){endBatch(false,"Target or session ended.");return}
                            if(clock()-stepStarted>5000L){endBatch(false,"Timed out waiting for an authorized frame.");return}
                            if(samples==null || samples.size!=checks.size){
                                val delay=if(captures++==0)0L else 100L
                                main.postDelayed({
                                    if(!once.get()&&s.valid(r)&&sameWindow()){
                                        visualSample(s,r,checks,originalWindow,originalBounds,::watch)
                                    }else if(!once.get())endBatch(false,"Target or session ended.")
                                },delay)
                                return
                            }
                            if(!checks.indices.all{j->colorMatch(checks[j],samples[j],"beforeColor")}){
                                results.put(JSONObject().put("index",i).put("action",actionName).put("dispatched",false).put("verified",false))
                                finishVisual(false,"Visual preconditions did not match; action not dispatched.");return
                            }
                            val sampledAt=clock()
                            val grant=permit?.takeUnless{it.state(sampledAt)==MovePermit.State.REFRESH}
                                ?:requestPermit()
                            permit=grant
                            // React directly to the grant instead of polling it on the next
                            // screenshot. A slow network must never authorize a stale frame.
                            grant.whenResolved {
                                if(once.get())return@whenResolved
                                if(!s.valid(r)||!sameWindow()){endBatch(false,"Target or session ended.");return@whenResolved}
                                val now=clock()
                                if(now-stepStarted>5000L){endBatch(false,"Timed out waiting for an authorized frame.");return@whenResolved}
                                if(grant.state(now)==MovePermit.State.DENIED){endBatch(false,"Authorization ended.");return@whenResolved}
                                if(!grant.consumeForFrame(now,sampledAt)){
                                    watch(null)
                                    return@whenResolved
                                }
                                perform(samples)
                            }
                        }
                        watch(frame)
                    }else if(guarded){
                        fun baseline(attempt:Int){
                            visualSample(s,r,checks,originalWindow,originalBounds){before->
                                if(before==null){
                                    if(attempt<3&&sameWindow())main.postDelayed({baseline(attempt+1)},350)
                                    else finishVisual(false,"Baseline capture unavailable.")
                                    return@visualSample
                                }
                                if(!checks.indices.all{j->colorMatch(checks[j],before[j],"beforeColor")}){
                                    results.put(JSONObject().put("index",i).put("action",actionName).put("dispatched",false).put("verified",false))
                                    finishVisual(false,"Visual preconditions did not match; action not dispatched.");return@visualSample
                                }
                                s.reauthorizeStep(r){allowed->
                                    if(!allowed){endBatch(false,"Authorization ended.");return@reauthorizeStep}
                                    if(sameWindow())perform(before) else endBatch(false,"Target changed before action.")
                                }
                            }
                        }
                        baseline(1)
                    }else perform()
                }
                if(guarded)authorizedStep(true) else s.reauthorizeStep(r,::authorizedStep)
            }
            next(0)
            return
        }
        var textVerified:Boolean?=null
        fun result(ok:Boolean){
            if(!ok){finish(error="Action was not performed.");return}
            val value=JSONObject().put("platform","android").put("package",pkg).put("action",action).put("dispatched",action!="observe")
            textVerified?.let{value.put("text_verified",it)}
            // Screenshots are optional, explicitly approved, app-window-only, and never used as a fallback on older Android.
            if(!after){finish(value);return}
            value.put("captured",false)
            fun finishCapture(reason:String?=null){
                if(once.get())return
                if(reason!=null){
                    if(action=="observe"){finish(error="App observation failed: "+reason);return}
                    value.put("screenshot",reason)
                }
                finish(value)
            }
            main.postDelayed({
                if(once.get())return@postDelayed
                val root=rootFor(s,r)
                if(root==null||Build.VERSION.SDK_INT<34){
                    root?.recycle();finishCapture("Approved app is no longer active or API <34.");return@postDelayed
                }
                val windowId=root.windowId;root.recycle()
                try{
                    takeScreenshotOfWindow(windowId,mainExecutor,object:TakeScreenshotCallback{
                        override fun onSuccess(result:ScreenshotResult){
                            val buffer=result.hardwareBuffer
                            try{
                                if(once.get())return
                                if(!s.valid(r)){finishCapture("Cancelled.");return}
                                val check=rootFor(s,r)
                                val matches=check?.windowId==windowId
                                check?.recycle()
                                if(!matches){finishCapture("Target changed.");return}
                                val bitmap=Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.copy(Bitmap.Config.ARGB_8888,false)
                                if(bitmap==null){finishCapture("Unavailable.");return}
                                try{
                                    val scale=minOf(1.0,1440.0/maxOf(bitmap.width,bitmap.height))
                                    val w=(bitmap.width*scale).toInt().coerceAtLeast(1)
                                    val h=(bitmap.height*scale).toInt().coerceAtLeast(1)
                                    val resized=Bitmap.createScaledBitmap(bitmap,w,h,true)
                                    try{
                                        val output=ByteArrayOutputStream()
                                        if(resized.compress(Bitmap.CompressFormat.JPEG,70,output)&&output.size()<3_000_000)
                                            value.put("captured",true).put("image_base64",Base64.encodeToString(output.toByteArray(),Base64.NO_WRAP)).put("mime_type","image/jpeg").put("width",w).put("height",h)
                                        else value.put("screenshot","Too large or unavailable")
                                    }finally{if(resized!==bitmap)resized.recycle()}
                                }finally{bitmap.recycle()}
                                if(value.optBoolean("captured"))finishCapture() else finishCapture("Too large or unavailable.")
                            }catch(_:Exception){if(!once.get())finishCapture("Unavailable.")}finally{buffer.close()}
                        }
                        override fun onFailure(errorCode:Int){if(!once.get())finishCapture("Android declined capture ("+errorCode+").")}
                    })
                    main.postDelayed({if(!once.get())finishCapture("Timed out.")},3500)
                }catch(_:Exception){finishCapture("Unavailable.")}
            },if(action=="observe")0L else 350L)
        }
        if(action=="observe"&&r.command=="desktop.accessibility"){
            if(!after){finish(error="App screenshot sharing is not approved.");return}
            var rejection="Target window unavailable."
            val root=rootFor(s,r){rejection=it}
            if(root==null){finish(error=rejection);return}
            root.recycle();result(true);return
        }
        if(action=="launch"&&r.command=="desktop.launch"){
            try{
                val launch=packageManager.getLaunchIntentForPackage(pkg)
                if(launch==null){finish(error="Approved app is not launchable.");return}
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                fun confirmLaunch(attempt:Int){
                    if(once.get())return
                    var rejection="Target window unavailable."
                    val active=rootFor(s,r){rejection=it}
                    if(active!=null){active.recycle();result(true);return}
                    if(attempt<4 && s.valid(r) && s.allowedPackage(pkg) &&
                        (rejection.startsWith("Target app not active")||rejection.startsWith("Target window unavailable"))){
                        main.postDelayed({confirmLaunch(attempt+1)},500)
                    }else finish(error=rejection)
                }
                main.postDelayed({confirmLaunch(1)},1000)
            }catch(_:Exception){finish(error="Android could not launch the approved app.")}
            return
        }
        var rejection="Target window unavailable."
        val root=rootFor(s,r){rejection=it}?:run{finish(error=rejection);return}
        try{
            when {
                action=="snapshot"&&r.command=="desktop.accessibility" -> finish(snapshot(root))
                action=="tap"&&r.command=="input.pointer.click" -> {
                    val windowId=root.windowId;val originalBounds=bounds(root)
                    gesture(root,p,false,::result){
                        val fresh=rootFor(s,r)
                        val ok=fresh!=null&&fresh.windowId==windowId&&bounds(fresh)==originalBounds
                        fresh?.recycle();ok
                    }
                }
                (action=="swipe"||action=="drag")&&r.command=="input.pointer.scroll" -> {
                    val windowId=root.windowId
                    val originalBounds=bounds(root)
                    gesture(root,p,true,::result){
                        val fresh=rootFor(s,r)
                        val ok=fresh!=null&&fresh.windowId==windowId&&bounds(fresh)==originalBounds
                        fresh?.recycle()
                        ok
                    }
                }
                action=="scroll"&&r.command=="input.pointer.scroll" -> {
                    val focus=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    fun find(n:AccessibilityNodeInfo,depth:Int):AccessibilityNodeInfo?{
                        if(depth>12||protectedNode(n))return null
                        if(n.isScrollable&&n.isVisibleToUser&&n.isEnabled)return AccessibilityNodeInfo.obtain(n)
                        for(i in 0 until minOf(n.childCount,50)){
                            val c=n.getChild(i)?:continue
                            val found=try{find(c,depth+1)}finally{c.recycle()}
                            if(found!=null)return found
                        }
                        return null
                    }
                    focus?.recycle()
                    val node=find(root,0)
                    val id=if(p.optString("direction")=="up")AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    val ok=try{node?.performAction(id)==true}finally{node?.recycle()}
                    if(ok)result(true)
                    else if(p.optBoolean("gestureFallback")){
                        val down=p.optString("direction")=="down"
                        val fallback=JSONObject().put("x",0.5).put("y",if(down)0.72 else 0.28).put("endX",0.5).put("endY",if(down)0.28 else 0.72).put("durationMs",450)
                        val windowId=root.windowId;val originalBounds=bounds(root)
                        gesture(root,fallback,true,::result){
                            val fresh=rootFor(s,r)
                            val ok=fresh!=null&&fresh.windowId==windowId&&bounds(fresh)==originalBounds
                            fresh?.recycle();ok
                        }
                    }else result(false)
                }
                action=="text"&&r.command=="input.keyboard.type" -> {
                    val text=p.optString("text")
                    if(text.length !in 1..200||text.any{it.isISOControl()}){finish(error="Invalid text.");return}
                    val originalWindow=root.windowId
                    fun failText(reason:String){restoreKeyboardMode();finish(error=reason)}
                    fun attempt(target:AccessibilityNodeInfo){
                        val n=focusedEditor(target,pkg)
                        if(n==null){failText("No focused editor is exposed in the approved window.");return}
                        val ok=try{
                            if(!n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_SET_TEXT}){
                                failText("Focused editor does not support text replacement.");return
                            }
                            // Refresh and recheck before dispatch. Never use a cached or guessed target.
                            if(!s.valid(r)||!s.allowedPackage(pkg)||!n.refresh()||!validFocusedEditor(n,target,pkg)){
                                failText("Focused editor changed before text entry.");return
                            }
                            n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text)
                            })
                        }finally{n.recycle()}
                        if(!ok){failText("Android rejected text replacement.");return}
                        // Never return editable contents or retry an input after dispatch.
                        main.postDelayed({
                            if(once.get())return@postDelayed
                            textVerified=false
                            val current=rootFor(s,r)
                            try{
                                if(current!=null&&current.windowId==originalWindow){
                                    val focused=focusedEditor(current,pkg)
                                    try{textVerified=focused?.text?.toString()==text}finally{focused?.recycle()}
                                }
                            }catch(_:Exception){textVerified=false}finally{current?.recycle();restoreKeyboardMode()}
                            result(true)
                        },350)
                    }
                    val initial=focusedEditor(root,pkg)
                    // Fall back only before any text dispatch, including web nodes
                    // which exist but do not implement ACTION_SET_TEXT.
                    val available=initial?.actionList?.any{it.id==AccessibilityNodeInfo.ACTION_SET_TEXT}==true
                    initial?.recycle()
                    fun recover(reason:String){
                        if(!s.keyboardRecoveryAllowed(r)||!hideKeyboardForRecovery()){failText(reason);return}
                        main.postDelayed({
                            if(once.get()){restoreKeyboardMode();return@postDelayed}
                            s.reauthorizeStep(r){allowed->
                                if(!allowed||once.get()){failText("Focused editor changed or authorization ended.");return@reauthorizeStep}
                                val current=rootFor(s,r)
                                if(current==null||current.windowId!=originalWindow){
                                    current?.recycle();failText("Focused editor changed while recovering keyboard focus.");return@reauthorizeStep
                                }
                                try{
                                    val recovered=focusedEditor(current,pkg)
                                    val ready=try{recovered?.actionList?.any{it.id==AccessibilityNodeInfo.ACTION_SET_TEXT}==true}finally{recovered?.recycle()}
                                    if(ready)attempt(current) else failText(reason)
                                }catch(_:Exception){failText("Android rejected text recovery.")}finally{current.recycle()}
                            }
                        },600)
                    }
                    if(available){attempt(root)}
                    else if(Build.VERSION.SDK_INT>=33&&s.browserInputAllowed(r)&&pkg=="com.sec.android.app.sbrowser"){
                        s.reauthorizeStep(r){allowed->
                            if(!allowed||once.get()){failText("Focused editor changed or authorization ended.");return@reauthorizeStep}
                            try{
                                nativeBrowserText(s,r,originalWindow,text){verified,error->
                                    if(once.get())return@nativeBrowserText
                                    // Recover only if we know no selection or text mutation occurred.
                                    // Explicit policy rejection, focus change or uncertain dispatch must stop.
                                    if(error in setOf("Native browser input method missing","Native browser input not started",
                                        "Native browser input editor info missing","Native browser input connection missing",
                                        "Native browser input sample missing"))recover(error!!)
                                    else if(error!=null)failText(error)
                                    else{textVerified=verified;result(true)}
                                }
                            }catch(_:Exception){failText("Native browser input exception; do not replay.")}
                        }
                    }else recover("No focused editor is exposed in the approved window.")
                }
                action=="key"&&r.command=="input.keyboard.shortcut" -> {
                    val key=p.optString("key")
                    if(key in setOf("character","space","backspace")){
                        if(Build.VERSION.SDK_INT<33){finish(error="Keyboard editor requires Android 13+.");return}
                        val originalWindow=root.windowId
                        s.reauthorizeStep(r){allowed->
                            if(!allowed||once.get()){finish(error="Keyboard editor authorization ended.");return@reauthorizeStep}
                            val error=runCatching{pressVisibleKey(s,r,originalWindow,key,p.optString("text"))}
                                .getOrElse{"Keyboard dispatch uncertain; do not replay."}
                            if(error!=null)finish(error=error) else result(true)
                        }
                        return
                    }
                    val n=focusedEditor(root,pkg)
                    val ok=try{
                        when(p.optString("key")){
                            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                            "enter" -> Build.VERSION.SDK_INT>=30&&n!=null&&n.isEditable&&n.isEnabled&&n.isVisibleToUser&&!protectedNode(n)&&n.packageName?.toString()==pkg&&n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            else -> false
                        }
                    }finally{n?.recycle()}
                    result(ok)
                }
                else -> finish(error="Unsupported action.")
            }
        }catch(_:Exception){if(action=="text")restoreKeyboardMode();finish(error="Android rejected the action.")}finally{root.recycle()}
        main.postDelayed({if(!once.get()){if(action=="text")restoreKeyboardMode();finish(error="Action timed out.")}},8000)
    }
}
