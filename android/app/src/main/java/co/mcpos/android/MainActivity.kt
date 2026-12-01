package co.mcpos.android

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.*
import android.graphics.Color
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class MainActivity : Activity() {
    private lateinit var vault: CredentialVault
    private lateinit var status: TextView
    private lateinit var code: EditText
    private lateinit var pairButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var forgetButton: Button
    private lateinit var allowCapture: CheckBox
    private var pendingCapture: String? = null
    private var pendingExpiry: Long = 0L
    private var captureDialog: android.app.AlertDialog? = null
    private var pairing = false
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val relay = Relay()
    private val generation = AtomicLong(0)
    @Volatile private var session = false
    @Volatile private var activityForeground = false
    @Volatile private var captureEnabled = false
    @Volatile private var credential: DeviceCredential? = null
    private val poll = object : Runnable {
        override fun run() {
            if (!session || !activityForeground) return
            val epoch = generation.get()
            val device = credential ?: return
            worker.execute {
                var message = "Connected • status session active"
                try {
                    fun active() = session && activityForeground && generation.get() == epoch
                    if (!active()) return@execute
                    val beat = relay.call("device-heartbeat", JSONObject().put("android_status_enabled",true).put("android_capture_version",if(captureEnabled && notificationsAllowed()) 1 else 0),device.token)
                    check(beat.optString("device_id") == device.id)
                    if (!active()) return@execute
                    val cmd = relay.call("device-poll", token=device.token).optJSONObject("command")
                    if (cmd != null && active()) {
                        val id = cmd.getString("id")
                        if (cmd.optString("command") == "screen.capture" && captureEnabled && notificationsAllowed()) {
                            val expiry = runCatching { java.time.Instant.parse(cmd.getString("expires_at")).toEpochMilli() }.getOrDefault(0L)
                            handler.post { if (active()) offerCapture(id,expiry) }
                            return@execute
                        }
                        val auth = relay.call("device-poll",JSONObject().put("authorize_command_id",id),device.token)
                        if (auth.optBoolean("authorized") && active()) {
                            val result = JSONObject().put("command_id",id)
                            if (cmd.optString("command") == "desktop.status") {
                                result.put("result",JSONObject().put("paired",true).put("connected",true)
                                    .put("device_id",device.id).put("platform","android")
                                    .put("agent_version",BuildConfig.VERSION_NAME).put("execution_enabled",false)
                                    .put("supported_commands",org.json.JSONArray(if(captureEnabled && notificationsAllowed()) listOf("desktop.status","screen.capture") else listOf("desktop.status"))))
                            } else {
                                result.put("result",JSONObject()).put("error_message","Android command unsupported or local screenshot permission is off.")
                            }
                            if (active()) relay.call("device-result",result,device.token)
                        }
                    }
                } catch (e: RelayFailure) {
                    message = if (e.status == 401) "Pairing revoked or expired. Forget locally and pair again." else "Relay unavailable. Retrying while session is active."
                    if (e.status == 401) { session=false; generation.incrementAndGet() }
                } catch (_: Exception) { message = "Connection unavailable. Check network." }
                handler.post {
                    if (!isDestroyed && activityForeground && generation.get() == epoch && session) {
                        status.text = message; handler.postDelayed(this,5000)
                    } else if (!isDestroyed && activityForeground && !session) { render(); status.text = message }
                }
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        vault = CredentialVault(this); credential = vault.load()
        val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(32,48,32,32); setBackgroundColor(Color.rgb(12,18,28)) }
        root.addView(TextView(this).apply { text="McpOS Android"; textSize=27f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply { text="Development alpha • Status and one-shot screenshots\nEach screenshot requires your approval and Android consent."; textSize=15f; setTextColor(Color.LTGRAY) })
        status=TextView(this).apply { textSize=18f; setTextColor(Color.WHITE); setPadding(0,24,0,24) }; root.addView(status)
        code=EditText(this).apply { hint="Android pairing code"; inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; isSingleLine=true; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY) }; root.addView(code)
        pairButton=Button(this).apply { text="Pair Android device"; setOnClickListener { pair() } }; root.addView(pairButton)
        startButton=Button(this).apply { text="Start foreground connection"; setOnClickListener { if (credential != null && activityForeground && !session) { generation.incrementAndGet(); session=true; render(); handler.post(poll) } } }; root.addView(startButton)
        stopButton=Button(this).apply { text="Stop connection"; setOnClickListener { stopSession(); render() } }; root.addView(stopButton)
        allowCapture=CheckBox(this).apply { text="Allow screenshot requests during this session"; setTextColor(Color.WHITE); setOnCheckedChangeListener { _, checked -> captureEnabled=checked; if(checked && android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),702) } }; root.addView(allowCapture)
        forgetButton=Button(this).apply { text="Forget local pairing"; setOnClickListener { stopSession(); credential=null; vault.clear(); render() } }; root.addView(forgetButton)
        setContentView(ScrollView(this).apply { addView(root) }); render()
    }
    private fun notificationsAllowed() = getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
    private fun render() {
        val paired = credential != null
        status.text = if (session) "Connecting…" else if (paired) "Paired • connection stopped" else "Not paired"
        code.isEnabled=!paired && !pairing; pairButton.isEnabled=!paired && activityForeground && !pairing; startButton.isEnabled=paired && !session && activityForeground && pendingCapture == null
        stopButton.isEnabled=session; forgetButton.isEnabled=paired && !session && pendingCapture == null; allowCapture.isEnabled=paired && !session && pendingCapture == null
    }
    private fun pair() {
        val raw=code.text.toString().trim().uppercase(java.util.Locale.ROOT)
        if (!raw.matches(Regex("[A-HJ-NP-Z2-9]{10}"))) { status.text="Enter the 10-character Android pairing code."; return }
        pairing=true; pairButton.isEnabled=false; code.setText(""); status.text="Pairing…"
        worker.execute {
            try {
                val value=relay.pair(raw)
                vault.save(value); credential=value
                handler.post { pairing=false; if (!isDestroyed) render() }
            } catch (_:Exception) { handler.post { pairing=false; if (!isDestroyed) { render(); status.text="Pairing failed. Check your Android code and server availability." } } }
        }
    }
    private fun stopSession() {
        val wasActive=session
        session=false; generation.incrementAndGet(); handler.removeCallbacks(poll)
        val device=credential
        if (wasActive && device != null && !worker.isShutdown) worker.execute {
            runCatching { relay.call("device-heartbeat", JSONObject().put("android_status_enabled",false),device.token) }
        }
    }
    private fun offerCapture(id:String, expiry:Long) {
        if (!session || !activityForeground || !captureEnabled || !notificationsAllowed() || pendingCapture != null || expiry <= System.currentTimeMillis()) {
            if(session && activityForeground) handler.postDelayed(poll,5000)
            return
        }
        pendingCapture=id; pendingExpiry=expiry
        captureDialog=android.app.AlertDialog.Builder(this)
            .setTitle("Share one screenshot with McpOS?")
            .setMessage("The connected AI requested one screenshot. Only continue if you want to share the selected screen or app. Do not share passwords or sensitive information.")
            .setPositiveButton("Choose screen") { _,_ ->
                captureDialog=null
                if (System.currentTimeMillis() >= pendingExpiry || !notificationsAllowed()) { denyCapture(); return@setPositiveButton }
                val manager=getSystemService(android.media.projection.MediaProjectionManager::class.java)
                startActivityForResult(manager.createScreenCaptureIntent(), 701)
            }
            .setNegativeButton("Deny") { _,_ -> denyCapture() }
            .setOnCancelListener { denyCapture() }.create()
        captureDialog?.show()
    }
    private fun denyCapture() {
        captureDialog=null
        val id=pendingCapture; pendingCapture=null
        val device=credential
        if(id!=null && device!=null && !worker.isShutdown) worker.execute {
            runCatching { relay.call("device-result",JSONObject().put("command_id",id).put("result",JSONObject()).put("error_message","Screenshot denied locally."),device.token) }
        }
        if(session && activityForeground) handler.postDelayed(poll,5000)
        render()
    }
    @Deprecated("Legacy activity result API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode != 701) return
        val id=pendingCapture ?: return
        if(resultCode != RESULT_OK || data == null || !notificationsAllowed() || System.currentTimeMillis() >= pendingExpiry) { denyCapture(); return }
        pendingCapture=null
        stopSession()
        val intent=android.content.Intent(this,OneShotCaptureService::class.java)
            .putExtra("command_id",id).putExtra("expires_at",pendingExpiry)
            .putExtra("consent",data)
        runCatching { startForegroundService(intent) }.onFailure { status.text="Could not start screenshot service." }
        render()
    }
    override fun onResume() { super.onResume(); activityForeground=true; render() }
    override fun onPause() { activityForeground=false; if(captureDialog != null) { captureDialog?.dismiss(); denyCapture() }; stopSession(); render(); super.onPause() }
    override fun onDestroy() { captureDialog?.dismiss(); captureDialog=null; stopSession(); worker.shutdown(); super.onDestroy() }
}
