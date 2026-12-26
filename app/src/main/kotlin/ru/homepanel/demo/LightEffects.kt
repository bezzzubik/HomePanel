package ru.homepanel.demo

import kotlin.math.*

internal fun interpolate(a:Int,b:Int,t:Double):Int{
    fun c(s:Int)=(((a shr s) and 255)*(1-t)+((b shr s) and 255)*t).roundToInt()
    return (c(16) shl 16) or (c(8) shl 8) or c(0)
}

// Compute HSV from the full colour before applying brightness. Rounding
// dimmed RGB channels first makes the hue wobble at low brightness.
data class LightFrame(val rgb:Int,val brightness:Int){
    fun targets(lamp:Thing):List<Target>{
        if(!lamp.supportsEffect || lamp.power!=true)throw Problem("Нужна включённая цветная лампа")
        require(rgb in 0..0xffffff && brightness in 1..100)
        val dim=lamp.dimmer
        if(lamp.tone.model=="hsv")return listOf(Target(rgb=rgb,hsvLevel=brightness))
        if(dim==null)return listOf(Target(rgb=scale(rgb,brightness/100.0)))
        val step=((brightness-dim.low).toDouble()/dim.step).roundToInt()
        val level=dim.low+dim.step*step.coerceIn(if(dim.low==0)1 else 0,(dim.high-dim.low)/dim.step)
        return listOf(Target(rgb=rgb),Target(brightness=level))
    }
    fun simulateOn(lamp:Thing,now:Long):Thing{
        val commands=targets(lamp)
        val tint=if(lamp.tone.model=="hsv")Target(rgb=scale(rgb,brightness/100.0)) else commands.first()
        val colored=simulate(lamp,tint,now)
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

// The two warm stops keep the transition between red and green bright.
private val garland=listOf(Hsv(2,94,58),Hsv(43,88,76),Hsv(145,96,52),Hsv(37,48,68))

enum class LightEffect(val title:String,val shortTitle:String,val icon:String){
    SLOW_FIRE("Медленный огонь","Огонь","fire"),
    NEW_YEAR("Новый год","Новый год","tree"),
    AURORA("Северное сияние","Сияние","aurora"),
    GOLDEN_SPARKS("Золотые искры","Искры","preset"),
    CHASE("Бегущие огни","Огни","effects"),
    SNOW("Снежный вихрь","Вихрь","snow");

    // Never advance more than one normal step, even after a slow reply.
    val intervalMs=750L
    fun advanceSeconds(elapsedNanos:Long)=(elapsedNanos/1e9).coerceIn(0.0,intervalMs/1000.0)

    fun frame(seconds:Double,index:Int=0,initial:LightFrame?=null,lampCount:Int=1):LightFrame{
        val fadeSeconds=when(this){
            SLOW_FIRE->24.0
            CHASE,SNOW->3.0
            else->18.0
        }
        fun ease(t:Double)=t*t*(3-2*t)
        fun light(hue:Double,saturation:Double,level:Double):LightFrame{
            val color=hsvToRgb(hue,saturation,100.0)!!
            if(initial==null || seconds>=fadeSeconds)return LightFrame(color,level.roundToInt())
            val blend=ease((seconds/fadeSeconds).coerceIn(0.0,1.0))
            return LightFrame(interpolate(initial.rgb,color,blend),
                (initial.brightness+(level-initial.brightness)*blend).roundToInt())
        }
        // Spread the cycle over the lit bulbs only. Fade into the first
        // colours before travelling, even on a single bulb.
        val elapsed=if(initial==null)seconds else (seconds-fadeSeconds).coerceAtLeast(.0)
        fun cycle(period:Double,offset:Double=.0)=(elapsed+offset)/period+index.toDouble()/lampCount
        return when(this){
            SLOW_FIRE->{
                // Keep the original continuous wave and its one-point brightness step.
                val phase=index*2.4
                fun wave(period:Double,offset:Double)=sin(2*PI*seconds/period+offset)
                val glow=.5+.37*wave(132.0,-.8)+.10*wave(85.0,phase)+.03*wave(56.0,1.5+phase)
                light(9+28*glow+2*wave(82.0,phase),100-13*glow,28+46*glow)
            }
            NEW_YEAR,CHASE->{
                // Offset by 1/16 of a turn so three bulbs start in red, green and gold.
                // Speed up the wave without increasing the rate of network commands.
                val period=if(this==CHASE)12.0 else 96.0
                val position=(cycle(period,period/16)%1.0)*garland.size
                val i=position.toInt()
                val a=garland[i]
                val b=garland[(i+1)%garland.size]
                val t=ease(position-i)
                fun mix(x:Int,y:Int)=x+(y-x)*t
                light(mix(a.h,b.h),mix(a.s,b.s),mix(a.v,b.v))
            }
            AURORA->{
                val angle=2*PI*cycle(120.0)
                light(216-58*cos(angle),64+14*sin(angle),56+14*cos(angle+.8))
            }
            GOLDEN_SPARKS->{
                val wave=.5+.5*cos(2*PI*cycle(30.0))
                val sparkle=wave*wave
                light(31+12*sparkle,84-46*sparkle,42+36*sparkle)
            }
            SNOW->{
                val angle=2*PI*cycle(9.0)
                val crest=.5+.5*cos(angle)
                light(218+38*sin(angle),80-69*crest*crest,46+36*crest)
            }
        }
    }
}
