package co.mcpos.android

import android.app.*
import android.content.Intent
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.view.WindowManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One request, one system consent, one JPEG. No persistent or silent capture. */
class OneShotCaptureService : Service() {
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val cancelled=AtomicBoolean(false)
    private var started=false
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var reader:ImageReader?=null
    private var commandId:String?=null
    private var expiry=0L
    private var device:DeviceCredential?=null
    private var frameTaken=false
    private var requireSession=false
    private var session:ControlSession?=null
    private val relay=Relay()
    private val callback=object:MediaProjection.Callback(){
        override fun onStop(){ if(!frameTaken) finishFailure("System ended screen sharing.") }
    }
    private fun valid()=!cancelled.get() && System.currentTimeMillis()<expiry && (!requireSession || (session!=null && ControlSession.current===session))
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="co.mcpos.android.STOP_CAPTURE"){
            cancelled.set(true); cleanup(); stopSelf(); return START_NOT_STICKY
        }
        if(started) return START_NOT_STICKY
        started=true
        val channel="mcpos_one_shot_capture"
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel,"McpOS screen sharing",NotificationManager.IMPORTANCE_DEFAULT))
        val stop=PendingIntent.getService(this,1,Intent(this,OneShotCaptureService::class.java).setAction("co.mcpos.android.STOP_CAPTURE"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification=Notification.Builder(this,channel).setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("McpOS: one screenshot").setContentText("Screen sharing is active. Stop at any time.")
            .setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build()
        try {
            startForeground(701,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }catch(_:Exception){stopSelf();return START_NOT_STICKY}
        requireSession=intent?.getBooleanExtra("requires_session",false)==true
        session=if(requireSession)ControlSession.current else null
        commandId=intent?.getStringExtra("command_id")
        expiry=intent?.getLongExtra("expires_at",0L)?:0L
        @Suppress("DEPRECATION")
        val consent=intent?.getParcelableExtra<Intent>("consent")
        val id=commandId
        device=runCatching{CredentialVault(this).load()}.getOrNull()
        val credential=device
        if(id==null || consent==null || credential==null || !valid()){finishFailure("Screenshot approval expired.");return START_NOT_STICKY}
        main.postDelayed({if(!frameTaken) finishFailure("Screenshot timed out.")}, minOf(12000L,(expiry-System.currentTimeMillis()).coerceAtLeast(0L)))
        worker.execute {
            val authorized=runCatching{valid() && relay.call("device-poll",JSONObject().put("authorize_command_id",id),credential.token).optBoolean("authorized")}.getOrDefault(false)
            main.post {
                if(!authorized || !valid()){finishFailure("Screenshot authorization expired.");return@post}
                try{startProjection(consent)}catch(_:Exception){finishFailure("Android screen sharing unavailable.")}
            }
        }
        return START_NOT_STICKY
    }
    @Suppress("DEPRECATION")
    private fun startProjection(consent:Intent){
        check(valid())
        val manager=getSystemService(MediaProjectionManager::class.java)
        val p=manager.getMediaProjection(Activity.RESULT_OK,consent)?:error("No projection")
        projection=p
        p.registerCallback(callback,main)
        val metrics=android.util.DisplayMetrics()
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
        val scale=minOf(1.0,1440.0/maxOf(metrics.widthPixels,metrics.heightPixels).toDouble())
        val width=(metrics.widthPixels*scale).toInt().coerceAtLeast(1)
        val height=(metrics.heightPixels*scale).toInt().coerceAtLeast(1)
        val imageReader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2)
        reader=imageReader
        imageReader.setOnImageAvailableListener({source->
            val image=runCatching{source.acquireLatestImage()}.getOrNull()?:return@setOnImageAvailableListener
            if(frameTaken||!valid()){image.close();return@setOnImageAvailableListener}
            frameTaken=true
            var jpeg:ByteArray?=null
            try {
                val plane=image.planes[0]
                val stride=plane.rowStride/plane.pixelStride
                val padded=Bitmap.createBitmap(stride,height,Bitmap.Config.ARGB_8888)
                try {
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped=Bitmap.createBitmap(padded,0,0,width,height)
                    try {
                        val out=ByteArrayOutputStream()
                        check(cropped.compress(Bitmap.CompressFormat.JPEG,75,out))
                        jpeg=out.toByteArray().takeIf{it.size<=3_000_000}
                    }finally{if(cropped!==padded)cropped.recycle()}
                }finally{padded.recycle()}
            }catch(_:Exception){}finally{image.close()}
            cleanup()
            val bytes=jpeg
            if(bytes==null){finishFailure("Could not encode screenshot.");return@setOnImageAvailableListener}
            val id=commandId?:return@setOnImageAvailableListener
            val credential=device?:return@setOnImageAvailableListener
            worker.execute{
                try {
                    if(valid() && relay.call("device-poll",JSONObject().put("authorize_command_id",id),credential.token).optBoolean("authorized") && valid()){
                        val result=JSONObject().put("image_base64",Base64.encodeToString(bytes,Base64.NO_WRAP)).put("mime_type","image/jpeg").put("width",width).put("height",height).put("platform","android")
                        relay.call("device-result",JSONObject().put("command_id",id).put("result",result),credential.token)
                    }
                }catch(_:Exception){}finally{main.post{stopSelf()}}
            }
        },main)
        display=p.createVirtualDisplay("McpOS one-shot",width,height,metrics.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,imageReader.surface,null,main)
    }
    private fun finishFailure(message:String){
        if(cancelled.getAndSet(true))return
        frameTaken=true
        cleanup()
        val id=commandId
        val credential=device
        if(id!=null&&credential!=null&&!worker.isShutdown)worker.execute{
            runCatching{relay.call("device-result",JSONObject().put("command_id",id).put("result",JSONObject()).put("error_message",message),credential.token)}
            main.post{stopSelf()}
        }else stopSelf()
    }
    private fun cleanup(){
        runCatching{reader?.setOnImageAvailableListener(null,null)}
        runCatching{display?.release()};display=null
        runCatching{reader?.close()};reader=null
        val p=projection;projection=null
        runCatching{p?.unregisterCallback(callback)}
        runCatching{p?.stop()}
    }
    override fun onDestroy(){
        cancelled.set(true);main.removeCallbacksAndMessages(null);cleanup()
        session?.captureFinished()
        worker.shutdownNow()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
