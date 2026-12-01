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
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val relay = Relay()
    private val generation = AtomicLong(0)
    @Volatile private var session = false
    @Volatile private var activityForeground = false
    @Volatile private var credential: DeviceCredential? = null
    private val poll = object : Runnable {
        override fun run() {
            if (!session || !activityForeground) return
            val epoch = generation.get()
            val device = credential ?: return
            worker.execute {
                var message = "Connected • status only"
                try {
                    fun active() = session && activityForeground && generation.get() == epoch
                    if (!active()) return@execute
                    val beat = relay.call("device-heartbeat", token=device.token)
                    check(beat.optString("device_id") == device.id)
                    if (!active()) return@execute
                    val cmd = relay.call("device-poll", token=device.token).optJSONObject("command")
                    if (cmd != null && active()) {
                        val id = cmd.getString("id")
                        val auth = relay.call("device-poll",JSONObject().put("authorize_command_id",id),device.token)
                        if (auth.optBoolean("authorized") && active()) {
                            val result = JSONObject().put("command_id",id)
                            if (cmd.optString("command") == "desktop.status") {
                                result.put("result",JSONObject().put("paired",true).put("connected",true)
                                    .put("device_id",device.id).put("platform","android")
                                    .put("agent_version",BuildConfig.VERSION_NAME).put("execution_enabled",false)
                                    .put("supported_commands",org.json.JSONArray(listOf("desktop.status"))))
                            } else {
                                result.put("result",JSONObject()).put("error_message","Android alpha supports status only.")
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
        root.addView(TextView(this).apply { text="Development alpha • Device status only\nNo screen, accessibility or input permissions."; textSize=15f; setTextColor(Color.LTGRAY) })
        status=TextView(this).apply { textSize=18f; setTextColor(Color.WHITE); setPadding(0,24,0,24) }; root.addView(status)
        code=EditText(this).apply { hint="Android pairing code"; inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; isSingleLine=true; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY) }; root.addView(code)
        pairButton=Button(this).apply { text="Pair Android device"; setOnClickListener { pair() } }; root.addView(pairButton)
        startButton=Button(this).apply { text="Start foreground connection"; setOnClickListener { if (credential != null && activityForeground && !session) { generation.incrementAndGet(); session=true; render(); handler.post(poll) } } }; root.addView(startButton)
        stopButton=Button(this).apply { text="Stop connection"; setOnClickListener { stopSession(); render() } }; root.addView(stopButton)
        forgetButton=Button(this).apply { text="Forget local pairing"; setOnClickListener { stopSession(); credential=null; vault.clear(); render() } }; root.addView(forgetButton)
        setContentView(ScrollView(this).apply { addView(root) }); render()
    }
    private fun render() {
        val paired = credential != null
        status.text = if (session) "Connecting…" else if (paired) "Paired • connection stopped" else "Not paired"
        code.isEnabled=!paired; pairButton.isEnabled=!paired && activityForeground; startButton.isEnabled=paired && !session && activityForeground
        stopButton.isEnabled=session; forgetButton.isEnabled=paired && !session
    }
    private fun pair() {
        val raw=code.text.toString().trim().uppercase(java.util.Locale.ROOT)
        if (!raw.matches(Regex("[A-HJ-NP-Z2-9]{10}"))) { status.text="Enter the 10-character Android pairing code."; return }
        pairButton.isEnabled=false; code.setText(""); status.text="Pairing…"
        worker.execute {
            try {
                val value=relay.pair(raw)
                vault.save(value); credential=value
                handler.post { if (!isDestroyed) render() }
            } catch (_:Exception) { handler.post { if (!isDestroyed) { render(); status.text="Pairing failed. Check your Android code and server availability." } } }
        }
    }
    private fun stopSession() { session=false; generation.incrementAndGet(); handler.removeCallbacks(poll) }
    override fun onResume() { super.onResume(); activityForeground=true; render() }
    override fun onPause() { activityForeground=false; stopSession(); render(); super.onPause() }
    override fun onDestroy() { stopSession(); worker.shutdownNow(); super.onDestroy() }
}
