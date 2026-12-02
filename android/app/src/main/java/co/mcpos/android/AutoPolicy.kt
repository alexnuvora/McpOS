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
    fun recoverKeyboard(auto:Boolean,optedIn:Boolean,authorized:Boolean,allowedPackage:Boolean):Boolean =
        auto && optedIn && authorized && allowedPackage
    fun approve(enabled:Boolean,command:String,android:Boolean,allowedPackage:Boolean,action:String):Boolean =
        enabled && android && allowedPackage && actions[action]==command
}
