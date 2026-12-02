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
    @Test fun sensitiveOrUnrecognizedActionsRemainManual(){
        for((action,command) in mapOf("text" to "input.keyboard.shortcut","key" to "input.keyboard.type","capture" to "screen.capture","tap" to "input.keyboard.type","launch" to "browser.open","unknown" to "desktop.status")){
            assertFalse(AutoPolicy.approve(true,command,true,true,action))
        }
    }
}
