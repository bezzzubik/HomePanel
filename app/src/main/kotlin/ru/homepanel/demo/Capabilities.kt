package ru.homepanel.demo

import com.google.gson.JsonObject
import java.util.Locale
import kotlin.math.*

// Actual sensor readings, desired settings and advertised limits are independent.
data class WaterHeat(val min:Double, val max:Double, val step:Double, val setting:Double?) {
    fun valid() = min.isFinite() && max.isFinite() && step.isFinite() &&
        min>=0 && max<=100 && min<=max && step>0 && (max-min)/step<=10000
    fun accepts(c:Double):Boolean {
        if(!valid() || !c.isFinite() || c !in min..max)return false
        val ticks=(c-min)/step
        return abs(ticks-round(ticks))<1e-6
    }
    fun levels():List<Double> = if(!valid())emptyList() else
        (0..floor((max-min)/step+1e-7).toInt()).map{round((min+it*step)*1e6)/1e6}
}

data class LightTone(val model:String="",val whites:IntRange?=null,
                     val rgb:Int?=null,val kelvin:Int?=null,
                     val scenes:Set<String> = emptySet(),val scene:String?=null,val hsvLevel:Int?=null) {
    val colored get()=model=="rgb" || model=="hsv"
}

fun hexColor(rgb:Int)=String.format(Locale.ROOT,"#%06X",rgb and 0xffffff)
fun parseHex(value:String)=value.trim().removePrefix("#").takeIf{it.matches(Regex("[a-fA-F0-9]{6}"))}?.toInt(16)
val swatches=listOf(0xFF4135,0xFF8400,0xFFCB47,0xF9F4DE,0x8CE53B,0x12BF67,0x20DCBF,0x13CCFF,
    0x3287FD,0x3344F2,0x8636FF,0xD239E0,0xFF5595,0xFFB5AB,0xB1DEFF,0xFFFFFF)

fun rgbToHsv(rgb:Int):JsonObject {
    val r=(rgb shr 16 and 255)/255.0
    val g=(rgb shr 8 and 255)/255.0
    val b=(rgb and 255)/255.0
    val high=maxOf(r,g,b);val delta=high-minOf(r,g,b)
    val hue=when {
        delta==0.0->0.0
        high==r->(g-b)/delta
        high==g->(b-r)/delta+2
        else->(r-g)/delta+4
    }
    return JsonObject().apply{
        addProperty("h",((hue*60+360).roundToInt())%360)
        addProperty("s",if(high==0.0)0 else (delta/high*100).roundToInt())
        addProperty("v",(high*100).roundToInt())
    }
}
fun hsvToRgb(h:Double,s:Double,v:Double):Int? {
    if(h !in 0.0..360.0 || s !in 0.0..100.0 || v !in 0.0..100.0)return null
    val a=h%360/60.0;val c=s*v/10000;val x=c*(1-abs(a%2-1));val m=v/100-c
    val (r,g,b)=when(a.toInt()){
        0->Triple(c,x,.0);1->Triple(x,c,.0);2->Triple(.0,c,x)
        3->Triple(.0,x,c);4->Triple(x,.0,c);else->Triple(c,.0,x)
    }
    fun channel(q:Double)=((q+m)*255).roundToInt().coerceIn(0,255)
    return (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}
data class LevelChoice(val title:String,val unit:String,val steps:List<Double>,val initial:Double?,val live:Boolean=false){
    init { require(steps.isNotEmpty()) }
    val start get()=steps.indices.minByOrNull{abs(steps[it]-(initial?:steps[steps.size/2]))}?:0
    fun parse(raw:String):Double? {
        val n=raw.trim().replace(',','.').toDoubleOrNull()?:return null
        return steps.firstOrNull{abs(it-n)<1e-6}
    }
    val hint get()=decimal(steps.first())+"–"+decimal(steps.last())+" "+unit+
        if(steps.size>1)"  ·  шаг "+decimal(steps[1]-steps[0]) else ""
}
fun commonBrightness(lamps:List<Thing>):List<Double>{
    if(lamps.isEmpty() || lamps.any{it.dimmer==null})return emptyList()
    return (0..100).filter{n->lamps.all{it.dimmer!!.accepts(n)}}.map{it.toDouble()}
}
fun commonWhites(lamps:List<Thing>):IntRange?{
    if(lamps.isEmpty() || lamps.any{it.tone.whites==null})return null
    val lo=lamps.maxOf{it.tone.whites!!.first}
    val hi=lamps.minOf{it.tone.whites!!.last}
    return if(lo<=hi)lo..hi else null
}

// Exactly one desired change per lamp. The same colour can map to a different
// wire representation for every lamp in a chandelier.
data class Target(val on:Boolean?=null,val brightness:Int?=null,val rgb:Int?=null,
                  val kelvin:Int?=null,val heat:Double?=null,val scene:String?=null,
                  val preserveLevel:Boolean=false,val hsvLevel:Int?=null,val keepWarm:Boolean?=null) {
    // Keep 100 °C as the expected result, but start a normal boil with just
    // the power command. A numeric setpoint can select the keep-warm mode.
    val boil get()=heat==100.0
    private val powerCommand get()=if(boil)true else on
    fun checkFor(d:Thing,now:Long) {
        if(!d.fresh(now) || d.online!=true)throw Problem("Сначала обновите состояние")
        if(listOf(on,brightness,rgb,kelvin,heat,scene,keepWarm).count{it!=null}!=1)throw Problem("Некорректная команда")
        if(scene!=null && (d.kind!=Kind.LIGHT || !validSceneId(scene) || scene !in d.tone.scenes))
            throw Problem("Лампа не поддерживает этот режим света")
        if(on!=null && (!d.canPower || d.power==null || d.kind !in listOf(Kind.LIGHT,Kind.SOCKET,Kind.KETTLE)))
            throw Problem("Переключение недоступно")
        if(brightness!=null && (d.kind!=Kind.LIGHT || d.dimmer?.accepts(brightness)!=true))
            throw Problem("Яркость вне диапазона")
        if(rgb!=null && (d.kind!=Kind.LIGHT || !d.tone.colored || rgb !in 0..0xffffff))
            throw Problem("Цвет не поддерживается")
        if(hsvLevel!=null && (rgb==null || d.tone.model!="hsv" || preserveLevel || hsvLevel !in 1..100))
            throw Problem("Некорректная яркость HSV")
        if(kelvin!=null && (d.kind!=Kind.LIGHT || d.tone.whites?.contains(kelvin)!=true))
            throw Problem("Температура света вне диапазона")
        if(heat!=null && (d.kind!=Kind.KETTLE || d.heat?.accepts(heat)!=true || !d.canPower || d.power==null))
            throw Problem("Нагрев до этой температуры недоступен")
        if(keepWarm!=null && (d.kind!=Kind.KETTLE || !d.canKeepWarm))
            throw Problem("Чайник не передал функцию удержания температуры")
        if(d.kind==Kind.KETTLE && (heat!=null || on==true || keepWarm==true) && d.heatBlocked)
            throw Problem("Проверьте уровень воды и блокировку чайника")
        if(boil && d.power==true)throw Problem("Для кипячения сначала выключите нагрев")
    }
    fun type(d:Thing)=when{
        keepWarm!=null->"devices.capabilities.toggle"
        powerCommand!=null->"devices.capabilities.on_off"
        rgb!=null || kelvin!=null || scene!=null || brightness!=null && d.dimmer?.hsv!=null->"devices.capabilities.color_setting"
        else->"devices.capabilities.range"
    }
    fun instance(d:Thing)=when{
        keepWarm!=null->"keep_warm"
        powerCommand!=null->"on"
        scene!=null->"scene"
        brightness!=null && d.dimmer?.hsv!=null->"hsv"
        rgb!=null->d.tone.model
        kelvin!=null->"temperature_k"
        heat!=null->"temperature"
        else->"brightness"
    }
    fun action(d:Thing):JsonObject {
        val state=JsonObject().apply{
            addProperty("instance",instance(d))
            when {
                keepWarm!=null -> addProperty("value",keepWarm)
                powerCommand!=null -> addProperty("value",powerCommand)
                scene!=null -> addProperty("value",scene)
                kelvin!=null -> addProperty("value",kelvin)
                brightness!=null && d.dimmer?.hsv!=null -> {
                    val hsv=d.dimmer.hsv
                    add("value",JsonObject().apply{
                        addProperty("h",hsv.h);addProperty("s",hsv.s);addProperty("v",brightness)
                    })
                }
                rgb!=null && d.tone.model=="hsv" -> add("value",rgbToHsv(rgb).apply{
                    // A fixed shade must not raise an HSV lamp from its current level to 100%.
                    if(hsvLevel!=null)addProperty("v",hsvLevel)
                    else if(preserveLevel) (d.tone.hsvLevel?:d.dimmer?.level)?.takeIf{it in 0..100}?.let{addProperty("v",it)}
                })
                rgb!=null -> addProperty("value",rgb)
                else -> {
                    when {
                        heat==null -> addProperty("value",brightness)
                        heat==heat.toInt().toDouble() -> addProperty("value",heat.toInt())
                        else -> addProperty("value",heat)
                    }
                    addProperty("relative",false)
                }
            }
        }
        return JsonObject().apply{addProperty("type",this@Target.type(d));add("state",state)}
    }
    fun observed(d:Thing):Boolean= d.online==true && when{
        keepWarm!=null -> d.kind==Kind.KETTLE && d.canKeepWarm && d.keepWarm==keepWarm
        on!=null -> d.power==on
        scene!=null -> d.tone.scene==scene
        brightness!=null -> d.dimmer?.level==brightness
        kelvin!=null -> d.tone.kelvin==kelvin
        rgb!=null -> d.tone.rgb?.let{seen->
            val level=hsvLevel?:d.tone.hsvLevel?.takeIf{preserveLevel}
            val expected=if(d.tone.model=="hsv" && level!=null){
                val hsv=rgbToHsv(rgb)
                hsvToRgb(hsv.get("h").asDouble,hsv.get("s").asDouble,level.toDouble())?:rgb
            }else rgb
            listOf(0,8,16).all{shift->abs(((seen shr shift) and 255)-((expected shr shift) and 255))<=4}
        }==true
        heat!=null -> d.power==true && d.heat?.setting?.let{abs(it-heat)<1e-6}==true
        else -> false
    }
}
