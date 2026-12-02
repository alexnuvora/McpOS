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
    fun recoverKeyboard(auto:Boolean,optedIn:Boolean,authorized:Boolean,allowedPackage:Boolean):Boolean =
        auto && optedIn && authorized && allowedPackage
    fun approve(enabled:Boolean,command:String,android:Boolean,allowedPackage:Boolean,action:String):Boolean =
        enabled && android && allowedPackage && actions[action]==command
}
