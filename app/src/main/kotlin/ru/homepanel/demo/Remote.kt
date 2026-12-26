package ru.homepanel.demo

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.net.URLEncoder

private const val BUTTON="devices.capabilities.custom.button"
private const val TOGGLE="devices.capabilities.toggle"
private const val MODE="devices.capabilities.mode"
private const val SERVER_ACTION="devices.capabilities.quasar.server_action"
private const val QUASAR="devices.capabilities.quasar"

// A remote press has no persistent target to poll. In particular, resending
// a missing acknowledgement can flip a power toggle or advance two channels.
data class RemoteKey(val label:String,val type:String,val instance:String,val value:JsonPrimitive,
                     val relative:Boolean=false,val confirm:Boolean=false){
    fun action()=JsonObject().apply{
        addProperty("type",type)
        add("state",JsonObject().apply{
            addProperty("instance",instance)
            add("value",value)
            if(relative)addProperty("relative",true)
        })
    }
}

private fun checkPhrase(text:String){
    if(text.isBlank() || text.length>250 || text!=text.trim() ||
        text.any{it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'})
        throw Problem("Введите от 1 до 250 символов без переносов строк")
}

// Draft only. No account data or device ID is shared with the external app.
fun stationDraftUri(text:String):String{
    checkPhrase(text)
    return "tg://resolve?domain=alice_speaker_bot&text="+URLEncoder.encode(text,"UTF-8").replace("+","%20")
}

enum class StationAction(val title:String,val type:String,val instance:String){
    COMMAND("Команда Алисе",SERVER_ACTION,"text_action"),
    SPEAK("Прочитать вслух",QUASAR,"tts");

    fun action(text:String):JsonObject{
        checkPhrase(text)
        return JsonObject().apply{
            addProperty("type",type)
            add("state",JsonObject().apply{
                addProperty("instance",instance)
                if(this@StationAction==SPEAK)add("value",JsonObject().apply{addProperty("text",text)})
                else addProperty("value",text)
            })
        }
    }
}

data class Remote(val keys:List<RemoteKey> = emptyList(),val speech:Set<StationAction> = emptySet())
internal fun String.stationType()=this=="devices.types.smart_speaker" || startsWith("devices.types.smart_speaker.")
internal fun String.remoteType()=this=="devices.types.media_device" || startsWith("devices.types.media_device.") ||
    this=="devices.types.remote" || startsWith("devices.types.remote.") || this=="devices.types.smart_remote" ||
    this=="devices.types.thermostat.ac"
val Thing.isStation get()=type.stationType()
val Thing.hasRemote get()=kind==Kind.REMOTE || isStation || remote.keys.isNotEmpty()

internal fun remoteCapabilities(deviceType:String,caps:List<JsonObject>):Remote {
    val speaker=deviceType.stationType()
    val media=speaker || deviceType.remoteType()
    if(!media && caps.none{it.str("type")==BUTTON})return Remote()
    val keys=mutableListOf<RemoteKey>()
    val speech=mutableSetOf<StationAction>()
    for(cap in caps){
        val type=cap.str("type")
        val params=cap.obj("parameters")
        val state=cap.obj("state")
        val instances=listOfNotNull(params?.str("instance"),state?.str("instance"),cap.str("instance"))
            .filter{it.isNotBlank()}.distinct()
        if(instances.size>1)continue
        val instance=instances.singleOrNull()?:if(type==POWER)"on" else continue
        if(instance.clean()!=instance)continue
        if(speaker)StationAction.entries.firstOrNull{it.type==type && it.instance==instance}?.let{speech+=it}
        if(type==BUTTON){
            val name=cap.str("name").clean().ifBlank{params?.str("name")?.clean().orEmpty()}
                .ifBlank{params?.str("button_name")?.clean().orEmpty()}
            keys+=RemoteKey(name.ifBlank{"Кнопка $instance"},type,instance,JsonPrimitive(true),confirm=true)
            continue
        }
        if(!media)continue
        fun flag(name:String,value:Boolean,confirm:Boolean=false){
            keys+=RemoteKey(name,type,instance,JsonPrimitive(value),confirm=confirm)
        }
        when(type){
            POWER->if(instance=="on" && !speaker){
                if(cap.str("retrievable")=="false" && params?.str("split")!="true")
                    flag("Питание",true,true)
                else {
                    flag("Включить",true,true)
                    flag("Выключить",false,true)
                }
            }
            RANGE->{
                val label=when(instance){
                    "volume"->"Громкость"
                    "channel"->"Канал"
                    "temperature"->if(deviceType=="devices.types.thermostat.ac")"Температура" else continue
                    else->continue
                }
                val step=params?.obj("range")?.num("precision")?:1.0
                if(step<=0 || step>10 || instance=="channel" && step!=1.0)continue
                for(direction in listOf(-1,1)){
                    val change=step*direction
                    val value=if(change%1==0.0)JsonPrimitive(change.toInt()) else JsonPrimitive(change)
                    keys+=RemoteKey(label+if(direction<0)" −" else " +",type,instance,value,relative=true)
                }
            }
            TOGGLE->when(instance){
                "mute"->{flag("Без звука",true);flag("Вернуть звук",false)}
                "pause"->{flag("Пауза",true);flag("Продолжить",false)}
            }
            MODE->if(instance=="input_source"){
                for(mode in params?.items("modes").orEmpty()){
                    val source=mode.str("value")
                    if(source.matches(Regex("[a-zA-Z0-9_-]{1,32}")))
                        keys+=RemoteKey("Вход "+source.uppercase(),type,instance,JsonPrimitive(source))
                }
            }
        }
    }
    val unique=keys.distinctBy{Triple(it.type,it.instance,it.value)}.take(128)
    val repeated=unique.groupingBy{it.label}.eachCount()
    return Remote(unique.mapIndexed{i,key->
        if(repeated[key.label]==1)key else key.copy(label=(i+1).toString()+" · "+key.label)
    },speech)
}

data class YandexScenario(val id:String,val name:String,val home:String="")

internal fun scenarios(raw:JsonObject):List<YandexScenario>{
    val entries=raw.items("scenarios")
    val grouped=entries.groupBy{it.str("id")}
    return grouped.mapNotNull{(id,matches)->
        val entry=matches.singleOrNull()?:return@mapNotNull null
        val name=entry.str("name").clean()
        val active=entry.get("is_active")
        if(!validScenarioId(id) || name.isEmpty() || entry.get("name")?.asJsonPrimitive?.isString!=true ||
            active?.isJsonPrimitive!=true || !active.asJsonPrimitive.isBoolean || !active.asBoolean)null
        else YandexScenario(id,name,entry.str("household_id"))
    }
}
internal fun validScenarioId(value:String)=value.matches(Regex("[A-Za-z0-9_-]{1,256}"))
