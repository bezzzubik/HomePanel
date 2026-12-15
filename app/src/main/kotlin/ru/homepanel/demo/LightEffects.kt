package ru.homepanel.demo

import kotlin.math.*

internal fun interpolate(a:Int,b:Int,t:Double):Int{
    fun c(s:Int)=(((a shr s) and 255)*(1-t)+((b shr s) and 255)*t).roundToInt()
    return (c(16) shl 16) or (c(8) shl 8) or c(0)
}

// Colours use full scale so the dimmer is applied only once. HSV lamps
// carry the level in V. RGB-only lamps get the equivalent scaled channels.
data class LightFrame(val rgb:Int,val brightness:Int){
    fun targets(lamp:Thing):List<Target>{
        if(!lamp.supportsEffect || lamp.power!=true)throw Problem("Нужна включённая цветная лампа")
        require(rgb in 0..0xffffff && brightness in 1..100)
        val dim=lamp.dimmer
        if(lamp.tone.model=="hsv" || dim==null){
            return listOf(Target(rgb=scale(rgb,brightness/100.0)))
        }
        val step=((brightness-dim.low).toDouble()/dim.step).roundToInt()
        val level=dim.low+dim.step*step.coerceIn(if(dim.low==0)1 else 0,(dim.high-dim.low)/dim.step)
        return listOf(Target(rgb=rgb),Target(brightness=level))
    }
    fun simulateOn(lamp:Thing,now:Long):Thing{
        val commands=targets(lamp)
        val colored=simulate(lamp,commands.first(),now)
        return if(lamp.dimmer==null)colored else simulate(colored,commands.getOrNull(1)?:Target(brightness=brightness),now)
    }
    companion object{
        private fun scale(rgb:Int,f:Double):Int{
            fun channel(shift:Int)=(((rgb shr shift) and 255)*f).roundToInt().coerceIn(0,255)
            return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
        fun from(lamp:Thing):LightFrame{
            val rgb=lamp.tone.rgb?:if((lamp.tone.kelvin?:5000)<4000)0xFFDCAB else 0xFFFFFF
            val peak=maxOf(rgb shr 16 and 255,rgb shr 8 and 255,rgb and 255)
            val level=lamp.tone.hsvLevel?:lamp.dimmer?.level?:if(lamp.tone.rgb!=null)(peak*100.0/255).roundToInt() else 50
            return LightFrame(if(peak==0)0xFF740E else scale(rgb,255.0/peak),level.coerceIn(1,100))
        }
    }
}

val Thing.supportsEffect get()=kind==Kind.LIGHT && tone.colored &&
    (tone.model=="hsv" || dimmer==null || dimmer.low>0 || dimmer.high>=dimmer.step)

enum class LightEffect(val title:String){
    SLOW_FIRE("Медленный огонь");

    // A broad shared swell and two gentler waves keep adjacent bulbs in the
    // same warm palette without a synchronised flash or a loop boundary.
    fun frame(seconds:Double,index:Int=0,initial:LightFrame?=null):LightFrame{
        val phase=index*2.4
        fun wave(period:Double,offset:Double)=sin(2*PI*seconds/period+offset)
        val glow=.5+.34*wave(29.5,-.8)+.12*wave(14.1,phase)+.04*wave(8.5,1.5+phase)
        val hue=9+28*glow+2*wave(15.1,phase)
        val level=(28+46*glow).roundToInt()
        val color=hsvToRgb(hue,100-13*glow,100.0)!!
        if(initial==null || seconds>=8)return LightFrame(color,level)
        val t=(seconds/8).coerceIn(0.0,1.0)
        val blend=t*t*(3-2*t)
        return LightFrame(interpolate(initial.rgb,color,blend),
            (initial.brightness+(level-initial.brightness)*blend).roundToInt())
    }
}
