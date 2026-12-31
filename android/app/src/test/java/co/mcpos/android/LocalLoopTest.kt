package co.mcpos.android

import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class LocalLoopTest {
    @Test fun permitCannotBeReplayedOrRevived(){
        val p=MovePermit()
        assertFalse(p.consume(10))
        p.resolve(20,true)
        assertTrue(p.consume(170))
        assertFalse(p.consume(170))
        p.resolve(171,true)
        assertEquals(MovePermit.State.USED,p.state(172))
    }
    @Test fun deniedOrStalePermitsNeverDispatch(){
        val denied=MovePermit()
        denied.resolve(1,false)
        denied.resolve(2,true)
        assertFalse(denied.consume(2))
        val stale=MovePermit()
        stale.resolve(1,true)
        assertEquals(MovePermit.State.REFRESH,stale.state(152))
        assertFalse(stale.consume(152))
    }
    @Test fun frameFirstDispatchesImmediatelyWhenGrantArrives(){
        val p=MovePermit()
        var count=0
        p.whenResolved{if(p.consumeForFrame(190,10))count++}
        assertEquals(0,count)
        p.resolve(190,true)
        p.resolve(200,true)
        assertEquals(1,count)
    }
    @Test fun grantFirstUsesFreshFrameAndRejectsStaleFrames(){
        val p=MovePermit()
        p.resolve(300,true)
        assertFalse(p.consumeForFrame(301,10))
        var result=false
        p.whenResolved{result=p.consumeForFrame(340,340)}
        assertTrue(result)
        assertFalse(p.consumeForFrame(341,341))
    }
    @Test fun oneUpgradeForMultipleClaims(){
        val socket=ClaimChannel()
        val count=AtomicInteger()
        MockWebServer().use { server->
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
                override fun onMessage(webSocket:WebSocket,text:String){
                    if(text=="claim")webSocket.send("frame"+count.incrementAndGet())
                }
            }))
            val request=Request.Builder().url(server.url("/device-poll")).build()
            try {
                repeat(3){i-> assertEquals("frame"+(i+1),socket.claim(request){error("unexpected fallback")}) }
                assertTrue(socket.connected)
                assertEquals(1,server.requestCount)
            }finally{socket.close()}
            assertFalse(socket.connected)
            assertThrows(IOException::class.java){socket.claim(request){error("closed")}}
        }
    }
    @Test fun noReplayOnSocketLossAfterSend(){
        val socket=ClaimChannel()
        MockWebServer().use { server->
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
                override fun onMessage(webSocket:WebSocket,text:String){webSocket.close(1000,"test")}
            }))
            val request=Request.Builder().url(server.url("/device-poll")).build()
            try {
                assertThrows(IOException::class.java){socket.claim(request){error("duplicate claim")}}
            }finally{socket.close()}
        }
    }
    @Test fun failedUpgradeUsesHttpWithBackoff(){
        val socket=ClaimChannel()
        MockWebServer().use { server->
            server.enqueue(MockResponse().setResponseCode(503))
            val request=Request.Builder().url(server.url("/device-poll")).build()
            try {
                repeat(2){assertEquals("http",socket.claim(request){"http"})}
                assertEquals(1,server.requestCount)
            }finally{socket.close()}
        }
    }
}