package co.mcpos.android

import org.junit.Assert.*
import org.junit.Test

class AutoPolicyTest {
    @Test fun selectedControlsOnly(){
        for((action,command) in mapOf("observe" to "desktop.accessibility", "visual_batch" to "input.pointer.scroll", "snapshot" to "desktop.accessibility","tap" to "input.pointer.click","swipe" to "input.pointer.scroll","drag" to "input.pointer.scroll","batch" to "input.pointer.scroll","scroll" to "input.pointer.scroll","launch" to "desktop.launch","text" to "input.keyboard.type","key" to "input.keyboard.shortcut")){
            assertTrue(AutoPolicy.approve(true,command,true,true,action))
            assertFalse(AutoPolicy.approve(false,command,true,true,action))
            assertFalse(AutoPolicy.approve(true,command,false,true,action))
            assertFalse(AutoPolicy.approve(true,command,true,false,action))
        }
    }
    @Test fun browserInputRejectsUnknownAndSensitiveEditors(){
        val pkg="com.sec.android.app.sbrowser"
        val multiline=0x20000
        for(variation in listOf(0,0x50,0xa0)){
            assertTrue(AutoPolicy.browserEditorAllowed(pkg,multiline or 1 or variation,0,"Summary"))
        }
        for(type in listOf(0,1,2,multiline or 2,multiline or 0x81,multiline or 0x91,multiline or 0xe1,multiline or 0xd1,multiline or 0x11,multiline or 0x21)){
            assertFalse(AutoPolicy.browserEditorAllowed(pkg,type,0,"Summary"))
        }
        for(label in listOf("Password","Security code","OTP","Payment card","Secret token","Private account")){
            assertFalse(AutoPolicy.browserEditorAllowed(pkg,multiline or 1,0,label))
        }
        assertFalse(AutoPolicy.browserEditorAllowed(pkg,multiline or 1,0x1000000,"Summary"))
        assertFalse(AutoPolicy.browserEditorAllowed("com.example.other",multiline or 1,0,"Summary"))
    }
    @Test fun keyboardKeysRequireExactVisibleButton(){
        val keys=AutoPolicy.keyboardLabels("character","a")
        assertEquals(setOf("a"),keys)
        assertTrue(AutoPolicy.recognisedKeyboardButton("a","","android.widget.Button",true,true,true,keys))
        assertFalse(AutoPolicy.recognisedKeyboardButton("a","suggestion","android.widget.Button",true,true,true,keys))
        assertFalse(AutoPolicy.recognisedKeyboardButton("A","","android.widget.Button",true,true,true,keys))
        assertFalse(AutoPolicy.recognisedKeyboardButton("a","","android.widget.TextView",true,true,true,keys))
        assertFalse(AutoPolicy.recognisedKeyboardButton("a","","android.widget.Button",true,false,true,keys))
        assertFalse(AutoPolicy.recognisedKeyboardButton("a","","android.widget.Button",false,true,true,keys))
        assertFalse(AutoPolicy.recognisedKeyboardButton("a","","android.widget.Button",true,true,false,keys))
        for(text in listOf("","ab","\n","é"," "))assertTrue(AutoPolicy.keyboardLabels("character",text).isEmpty())
        assertTrue("Space" in AutoPolicy.keyboardLabels("space",""))
        assertTrue("Delete" in AutoPolicy.keyboardLabels("backspace",""))
        assertTrue(AutoPolicy.keyboardLabels("space","a").isEmpty())
        assertTrue(AutoPolicy.keyboardLabels("enter","").isEmpty())
    }
    @Test fun keyboardRecoveryRequiresEveryLocalGate(){
        for(auto in listOf(false,true))for(optedIn in listOf(false,true))
            for(authorized in listOf(false,true))for(allowed in listOf(false,true))
                assertEquals(auto&&optedIn&&authorized&&allowed,AutoPolicy.recoverKeyboard(auto,optedIn,authorized,allowed))
    }
    @Test fun sensitiveOrUnrecognizedActionsRemainManual(){
        for((action,command) in mapOf("text" to "input.keyboard.shortcut","key" to "input.keyboard.type","capture" to "screen.capture","tap" to "input.keyboard.type","launch" to "browser.open","unknown" to "desktop.status")){
            assertFalse(AutoPolicy.approve(true,command,true,true,action))
        }
    }
}
