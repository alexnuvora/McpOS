package co.mcpos.android

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import org.json.JSONObject
import java.util.concurrent.Executors

internal data class LocalRequest(val id:String,val command:String,val payload:JSONObject,val expiry:Long)

class ControlSession:Service(){
    companion object {
        @Volatile internal var current:ControlSession?=null
        @Volatile internal var pending:LocalRequest?=null
        internal const val STOP="co.mcpos.android.STOP_SESSION"
        internal const val CHANNEL="mcpos_session"
        internal const val REQUEST_CHANNEL="mcpos_requests"
    }
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val relay=Relay()
    @Volatile private var active=false
    @Volatile private var credential:DeviceCredential?=null
    private var deadline=0L
    private var lastHeartbeat=0L
    private var lastReady:Boolean?=null
    private var pollFailures=0
    private var interactiveUntil=0L
    private var share=false
    private var controls=false
    private var auto=false
    private var autoCapture=false
    private var recoverKeyboard=false
    private var browserInput=false
    private var visibleKeyboard=false
    internal fun visibleKeyboardAllowed(r:LocalRequest)=auto&&visibleKeyboard&&valid(r)&&allowedPackage(r.payload.optString("package"))
    internal fun browserInputAllowed(r:LocalRequest)=auto&&browserInput&&valid(r)&&allowedPackage(r.payload.optString("package"))
    internal fun keyboardRecoveryAllowed(r:LocalRequest)=AutoPolicy.recoverKeyboard(auto,recoverKeyboard,valid(r),allowedPackage(r.payload.optString("package")))
    @Volatile private var lastOutcome="none"
    @Volatile private var lastError="none"
    private var allowed=emptySet<String>()
    @Volatile private var executing=false
    private val notifications get()=getSystemService(NotificationManager::class.java)
    internal fun valid(r:LocalRequest)=active && current===this && System.currentTimeMillis()<r.expiry && SystemClock.elapsedRealtime()<deadline && notifications.areNotificationsEnabled() && notifications.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE && !getSystemService(KeyguardManager::class.java).isDeviceLocked
    internal fun allowedPackage(pkg:String)=AppSelection.allowed(pkg,allowed,controls,packageName)
    internal fun captureValid()=active && current===this && SystemClock.elapsedRealtime()<deadline && notifications.areNotificationsEnabled() && notifications.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE && !getSystemService(KeyguardManager::class.java).isDeviceLocked
    internal fun captureFinished(){executing=false}
    internal fun status()=if(active) "Connected • "+(if(auto)"AUTO" else "MANUAL")+" • "+lastOutcome+(if(lastError!="none")" ("+lastError+")" else "") else "Connection stopped"
    private fun canControl()=controls && PhoneAccessibility.instance!=null && allowed.isNotEmpty()
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action==STOP){end();return START_NOT_STICKY}
        if(active)return START_NOT_STICKY
        if(!notifications.areNotificationsEnabled()){stopSelf();return START_NOT_STICKY}
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,"McpOS connection",NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(REQUEST_CHANNEL,"McpOS action approvals",NotificationManager.IMPORTANCE_HIGH))
        if(notifications.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE){stopSelf();return START_NOT_STICKY}
        val open=PendingIntent.getActivity(this,100,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,101,Intent(this,ControlSession::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        auto=intent?.getBooleanExtra("controls",false)==true&&intent?.getBooleanExtra("auto",false)==true
        autoCapture=auto&&intent?.getBooleanExtra("share",false)==true&&intent?.getBooleanExtra("auto_capture",false)==true
        recoverKeyboard=auto&&intent?.getBooleanExtra("keyboard_recovery",false)==true
        browserInput=auto&&Build.VERSION.SDK_INT>=33&&intent?.getBooleanExtra("browser_input",false)==true
        visibleKeyboard=auto&&Build.VERSION.SDK_INT>=33&&intent?.getBooleanExtra("visible_keyboard",false)==true
        val notification=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_manage).setContentTitle(if(auto)"McpOS AUTO active" else "McpOS connected")
            .setContentText(if(auto)"Selected apps only • 30 minutes • Stop to revoke" else "Private session • expires in 30 minutes • stop any time").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"Stop",stop).build()).build()
        try{if(Build.VERSION.SDK_INT>=34)startForeground(801,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(801,notification)}
        catch(_:Exception){stopSelf();return START_NOT_STICKY}
        credential=runCatching{CredentialVault(this).load()}.getOrNull()
        if(credential==null){stopSelf();return START_NOT_STICKY}
        allowed=intent?.getStringArrayListExtra("allowed")?.filter{AppSelection.eligible(it,packageName)}?.toSet()?:emptySet()
        controls=intent?.getBooleanExtra("controls",false)==true
        share=intent?.getBooleanExtra("share",false)==true
        deadline=SystemClock.elapsedRealtime()+30*60*1000
        active=true;current=this
        main.post(poll)
        return START_NOT_STICKY
    }
    private val poll=object:Runnable{
        override fun run(){
            if(!active)return
            if(SystemClock.elapsedRealtime()>=deadline || !notifications.areNotificationsEnabled() || notifications.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE){end();return}
            val d=credential?:return
            val r=pending
            if(r!=null && !valid(r) && !executing){pending=null;notifications.cancel(802)}
            worker.execute {
                try{
                    if(!active)return@execute
                    val ready=canControl() && !getSystemService(KeyguardManager::class.java).isDeviceLocked && notifications.getNotificationChannel(REQUEST_CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
                    val now=SystemClock.elapsedRealtime()
                    if(lastReady!=ready||now-lastHeartbeat>=12000){
                        val beat=relay.call("device-heartbeat",JSONObject().put("android_status_enabled",true).put("android_capture_version",if(share)1 else 0).put("android_controls_enabled",ready).put("android_control_version",6),d.token)
                        check(beat.optString("device_id")==d.id)
                        lastHeartbeat=now;lastReady=ready
                    }
                    if(active && pending==null && !executing){
                        val q=relay.claim(d.token).optJSONObject("command")
                        if(q!=null){
                            if(auto)interactiveUntil=SystemClock.elapsedRealtime()+8000L
                            val req=LocalRequest(q.getString("id"),q.getString("command"),q.optJSONObject("payload")?:JSONObject(),java.time.Instant.parse(q.getString("expires_at")).toEpochMilli())
                            if(req.command=="desktop.status"){
                                if(active && authorize(req,d)){
                                    val list=mutableListOf("desktop.status")
                                    if(share)list.add("screen.capture")
                                    if(ready)list.addAll(listOf("android.snapshot","android.tap","android.swipe","android.scroll","android.drag","android.batch","android.observe","android.visual_batch","android.text","android.key","android.launch"))
                                    send(req,d,JSONObject().put("platform","android").put("paired",true).put("connected",true).put("agent_version",BuildConfig.VERSION_NAME).put("execution_enabled",ready).put("approval_mode",if(auto)"auto_selected" else "manual").put("auto_app_screenshots",autoCapture).put("auto_keyboard_actions",auto).put("keyboard_recovery_enabled",recoverKeyboard).put("browser_input_enabled",browserInput).put("visible_keyboard_enabled",visibleKeyboard).put("max_visual_batch_steps",30).put("visual_color_guards",true).put("visual_checkpoint_tap",true).put("visual_fast_mode",true).put("local_frame_loop",true).put("claim_transport",if(relay.connected)"websocket" else "https").put("last_action_outcome",lastOutcome).put("last_action_error_code",lastError).put("allowed_packages",org.json.JSONArray(allowed)).put("supported_commands",org.json.JSONArray(list)))
                                }
                            }else if(valid(req) && ((req.command=="screen.capture"&&share)||(ready&&req.payload.optBoolean("android")&&allowedPackage(req.payload.optString("package"))))){
                                main.post{
                                    if(valid(req)&&pending==null&&!executing){
                                        pending=req
                                        val automatically=AutoPolicy.approve(auto,req.command,req.payload.optBoolean("android"),allowedPackage(req.payload.optString("package")),req.payload.optString("action"))
                                        if(automatically) approved(req.id,autoCapture,automatic=true)
                                        else notifyRequest(req)
                                    }
                                }
                            }else if(active && authorize(req,d)){send(req,d,JSONObject(),"Unsupported or unavailable local permission.")}
                        }
                    }
                    pollFailures=0
                }catch(e:RelayFailure){pollFailures=(pollFailures+1).coerceAtMost(4);if(e.status==401)main.post{end()}}catch(_:Exception){pollFailures=(pollFailures+1).coerceAtMost(4)}
                val delay=if(pollFailures>0)minOf(10000L,1000L*(1L shl pollFailures)) else if(auto && !executing && pending==null && SystemClock.elapsedRealtime()<interactiveUntil)100L else if(auto)750L else 2000L
                main.post{if(active)main.postDelayed(this,delay)}
            }
        }
    }
    private fun notifyRequest(r:LocalRequest){
        val open=PendingIntent.getActivity(this,102,Intent(this,ApprovalActivity::class.java).putExtra("id",r.id),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        notifications.notify(802,Notification.Builder(this,REQUEST_CHANNEL).setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("McpOS approval required")
            .setContentText("Review a requested action before it expires").setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
    }
    private fun authorize(r:LocalRequest,d:DeviceCredential)=valid(r)&&relay.call("device-poll",JSONObject().put("authorize_command_id",r.id),d.token).optBoolean("authorized")&&valid(r)
    internal fun reauthorizeStep(r:LocalRequest,done:(Boolean)->Unit){
        val d=credential
        if(d==null||!valid(r)){done(false);return}
        worker.execute{
            val ok=runCatching{authorize(r,d)}.getOrDefault(false)
            main.post{done(ok&&valid(r))}
        }
    }
    private fun send(r:LocalRequest,d:DeviceCredential,result:JSONObject,error:String?=null){
        val body=JSONObject().put("command_id",r.id).put("result",result)
        if(error!=null)body.put("error_message",error)
        relay.call("device-result",body,d.token)
    }
    internal fun deny(id:String){
        val r=pending?.takeIf{it.id==id}?:return
        pending=null;notifications.cancel(802)
        val d=credential?:return
        worker.execute{runCatching{if(authorize(r,d))send(r,d,JSONObject(),"The user denied the command.")}}
    }
    internal fun approved(id:String,after:Boolean,automatic:Boolean=false){
        val r=pending?.takeIf{it.id==id}?:return
        if(!valid(r)||!allowedPackage(r.payload.optString("package"))||(automatic&&!AutoPolicy.approve(auto,r.command,r.payload.optBoolean("android"),allowedPackage(r.payload.optString("package")),r.payload.optString("action")))){deny(id);return}
        pending=null;executing=true;notifications.cancel(802)
        val d=credential?:return
        worker.execute{
            val authorized=runCatching{authorize(r,d)}.getOrDefault(false)
            main.postDelayed({
                if(!authorized||!valid(r)){executing=false;return@postDelayed}
                val access=PhoneAccessibility.instance
                if(access==null){complete(r,JSONObject(),"Accessibility is not enabled.");return@postDelayed}
                access.execute(this,r,after&&share&&r.payload.optBoolean("after")){result,error->complete(r,result.put("approval_mode",if(automatic)"auto_selected" else "manual"),error)}
            },if(automatic) 0L else 850L)
        }
    }
    internal fun takeCapture(id:String,consent:Intent,activity:Activity){
        val r=pending?.takeIf{it.id==id&&it.command=="screen.capture"}?:return
        if(!valid(r)||!share){deny(id);return}
        pending=null;executing=true;notifications.cancel(802)
        val launch=Intent(activity,OneShotCaptureService::class.java).putExtra("command_id",id).putExtra("expires_at",r.expiry).putExtra("consent",consent).putExtra("requires_session",true)
        runCatching{activity.startForegroundService(launch)}.onFailure{executing=false}
    }
    private fun complete(r:LocalRequest,result:JSONObject,error:String?){
        lastOutcome=if(error==null)"completed" else "failed"
        lastError=when {
            error==null -> "none"
            error.startsWith("Target app not active") -> "target_not_active"
            error.startsWith("Target contains protected content") -> "target_protected"
            error.startsWith("Target accessibility tree limit") -> "accessibility_tree_limit"
            error.startsWith("Target window unavailable") -> "window_unavailable"
            error.startsWith("App observation failed") -> "observation_failed"
            error.startsWith("Local permission unavailable") -> "local_permission_unavailable"
            error.startsWith("The approved app is not active") -> "target_not_active_or_protected"
            error.startsWith("Keyboard editor") -> "keyboard_editor_unavailable"
            error.startsWith("Keyboard window") -> "keyboard_window_unavailable"
            error.startsWith("Keyboard key") -> "keyboard_key_unavailable"
            error.startsWith("Keyboard dispatch") -> "keyboard_dispatch_failed"
            error.startsWith("Native browser input permission denied") -> "browser_input_permission_denied"
            error.startsWith("Native browser input method missing") -> "browser_input_method_missing"
            error.startsWith("Native browser input not started") -> "browser_input_not_started"
            error.startsWith("Native browser input editor info missing") -> "browser_editor_info_missing"
            error.startsWith("Native browser input package mismatch") -> "browser_editor_package_mismatch"
            error.startsWith("Native browser input editor policy rejected") -> "browser_editor_policy_rejected"
            error.startsWith("Native browser input connection missing") -> "browser_connection_missing"
            error.startsWith("Native browser input editor changed") -> "browser_editor_changed"
            error.startsWith("Native browser input sample missing") -> "browser_sample_missing"
            error.startsWith("Native browser input sample incomplete") -> "browser_sample_incomplete"
            error.startsWith("Native browser input selection") -> "browser_selection_unconfirmed"
            error.startsWith("Native browser input dispatch uncertain") -> "browser_dispatch_uncertain"
            error.startsWith("Native browser input exception") -> "browser_input_exception"
            error.startsWith("Native browser input") -> "browser_input_unavailable"
            error.startsWith("No focused editor") -> "focused_editor_unavailable"
            error.startsWith("Focused editor changed") -> "focused_editor_changed"
            error.startsWith("Focused editor does not support") -> "editor_set_text_unavailable"
            error.startsWith("Android rejected text") -> "editor_rejected_text"
            error.startsWith("Action was not performed") -> "action_not_dispatched"
            error.startsWith("Accessibility") -> "accessibility_unavailable"
            error.startsWith("Action timed out") -> "action_timeout"
            else -> "action_rejected"
        }
        val d=credential
        if(d==null||!active){executing=false;return}
        worker.execute{
            runCatching{if(authorize(r,d))send(r,d,result,error)}
            main.post{executing=false}
        }
    }
    private fun end(){
        active=false;relay.stopClaims();pending=null;PhoneAccessibility.instance?.restoreKeyboardMode();notifications.cancel(802);main.removeCallbacksAndMessages(null)
        stopService(Intent(this,OneShotCaptureService::class.java))
        stopSelf()
    }
    override fun onDestroy(){
        active=false;relay.stopClaims();pending=null;PhoneAccessibility.instance?.restoreKeyboardMode();if(current===this)current=null
        main.removeCallbacksAndMessages(null);notifications.cancel(802)
        stopService(Intent(this,OneShotCaptureService::class.java))
        val d=credential
        if(d!=null&&!worker.isShutdown)worker.execute{runCatching{relay.call("device-heartbeat",JSONObject().put("android_status_enabled",false),d.token)}}
        worker.shutdown();stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy()
    }
}
