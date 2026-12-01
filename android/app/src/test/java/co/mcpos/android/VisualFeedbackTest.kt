package co.mcpos.android

import org.junit.Assert.*
import org.junit.Test

class VisualFeedbackTest {
    @Test fun ignoresSmallCompressionNoiseAndUnchangedFrames(){
        val before=IntArray(576){0xff112233.toInt()}
        assertEquals(0.0,VisualFeedback.changedFraction(before,before),0.0)
        assertEquals(0.0,VisualFeedback.changedFraction(before,IntArray(576){0xff142536.toInt()}),0.0)
        val changed=before.copyOf()
        for(i in 0 until 144)changed[i]=0xffdd8822.toInt()
        assertEquals(0.25,VisualFeedback.changedFraction(before,changed),0.00001)
    }
    @Test fun colorPredicatesRejectWrongBlocksAndAllowShading(){
        val blue=IntArray(576){0xff2299ee.toInt()}
        val shaded=IntArray(576){0xff2696e9.toInt()}
        val green=IntArray(576){0xff55bb22.toInt()}
        assertTrue(VisualFeedback.matchesColor(blue,"#2299EE",30,0.9))
        assertTrue(VisualFeedback.matchesColor(shaded,"#2299EE",30,0.9))
        assertFalse(VisualFeedback.matchesColor(green,"#2299EE",90,0.65))
        assertTrue(VisualFeedback.matchesColor(green,null))
        val partial=blue.copyOf()
        for(i in 0 until 288)partial[i]=green[i]
        assertEquals(0.5,VisualFeedback.colorFraction(partial,"#2299EE",30),0.0)
        assertFalse(VisualFeedback.matchesColor(partial,"#2299EE",30,0.65))
        assertFalse(VisualFeedback.validColor("blue"))
        assertFalse(VisualFeedback.validColor("#aabbccdd"))
    }
    @Test fun rejectsInvalidRegions(){
        assertTrue(VisualFeedback.validRegion(.1,.2,.6,.8,.12))
        assertFalse(VisualFeedback.validRegion(.1,.2,.101,.8,.12))
        assertFalse(VisualFeedback.validRegion(.6,.2,.1,.8,.12))
        assertFalse(VisualFeedback.validRegion(-.1,.2,.6,.8,.12))
        assertFalse(VisualFeedback.validRegion(.1,.2,.6,1.1,.12))
        assertFalse(VisualFeedback.validRegion(.1,.2,.6,.8,0.0))
        assertFalse(VisualFeedback.validRegion(Double.NaN,.2,.6,.8,.12))
    }
}
