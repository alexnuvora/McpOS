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
    override fun onInterrupt(){if(instance===this)instance=null}
    override fun onDestroy(){if(instance===this)instance=null;super.onDestroy()}
    private fun protectedNode(node:AccessibilityNodeInfo):Boolean{
        if(node.isPassword)return true
        if(Build.VERSION.SDK_INT>=34 && node.isAccessibilityDataSensitive)return true
        val type=node.inputType and 0xfff
        if(type==129 || type==145 || type==225 || type==18)return true
        val label=(node.viewIdResourceName.orEmpty()+" "+(node.contentDescription?.toString() ?: "")+" "+(node.hintText?.toString() ?: "")).lowercase()
        return listOf("password","passcode","pin code","pincode","security code","verification code","one-time code","otp","payment card","credit card","card number","cvv","cvc","biometric").any{label.contains(it)}
    }
    private fun safeTree(root:AccessibilityNodeInfo):Boolean{
        var visited=0
        fun scan(n:AccessibilityNodeInfo,depth:Int):Boolean{
            if(++visited>500 || depth>32)return false
            if(protectedNode(n))return false
            for(i in 0 until n.childCount){
                val c=n.getChild(i)?:continue
                try{if(!scan(c,depth+1))return false}finally{c.recycle()}
            }
            return true
        }
        return scan(root,0)
    }
    private fun rootFor(s:ControlSession,r:LocalRequest):AccessibilityNodeInfo?{
        val pkg=r.payload.optString("package")
        if(!s.valid(r)||!s.allowedPackage(pkg)||instance!==this)return null
        val root=rootInActiveWindow?:return null
        if(root.packageName?.toString()!=pkg || !safeTree(root)){root.recycle();return null}
        val window=root.window
        if(window==null||window.type!=AccessibilityWindowInfo.TYPE_APPLICATION||!window.isActive){
            window?.recycle();root.recycle();return null
        }
        window.recycle()
        return root
    }
    private fun bounds(node:AccessibilityNodeInfo)=Rect().also{node.getBoundsInScreen(it)}
    private fun snapshot(root:AccessibilityNodeInfo):JSONObject{
        val items=JSONArray()
        var visited=0
        fun visit(n:AccessibilityNodeInfo,depth:Int){
            if(++visited>180||depth>20||items.length()>=80)return
            if(n.isVisibleToUser && !protectedNode(n)){
                val b=bounds(n)
                val item=JSONObject().put("class",n.className?.toString()?.take(100)).put("clickable",n.isClickable).put("editable",n.isEditable)
                    .put("scrollable",n.isScrollable).put("enabled",n.isEnabled).put("bounds",JSONArray(listOf(b.left,b.top,b.right,b.bottom)))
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
    private fun gesture(root:AccessibilityNodeInfo,p:JSONObject,swipe:Boolean,callback:(Boolean)->Unit){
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
            val target=ws.firstOrNull{it.id==root.windowId}
            if(target==null||!target.isActive){callback(false);return}
            if(ws.any{it.id!=target.id&&it.layer>target.layer&&Rect.intersects(area,Rect().also{b->it.getBoundsInScreen(b)})}){callback(false);return}
        }finally{ws.forEach{it.recycle()}}
        val path=Path().apply{moveTo(start.first,start.second);if(swipe)lineTo(end.first,end.second)}
        val duration=if(swipe)p.optLong("durationMs",350).coerceIn(150L,1000L) else 75L
        val g=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,duration)).build()
        val ok=dispatchGesture(g,object:GestureResultCallback(){
            override fun onCompleted(gestureDescription:GestureDescription){callback(true)}
            override fun onCancelled(gestureDescription:GestureDescription){callback(false)}
        },main)
        if(!ok)callback(false)
    }
    internal fun execute(s:ControlSession,r:LocalRequest,after:Boolean,done:(JSONObject,String?)->Unit){
        val once=AtomicBoolean(false)
        fun finish(value:JSONObject=JSONObject(),error:String?=null){if(once.compareAndSet(false,true))done(value,error)}
        val pkg=r.payload.optString("package")
        if(!s.valid(r)||!s.allowedPackage(pkg)||instance!==this){finish(error="Local permission unavailable.");return}
        val p=r.payload
        val action=p.optString("action")
        fun result(ok:Boolean){
            if(!ok){finish(error="Action was not performed.");return}
            val value=JSONObject().put("platform","android").put("package",pkg).put("action",action).put("dispatched",true)
            // Screenshots are optional, explicitly approved, app-window-only, and never used as a fallback on older Android.
            if(!after){finish(value);return}
            main.postDelayed({
                if(once.get())return@postDelayed
                val root=rootFor(s,r)
                if(root==null||Build.VERSION.SDK_INT<34){
                    root?.recycle();finish(value.put("screenshot","Unavailable: approved app is no longer active or API <34."));return@postDelayed
                }
                val windowId=root.windowId;root.recycle()
                try{
                    takeScreenshotOfWindow(windowId,mainExecutor,object:TakeScreenshotCallback{
                        override fun onSuccess(result:ScreenshotResult){
                            val buffer=result.hardwareBuffer
                            try{
                                if(!s.valid(r)||once.get()){finish(value.put("screenshot","Cancelled"));return}
                                val check=rootFor(s,r)
                                val matches=check?.windowId==windowId
                                check?.recycle()
                                if(!matches){finish(value.put("screenshot","Target changed"));return}
                                val bitmap=Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.copy(Bitmap.Config.ARGB_8888,false)
                                if(bitmap==null){finish(value.put("screenshot","Unavailable"));return}
                                try{
                                    val scale=minOf(1.0,1440.0/maxOf(bitmap.width,bitmap.height))
                                    val w=(bitmap.width*scale).toInt().coerceAtLeast(1)
                                    val h=(bitmap.height*scale).toInt().coerceAtLeast(1)
                                    val resized=Bitmap.createScaledBitmap(bitmap,w,h,true)
                                    try{
                                        val output=ByteArrayOutputStream()
                                        if(resized.compress(Bitmap.CompressFormat.JPEG,70,output)&&output.size()<3_000_000)
                                            value.put("image_base64",Base64.encodeToString(output.toByteArray(),Base64.NO_WRAP)).put("mime_type","image/jpeg").put("width",w).put("height",h)
                                        else value.put("screenshot","Too large or unavailable")
                                    }finally{if(resized!==bitmap)resized.recycle()}
                                }finally{bitmap.recycle()}
                                finish(value)
                            }catch(_:Exception){finish(value.put("screenshot","Unavailable"))}finally{buffer.close()}
                        }
                        override fun onFailure(errorCode:Int){finish(value.put("screenshot","Android declined capture ("+errorCode+")."))}
                    })
                    main.postDelayed({finish(value.put("screenshot","Timed out"))},3500)
                }catch(_:Exception){finish(value.put("screenshot","Unavailable"))}
            },650)
        }
        if(action=="launch"&&r.command=="desktop.launch"){
            try{
                val launch=packageManager.getLaunchIntentForPackage(pkg)
                if(launch==null){finish(error="Approved app is not launchable.");return}
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                main.postDelayed({
                    val active=rootFor(s,r)
                    val ok=active!=null;active?.recycle()
                    result(ok)
                },1000)
            }catch(_:Exception){finish(error="Android could not launch the approved app.")}
            return
        }
        val root=rootFor(s,r)?:run{finish(error="The approved app is not active, is sensitive, or could not be inspected.");return}
        try{
            when {
                action=="snapshot"&&r.command=="desktop.accessibility" -> finish(snapshot(root))
                action=="tap"&&r.command=="input.pointer.click" -> gesture(root,p,false,::result)
                action=="swipe"&&r.command=="input.pointer.scroll" -> gesture(root,p,true,::result)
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
                    result(ok)
                }
                action=="text"&&r.command=="input.keyboard.type" -> {
                    val text=p.optString("text")
                    val n=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val ok=try{n!=null&&n.isEditable&&n.isEnabled&&n.isVisibleToUser&&!protectedNode(n)&&n.packageName?.toString()==pkg&&text.length in 1..200&&text.none{it.isISOControl()}&&
                        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text)})}finally{n?.recycle()}
                    result(ok)
                }
                action=="key"&&r.command=="input.keyboard.shortcut" -> {
                    val n=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val ok=try{
                        when(p.optString("key")){
                            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                            "enter" -> Build.VERSION.SDK_INT>=30&&n!=null&&n.isEditable&&!protectedNode(n)&&n.packageName?.toString()==pkg&&n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            else -> false
                        }
                    }finally{n?.recycle()}
                    result(ok)
                }
                else -> finish(error="Unsupported action.")
            }
        }catch(_:Exception){finish(error="Android rejected the action.")}finally{root.recycle()}
        main.postDelayed({finish(error="Action timed out.")},8000)
    }
}
