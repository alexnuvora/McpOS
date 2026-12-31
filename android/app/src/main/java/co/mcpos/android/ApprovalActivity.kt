package co.mcpos.android

import android.app.*
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.*

class ApprovalActivity:Activity(){
    private var request:LocalRequest?=null
    private var chosen=false
    private var waiting=false
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val s=ControlSession.current
        val r=ControlSession.pending
        if(s==null||r==null||r.id!=intent.getStringExtra("id")||!s.valid(r)){finish();return}
        request=r
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(32,48,32,32)}
        val p=r.payload
        val message=if(r.command=="screen.capture") "Share one screen or app using Android's system consent prompt." else {
            val pkg=p.optString("package")
            val label=runCatching{packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()}.getOrDefault(pkg)
            val detail=when(p.optString("action")){
                "tap" -> "Tap at relative coordinates "+p.optDouble("x")+", "+p.optDouble("y")
                "observe" -> "Capture one screenshot of the active selected app without interacting."
                "visual_batch" -> "Execute and visually check a bounded batch of "+(p.optJSONArray("steps")?.length()?:0)+" pointer actions:\n"+(p.optJSONArray("steps")?.toString(1)?:"")+(if(p.optBoolean("fastMode")) "\nFast visual timing requested." else "")+(p.optJSONObject("checkpointTap")?.let{"\nGuarded checkpoint tap after success or verification failure:\n"+it.toString(1)}?:"")
                "batch" -> "Execute a batch of "+(p.optJSONArray("steps")?.length()?:0)+" pointer actions:\n"+(p.optJSONArray("steps")?.toString(1)?:"")
                "drag" -> "Drag from "+p.optDouble("x")+", "+p.optDouble("y")+" to "+p.optDouble("endX")+", "+p.optDouble("endY")
                "swipe" -> "Swipe "+p.optDouble("x")+", "+p.optDouble("y")+" to "+p.optDouble("endX")+", "+p.optDouble("endY")
                "scroll" -> "Scroll "+p.optString("direction")
                "text" -> "Replace the focused field with: "+p.optString("text")
                "key" -> if(p.optString("key")=="character")"Press character: "+p.optString("text") else "Press "+p.optString("key")
                "snapshot" -> "Read visible interface labels and element bounds."
                "launch" -> "Open or switch to this app."
                else -> "Unknown action"
            }
            "App: "+label+" ("+pkg+")\n\n"+detail+"\n\nReturn to the specified app after approving. Do not approve if the app is displaying private or sensitive information."
        }
        layout.addView(TextView(this).apply{text="Approve McpOS request?";textSize=24f})
        layout.addView(TextView(this).apply{text=message;textSize=16f;setPadding(0,24,0,24)})
        val after=CheckBox(this).apply{text="Also share one screenshot of this app after the action";isChecked=false;visibility=if(p.optBoolean("after")&&r.command!="screen.capture")android.view.View.VISIBLE else android.view.View.GONE}
        layout.addView(after)
        layout.addView(Button(this).apply{text=if(r.command=="screen.capture")"Choose screen" else "Approve this action";setOnClickListener{
            if(!s.valid(r)){finish();return@setOnClickListener}
            if(r.command=="screen.capture"){
                waiting=true
                runCatching{startActivityForResult(getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent(),701)}.onFailure{waiting=false;finish()}
            }else{chosen=true;s.approved(r.id,after.isChecked);finish()}
        }})
        layout.addView(Button(this).apply{text="Deny";setOnClickListener{chosen=true;s.deny(r.id);finish()}})
        setContentView(ScrollView(this).apply{addView(layout)})
        android.os.Handler(mainLooper).postDelayed({if(!chosen&&!isFinishing){ControlSession.current?.deny(r.id);finish()}},(r.expiry-System.currentTimeMillis()).coerceAtLeast(0L))
    }
    @Deprecated("Legacy activity result API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=701)return
        waiting=false
        val r=request
        if(r!=null && resultCode==RESULT_OK&&data!=null){
            chosen=true;ControlSession.current?.takeCapture(r.id,data,this)
        }
        finish()
    }
    override fun onDestroy(){if(!chosen&&!waiting)request?.let{ControlSession.current?.deny(it.id)};super.onDestroy()}
}
