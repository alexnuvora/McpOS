package co.mcpos.android

import okhttp3.*
import okio.ByteString
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Single worker, one claim in flight. Never retry an ambiguous claim on another transport. */
internal class ClaimChannel(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(4,TimeUnit.SECONDS).pingInterval(15,TimeUnit.SECONDS).build()
) {
    private class Connection : WebSocketListener() {
        val opened = CountDownLatch(1)
        val waiting = AtomicBoolean()
        val replies = ArrayBlockingQueue<String>(1)
        @Volatile var failed = false
        @Volatile var socket: WebSocket? = null

        fun terminate() {
            failed = true
            opened.countDown()
            replies.offer("")
            socket?.cancel()
        }
        override fun onOpen(webSocket:WebSocket,response:Response) {
            if(failed) webSocket.cancel()
            opened.countDown()
        }
        override fun onMessage(webSocket:WebSocket,text:String) {
            if(!waiting.compareAndSet(true,false) || text.isEmpty() || text.length>262144 || !replies.offer(text)) terminate()
        }
        override fun onMessage(webSocket:WebSocket,bytes:ByteString) = terminate()
        override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) = terminate()
        override fun onClosing(webSocket:WebSocket,code:Int,reason:String) = terminate()
        override fun onClosed(webSocket:WebSocket,code:Int,reason:String) = terminate()
    }
    @Volatile private var closed=false
    @Volatile private var current:Connection?=null
    private var retryAt=0L
    private var failures=0
    val connected:Boolean get()=current?.let{!it.failed && it.opened.count==0L}==true

    fun claim(request:Request, fallback:()->String):String {
        if(closed) throw IOException("Session closed")
        if(System.nanoTime()<retryAt) return fallback()
        val c=current?.takeUnless{it.failed}?:Connection().also{current=it}
        var sent=false
        try {
            if(c.socket==null){
                c.socket=client.newWebSocket(request,c)
                if(!c.opened.await(5,TimeUnit.SECONDS)) throw IOException("Upgrade timed out")
            }
            if(closed || c.failed || !c.waiting.compareAndSet(false,true)) throw IOException("Connection unavailable")
            sent=c.socket!!.send("claim")
            if(!sent) throw IOException("Claim refused")
            val reply=c.replies.poll(5,TimeUnit.SECONDS)
            if(reply.isNullOrEmpty() || closed) throw IOException("Missing claim response")
            failures=0
            return reply
        } catch(e:IOException) {
            c.terminate()
            failures=(failures+1).coerceAtMost(5)
            retryAt=System.nanoTime()+TimeUnit.SECONDS.toNanos(1L shl failures)
            if(sent || closed) throw e
            return fallback()
        }
    }
    fun close(){
        closed=true
        current?.terminate()
    }
}
