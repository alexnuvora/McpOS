package co.mcpos.android

import org.junit.Assert.*
import org.junit.Test

class BrowserTextReplacementTest {
    private class Fake(var value:String):BrowserTextReplacement.Editor {
        var active=true
        var start=value.length/2
        var end=start
        var offset=0
        var commits=0
        var selects=0
        var selectionWorks=true
        var duringSelection:(()->Unit)?=null
        var uncertain=false
        var samplesUnavailable=false
        override fun current()=active
        override fun sample()=if(samplesUnavailable)null else BrowserTextReplacement.Sample(value,offset,start,end)
        override fun select(start:Int,end:Int){
            selects++
            if(selectionWorks){this.start=start;this.end=end}
            duringSelection?.invoke()
        }
        override fun commit(text:String){
            commits++
            value=value.substring(0,start)+text+value.substring(end)
            start=text.length;end=start
            if(uncertain)throw IllegalStateException("Dispatch outcome unknown")
        }
    }
    @Test fun replacesExistingUrlInsteadOfAppendingAtCursor(){
        val editor=Fake("https://www.linkedin.com/in/old-profile/")
        val url="https://www.linkedin.com/in/test-profile/"
        assertEquals(BrowserTextReplacement.Outcome.DISPATCHED,BrowserTextReplacement.replace(editor,url))
        assertEquals(url,editor.value)
        assertEquals(1,editor.commits)
        assertTrue(BrowserTextReplacement.verified(editor,url))
    }
    @Test fun supportsEmptyAndAlreadySelectedFields(){
        for(value in listOf("","existing text")){
            val editor=Fake(value).apply{start=0;end=value.length}
            assertEquals(BrowserTextReplacement.Outcome.DISPATCHED,BrowserTextReplacement.replace(editor,"new"))
            assertEquals("new",editor.value)
            assertEquals(0,editor.selects)
            assertEquals(1,editor.commits)
        }
    }
    @Test fun rejectsUnknownOrTruncatedSamplesBeforeSelection(){
        val cases=listOf(Fake("x").apply{offset=1},Fake("x".repeat(2001)),
            Fake("x").apply{start=-1},Fake("x").apply{end=2},
            Fake("x").apply{samplesUnavailable=true},Fake("x").apply{active=false})
        for(editor in cases){
            val expected=when {
                !editor.active -> BrowserTextReplacement.Outcome.UNAVAILABLE
                editor.samplesUnavailable -> BrowserTextReplacement.Outcome.SAMPLE_UNAVAILABLE
                else -> BrowserTextReplacement.Outcome.SAMPLE_INCOMPLETE
            }
            assertEquals(expected,BrowserTextReplacement.replace(editor,"new"))
            assertEquals(0,editor.selects);assertEquals(0,editor.commits)
        }
    }
    @Test fun neverTypesWhenFocusContentOrSelectionChanges(){
        val cases=listOf(Fake("original").apply{selectionWorks=false},
            Fake("original").apply{duringSelection={active=false}},
            Fake("original").apply{duringSelection={value="modified"}},
            Fake("original").apply{duringSelection={samplesUnavailable=true}})
        for(editor in cases){
            assertEquals(BrowserTextReplacement.Outcome.SELECTION_CHANGED,BrowserTextReplacement.replace(editor,"new"))
            assertEquals(0,editor.commits)
        }
    }
    @Test fun uncertainDispatchIsNeverReplayed(){
        val editor=Fake("original").apply{uncertain=true}
        assertEquals(BrowserTextReplacement.Outcome.DISPATCH_UNCERTAIN,BrowserTextReplacement.replace(editor,"new"))
        assertEquals(1,editor.commits)
    }
    @Test fun verificationRequiresSameEditorAndExactTextAndCursor(){
        val editor=Fake("new").apply{start=3;end=3}
        assertTrue(BrowserTextReplacement.verified(editor,"new"))
        editor.active=false;assertFalse(BrowserTextReplacement.verified(editor,"new"))
        editor.active=true;editor.start=0;assertFalse(BrowserTextReplacement.verified(editor,"new"))
        editor.start=3;assertFalse(BrowserTextReplacement.verified(editor,"other"))
    }
}
