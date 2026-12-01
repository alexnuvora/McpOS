package co.mcpos.android

/** A deterministic screen-change signal, not semantic recognition. */
internal object VisualFeedback {
    const val GRID=24
    const val COLOR_DELTA=48
    fun validRegion(left:Double,top:Double,right:Double,bottom:Double,minChanged:Double):Boolean =
        listOf(left,top,right,bottom,minChanged).all{it.isFinite()} &&
        left>=0.0 && top>=0.0 && right<=1.0 && bottom<=1.0 &&
        right-left>=0.02 && bottom-top>=0.02 && minChanged in 0.03..0.9

    fun validColor(value:String):Boolean = value.matches(Regex("#[0-9a-fA-F]{6}"))
    fun colorFraction(pixels:IntArray,color:String,tolerance:Int):Double {
        require(pixels.isNotEmpty() && validColor(color) && tolerance in 0..150)
        val target=color.substring(1).toInt(16)
        fun delta(a:Int,b:Int,shift:Int)=kotlin.math.abs(((a shr shift) and 255)-((b shr shift) and 255))
        return pixels.count { delta(it,target,16)+delta(it,target,8)+delta(it,target,0)<=tolerance }.toDouble()/pixels.size
    }
    fun matchesColor(pixels:IntArray,color:String?,tolerance:Int=90,minMatch:Double=0.65):Boolean =
        color==null || colorFraction(pixels,color,tolerance)>=minMatch

    fun changedFraction(before:IntArray,after:IntArray):Double {
        require(before.isNotEmpty() && before.size==after.size)
        fun delta(a:Int,b:Int,shift:Int)=kotlin.math.abs(((a shr shift) and 255)-((b shr shift) and 255))
        return before.indices.count{i->
            delta(before[i],after[i],16)+delta(before[i],after[i],8)+delta(before[i],after[i],0)>=COLOR_DELTA
        }.toDouble()/before.size
    }
}
