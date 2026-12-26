package ru.homepanel.demo

import com.google.gson.JsonParser

const val PRACTICE_HOME="local:homepanel:lighting-demo"
fun lampCount(n:Int):String {
    val word=when{
        n%100 in 11..14->"ламп"
        n%10==1->"лампа"
        n%10 in 2..4->"лампы"
        else->"ламп"
    }
    return "$n $word"
}
fun practiceHouse(now:Long):Home {
    fun light(i:Int)=Thing("test-light-$i",if(i==0)"Свет на кухне" else "Лампа $i",PRACTICE_HOME,
        if(i==0)"Кухня" else "Спальня","devices.types.light",true,true,true,
        Dimmer(1,100,1,if(i==0)60 else 75),emptyList(),null,0,now,
        tone=LightTone(if(i%2==0)"rgb" else "hsv",2700..6500,if(i==0)0xFFB559 else null,if(i==0)null else 3400,
            scenes=linkedSetOf("reading","ocean","party")))
    val lamps=(1..5).map(::light)
    val pot=Thing("test-pot","Чайник",PRACTICE_HOME,"Кухня","devices.types.cooking.kettle",
        true,false,true,null,listOf(Reading("Вода сейчас","41,2 °C",now,"temperature")),null,0,now,
        heat=WaterHeat(40.0,100.0,5.0,80.0),canKeepWarm=true,keepWarm=false)
    val sensor=Thing("test-sensor","Климат",PRACTICE_HOME,"Спальня","devices.types.sensor",
        true,null,false,null,listOf(Reading("Температура","22,6 °C",now,"temperature")),null,0,now)
    val motion=Thing("test-motion","Движение",PRACTICE_HOME,"Коридор","devices.types.sensor.motion",
        true,null,false,null,listOf(Reading("Движение","Не обнаружено",now,"motion")),false,now-480000,now)
    fun practiceRemote(id:String,name:String,type:String,caps:String):Thing{
        val metadata=JsonParser.parseString(caps).asJsonArray.map{it.asJsonObject}
        return Thing(id,name,PRACTICE_HOME,"Студия",type,true,null,false,null,emptyList(),null,0,now,
            remote=remoteCapabilities(type,metadata))
    }
    val tv=practiceRemote("test-remote","Пульт ТВ","devices.types.media_device.tv","""[
        {"type":"devices.capabilities.on_off","retrievable":false},
        {"type":"devices.capabilities.custom.button","name":"Меню","instance":"1"},
        {"type":"devices.capabilities.range","parameters":{"instance":"volume","random_access":false}},
        {"type":"devices.capabilities.range","parameters":{"instance":"channel","random_access":false}},
        {"type":"devices.capabilities.toggle","parameters":{"instance":"mute"}},
        {"type":"devices.capabilities.toggle","parameters":{"instance":"pause"}}
    ]""")
    val speaker=practiceRemote("test-station","Станция","devices.types.smart_speaker","""[
        {"type":"devices.capabilities.range","parameters":{"instance":"volume"}},
        {"type":"devices.capabilities.toggle","parameters":{"instance":"pause"}},
        {"type":"devices.capabilities.quasar.server_action","parameters":{"instance":"text_action"}},
        {"type":"devices.capabilities.quasar","parameters":{"instance":"tts"}}
    ]""")
    val ir=practiceRemote("test-ir","Гирлянда · ИК","devices.types.other","""[
        {"type":"devices.capabilities.custom.button","name":"Питание","instance":"1","retrievable":false},
        {"type":"devices.capabilities.custom.button","name":"Сменить режим","instance":"2","retrievable":false}
    ]""")
    val devices=lamps+listOf(pot,light(0),sensor,motion,tv,speaker,ir)
    return Home(PRACTICE_HOME,"Тестовый дом",devices.map{simulate(it,null,now)},
        listOf(YandexScenario("demo-music","Праздничная музыка"),YandexScenario("demo-stop","Остановить музыку")))
}
fun simulate(d:Thing,target:Target?,now:Long):Thing {
    require(d.home==PRACTICE_HOME)
    val power=if(target?.heat!=null)true else target?.on?:d.power
    val dim=d.dimmer?.copy(level=target?.brightness?:d.dimmer.level)
    val heat=d.heat?.copy(setting=target?.heat?:d.heat.setting)
    val tone=when{
        target?.scene!=null->d.tone.copy(scene=target.scene,rgb=null,kelvin=null,hsvLevel=null)
        target?.rgb!=null->d.tone.copy(rgb=target.rgb,kelvin=null,scene=null,hsvLevel=null)
        target?.kelvin!=null->d.tone.copy(kelvin=target.kelvin,rgb=null,scene=null,hsvLevel=null)
        else->d.tone
    }
    val facts=d.data.filter{it.type in listOf("temperature","motion")}.toMutableList()
    if(power!=null)facts+=Reading("Питание",if(power)"Вкл." else "Выкл.",now,"on")
    dim?.level?.let{facts+=Reading("Яркость","$it %",now,"brightness")}
    heat?.setting?.let{facts+=Reading("Задано",decimal(it)+" °C",now,"target_temperature")}
    tone.rgb?.let{facts+=Reading("Цвет",hexColor(it),now,"color")}
    tone.kelvin?.let{facts+=Reading("Белый свет","$it К",now,"temperature_k")}
    tone.scene?.let{facts+=Reading("Режим света",lightSceneName(it),now,"scene")}
    return d.copy(power=power,heat=heat,keepWarm=target?.keepWarm?:d.keepWarm,tone=tone,dimmer=dim,data=facts,readAt=now)
}
