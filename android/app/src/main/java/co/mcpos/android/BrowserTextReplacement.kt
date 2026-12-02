package co.mcpos.android

/** Bounded local-only text checks. Never log or serialize these samples. */
internal object BrowserTextReplacement {
    const val LIMIT=2000
    data class Sample(val text:String,val offset:Int,val start:Int,val end:Int) {
        fun complete()=offset==0&&text.length<=LIMIT&&start in 0..text.length&&end in 0..text.length
    }
    interface Editor {
        fun current():Boolean
        fun sample():Sample?
        fun select(start:Int,end:Int)
        fun commit(text:String)
    }
    enum class Outcome { UNAVAILABLE, SAMPLE_UNAVAILABLE, SAMPLE_INCOMPLETE, SELECTION_CHANGED, DISPATCH_UNCERTAIN, DISPATCHED }
    fun replace(editor:Editor,text:String):Outcome {
        if(!editor.current())return Outcome.UNAVAILABLE
        val before=editor.sample()?:return Outcome.SAMPLE_UNAVAILABLE
        if(!before.complete())return Outcome.SAMPLE_INCOMPLETE
        if(!editor.current())return Outcome.UNAVAILABLE
        // Empty or fully selected editors already have the required selection.
        // Avoid an unnecessary asynchronous selection operation in web textareas.
        if(before.start!=0||before.end!=before.text.length)editor.select(0,before.text.length)
        // Selection is asynchronous on Android. A synchronous read must confirm
        // the complete unchanged field is selected before replacing anything.
        val selected=editor.sample()
        if(!editor.current()||selected==null||!selected.complete()||selected.text!=before.text||
            selected.start!=0||selected.end!=before.text.length)return Outcome.SELECTION_CHANGED
        return try{editor.commit(text);Outcome.DISPATCHED}catch(_:Exception){Outcome.DISPATCH_UNCERTAIN}
    }
    fun verified(editor:Editor,text:String):Boolean {
        if(!editor.current())return false
        val after=editor.sample()?:return false
        return editor.current()&&after.complete()&&after.text==text&&after.start==text.length&&after.end==text.length
    }
}
