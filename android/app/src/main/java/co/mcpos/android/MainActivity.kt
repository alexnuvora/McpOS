package co.mcpos.android

import android.app.*
import android.content.Intent
import android.os.*
import android.view.WindowManager
import android.widget.*
import android.graphics.Color
import java.util.concurrent.Executors

class MainActivity:Activity(){
    private lateinit var vault:CredentialVault
    private lateinit var status:TextView
    private lateinit var code:EditText
    private lateinit var pairButton:Button
    private lateinit var startButton:Button
    private lateinit var stopButton:Button
    private lateinit var forgetButton:Button
    private lateinit var allowCapture:CheckBox
    private lateinit var allowControl:CheckBox
    private lateinit var auto:CheckBox
    private lateinit var autoCapture:CheckBox
    private lateinit var keyboardRecovery:CheckBox
    private lateinit var browserInput:CheckBox
    private lateinit var visibleKeyboard:CheckBox
    private lateinit var choose:Button
    private lateinit var enableAccess:Button
    private val worker=Executors.newSingleThreadExecutor()
    private val handler=Handler(Looper.getMainLooper())
    private val relay=Relay()
    private var credential:DeviceCredential?=null
    private var pairing=false
    private var notice:String?=null
    private var selected=mutableSetOf<String>()
    private val refresh=object:Runnable{override fun run(){if(!isDestroyed){render();handler.postDelayed(this,1500)}}}
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        vault=CredentialVault(this);credential=vault.load()
        selected=state?.getStringArrayList("selected_apps")?.filter{AppSelection.eligible(it,packageName)}?.toMutableSet()?:mutableSetOf()
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(32,48,32,32);setBackgroundColor(Color.rgb(12,18,28))}
        root.addView(TextView(this).apply{text="McpOS Android";textSize=27f;setTextColor(Color.WHITE)})
        root.addView(TextView(this).apply{text="Private control alpha • 30-minute connection\nManual or scoped Auto mode. Only locally selected apps may be controlled.";textSize=15f;setTextColor(Color.LTGRAY)})
        status=TextView(this).apply{textSize=18f;setTextColor(Color.WHITE);setPadding(0,24,0,24)};root.addView(status)
        code=EditText(this).apply{hint="Android pairing code";isSingleLine=true;setTextColor(Color.WHITE);setHintTextColor(Color.LTGRAY)};root.addView(code)
        pairButton=Button(this).apply{text="Pair Android device";setOnClickListener{pair()}};root.addView(pairButton)
        allowCapture=CheckBox(this).apply{text="Allow screenshot requests";setTextColor(Color.WHITE)};root.addView(allowCapture)
        allowControl=CheckBox(this).apply{text="Allow requests to inspect and control selected apps";setTextColor(Color.WHITE)};root.addView(allowControl)
        auto=CheckBox(this).apply{text="Auto-approve controls and keyboard actions for selected apps";setTextColor(Color.WHITE)};root.addView(auto)
        autoCapture=CheckBox(this).apply{text="Automatically share selected app screenshots in Auto mode";setTextColor(Color.WHITE)};root.addView(autoCapture)
        keyboardRecovery=CheckBox(this).apply{text="Temporarily hide keyboard to recover browser editor focus";setTextColor(Color.WHITE)};root.addView(keyboardRecovery)
        browserInput=CheckBox(this).apply{text="Allow replacing focused browser text and URL fields (Android 13+)";setTextColor(Color.WHITE)};root.addView(browserInput)
        visibleKeyboard=CheckBox(this).apply{text="Allow recognised on-screen keyboard keys in Samsung Internet (Android 13+)";setTextColor(Color.WHITE)};root.addView(visibleKeyboard)
        choose=Button(this).apply{text="Choose allowed apps";setOnClickListener{pickApps()}};root.addView(choose)
        enableAccess=Button(this).apply{text="Open Android accessibility settings";setOnClickListener{
            AlertDialog.Builder(this@MainActivity).setTitle("Optional Android accessibility access").setMessage("McpOS can inspect visible labels, tap, swipe and enter text with manual approval or explicit Auto session permission, within apps you select. The session is visible and can be stopped. Never select sensitive financial, authentication or private apps. This is optional; Android controls can be disabled in Settings.").setPositiveButton("Open settings"){_,_->startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))}.setNegativeButton("Cancel",null).show()
        }};root.addView(enableAccess)
        startButton=Button(this).apply{text="Start background connection";setOnClickListener{start()}};root.addView(startButton)
        stopButton=Button(this).apply{text="Stop connection";setOnClickListener{notice=null;stopService(Intent(this@MainActivity,ControlSession::class.java));render()}};root.addView(stopButton)
        forgetButton=Button(this).apply{text="Forget local pairing";setOnClickListener{
            if(ControlSession.current==null){credential=null;selected.clear();notice=null;vault.clear();render()}
        }};root.addView(forgetButton)
        setContentView(ScrollView(this).apply{addView(root)});render()
    }
    private fun pickApps(){
        val apps=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
            .filter{AppSelection.eligible(it.activityInfo.packageName,packageName)}
            .distinctBy{it.activityInfo.packageName}.sortedBy{it.loadLabel(packageManager).toString().lowercase()}
        val names=apps.map{it.loadLabel(packageManager).toString()+" ("+it.activityInfo.packageName+")"}.toTypedArray()
        val choices=BooleanArray(apps.size){apps[it].activityInfo.packageName in selected}
        AlertDialog.Builder(this).setTitle("Select any non-sensitive apps").setMultiChoiceItems(names,choices){_,i,on->choices[i]=on}
            .setPositiveButton("Save"){_,_->selected=AppSelection.selected(apps.map{it.activityInfo.packageName},choices,packageName).toMutableSet();notice=null;render()}
            .setNegativeButton("Cancel",null).show()
    }
    private fun start(){
        if(credential==null||ControlSession.current!=null)return
        if(!getSystemService(NotificationManager::class.java).areNotificationsEnabled()){
            if(Build.VERSION.SDK_INT>=33)requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),702)
            notice="Allow notifications, then press Start again.";render();return
        }
        if(allowControl.isChecked&&(PhoneAccessibility.instance==null||selected.isEmpty())){notice="Select apps and enable McpOS accessibility first.";render();return}
        val automatic=allowControl.isChecked&&auto.isChecked
        val automaticCapture=automatic&&allowCapture.isChecked&&autoCapture.isChecked
        val i=Intent(this,ControlSession::class.java).putExtra("controls",allowControl.isChecked).putExtra("share",allowCapture.isChecked)
            .putExtra("auto",automatic).putExtra("keyboard_recovery",automatic&&keyboardRecovery.isChecked).putExtra("browser_input",automatic&&Build.VERSION.SDK_INT>=33&&browserInput.isChecked).putExtra("visible_keyboard",automatic&&Build.VERSION.SDK_INT>=33&&visibleKeyboard.isChecked).putExtra("auto_capture",automaticCapture).putStringArrayListExtra("allowed",ArrayList(selected))
        fun launch(){notice=null;runCatching{startForegroundService(i)}.onFailure{notice="Unable to start the session.";render()}}
        if(automatic){
            AlertDialog.Builder(this).setTitle("Start scoped Auto session?")
                .setMessage("For the next 30 minutes, McpOS can launch and inspect selected apps, tap, swipe, drag, scroll and execute pointer batches, replace focused non-sensitive text and press Back or Enter without individual approval. Enter may submit the current form. Visual batches require your separate app screenshot opt-in and check changes in specified regions. Optional keyboard recovery temporarily hides the soft keyboard to reveal an editor; it restores the previous mode after the attempt. Optional native browser input replaces the focused non-sensitive text or URL field, with new text up to 200 characters, for an existing field of at most 2,000 characters. It checks the complete field and selection locally and never returns or logs field contents. Optional visible keyboard controls press recognised letter, symbol, space or backspace keys only while Samsung Internet has a confirmed non-sensitive text or URL editor. No keyboard screenshots or suggestion data are shared. Manual mode still requires individual approvals. Whole-screen capture always requires Android consent.\n\nSelected apps:\n"+selected.sorted().joinToString("\n")+"\n\nAutomatic app screenshots: "+if(automaticCapture)"ON — only the approved app window" else "OFF")
                .setPositiveButton("Start Auto session"){_,_->launch()}.setNegativeButton("Cancel",null).show()
        }else launch()
    }
    private fun render(){
        val running=ControlSession.current!=null
        val paired=credential!=null
        if(!pairing)status.text=ControlSession.current?.status()?:notice?:if(paired)"Paired • connection stopped" else "Not paired"
        code.isEnabled=!paired&&!pairing;pairButton.isEnabled=!paired&&!pairing
        startButton.isEnabled=paired&&!running;stopButton.isEnabled=running;forgetButton.isEnabled=paired&&!running
        allowCapture.isEnabled=!running;allowControl.isEnabled=!running;choose.isEnabled=!running;enableAccess.isEnabled=!running
        auto.isEnabled=!running&&allowControl.isChecked;autoCapture.isEnabled=!running&&allowControl.isChecked&&auto.isChecked&&allowCapture.isChecked
        keyboardRecovery.isEnabled=!running&&allowControl.isChecked&&auto.isChecked
        browserInput.isEnabled=!running&&allowControl.isChecked&&auto.isChecked&&Build.VERSION.SDK_INT>=33
        visibleKeyboard.isEnabled=!running&&allowControl.isChecked&&auto.isChecked&&Build.VERSION.SDK_INT>=33
        choose.text="Choose allowed apps ("+selected.size+")"
    }
    private fun pair(){
        if(pairing||credential!=null)return
        val raw=code.text.toString().trim().uppercase(java.util.Locale.ROOT)
        if(!raw.matches(Regex("[A-HJ-NP-Z2-9]{10}"))){notice="Enter the 10-character Android code.";render();return}
        notice=null;pairing=true;code.setText("");status.text="Pairing…";render()
        worker.execute{
            val result=runCatching{relay.pair(raw).also{vault.save(it)}}.getOrNull()
            handler.post{pairing=false;if(!isDestroyed){credential=result;notice=if(result==null)"Pairing failed." else null;render()}}
        }
    }
    override fun onSaveInstanceState(outState:Bundle){outState.putStringArrayList("selected_apps",ArrayList(selected));super.onSaveInstanceState(outState)}
    override fun onResume(){super.onResume();credential=vault.load();handler.removeCallbacks(refresh);handler.post(refresh)}
    override fun onPause(){handler.removeCallbacks(refresh);super.onPause()}
    override fun onDestroy(){handler.removeCallbacks(refresh);worker.shutdown();super.onDestroy()}
}
