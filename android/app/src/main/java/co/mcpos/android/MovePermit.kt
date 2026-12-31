package co.mcpos.android

/** Main thread only. Each step gets a separate, single-use authorization. */
internal class MovePermit {
    enum class State { WAIT, DENIED, REFRESH, READY, USED }
    private var completed:Long?=null
    private var granted=false
    private var used=false
    private var listener:(()->Unit)?=null
    fun whenResolved(callback:()->Unit){
        if(completed!=null)callback() else {
            check(listener==null)
            listener=callback
        }
    }
    fun consumeForFrame(now:Long,sampledAt:Long):Boolean =
        now-sampledAt in 0L..250L && consume(now)
    fun resolve(now:Long,allowed:Boolean){
        if(completed!=null || used)return
        completed=now
        granted=allowed
        val callback=listener
        listener=null
        callback?.invoke()
    }
    fun state(now:Long):State {
        if(used)return State.USED
        val at=completed?:return State.WAIT
        if(!granted)return State.DENIED
        if(now-at !in 0L..150L)return State.REFRESH
        return State.READY
    }
    fun consume(now:Long):Boolean {
        if(state(now)!=State.READY)return false
        used=true
        return true
    }
}
