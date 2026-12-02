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
