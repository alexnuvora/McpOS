package co.mcpos.android

/** Deliberately narrow: local app selection and an explicit Auto session are both required. */
internal object AutoPolicy {
    private val actions=mapOf(
        "observe" to "desktop.accessibility", "visual_batch" to "input.pointer.scroll", "snapshot" to "desktop.accessibility",
        "tap" to "input.pointer.click",
        "swipe" to "input.pointer.scroll",
        "drag" to "input.pointer.scroll",
        "batch" to "input.pointer.scroll",
        "scroll" to "input.pointer.scroll",
        "launch" to "desktop.launch",
        "text" to "input.keyboard.type",
        "key" to "input.keyboard.shortcut"
    )
    // Android InputType masks: allow only ordinary multiline text or web text.
    // Reject unknown variations, numeric, password, URI, email and private editors.
    fun browserEditorAllowed(pkg:String,inputType:Int,imeOptions:Int,label:String):Boolean {
        if(pkg!="com.sec.android.app.sbrowser")return false
        if((inputType and 0xf)!=1||(inputType and 0x20000)==0)return false
        if((inputType and 0xff0) !in setOf(0,0x50,0xa0))return false
        if((imeOptions and 0x1000000)!=0)return false
        val lower=label.lowercase(java.util.Locale.ROOT)
        return listOf("password","passcode","pin","security","verification","one-time","otp","payment","card","cvv","cvc","biometric","secret","token","auth","bank","account","private").none{lower.contains(it)}
    }
    fun keyboardLabels(key:String,text:String):Set<String> = when(key){
        "character" -> if(text.length==1&&text[0].code in 33..126)setOf(text) else emptySet()
        "space" -> if(text.isEmpty())setOf("Space","Space bar","Spacebar"," ") else emptySet()
        "backspace" -> if(text.isEmpty())setOf("Backspace","Delete","Delete key") else emptySet()
        else -> emptySet()
    }
    fun recognisedKeyboardButton(label:String,description:String,role:String,enabled:Boolean,visible:Boolean,clickable:Boolean,labels:Set<String>):Boolean =
        enabled&&visible&&clickable&&role in setOf("android.widget.Button","android.inputmethodservice.Keyboard.Key")&&
            labels.isNotEmpty()&&(label in labels||description in labels)&&
            (label.isEmpty()||label in labels)&&(description.isEmpty()||description in labels)
    fun recoverKeyboard(auto:Boolean,optedIn:Boolean,authorized:Boolean,allowedPackage:Boolean):Boolean =
        auto && optedIn && authorized && allowedPackage
    fun approve(enabled:Boolean,command:String,android:Boolean,allowedPackage:Boolean,action:String):Boolean =
        enabled && android && allowedPackage && actions[action]==command
}
