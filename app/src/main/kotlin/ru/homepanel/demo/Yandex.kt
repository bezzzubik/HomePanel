package ru.homepanel.demo

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonArray
import java.net.URI
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import kotlin.math.*

const val API="https://api.iot.yandex.net/v1.0"
const val AUTH="https://oauth.yandex.ru"
internal const val POWER="devices.capabilities.on_off"
internal const val RANGE="devices.capabilities.range"

fun b64url(bytes:ByteArray):String {
    val alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    var bits=0;var buffer=0
    return buildString {
        for(byte in bytes){
            buffer=(buffer shl 8) or (byte.toInt() and 255);bits+=8
            while(bits>=6){bits-=6;append(alphabet[(buffer ushr bits) and 63])}
        }
        if(bits>0)append(alphabet[(buffer shl (6-bits)) and 63])
    }
}
fun digest(text:String)=b64url(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))
private fun encode(s:String)=URLEncoder.encode(s,"UTF-8")
// Treat the authorization code as an opaque, case-sensitive value. Encode it just
// once when building the form. In particular, a literal '+' is not a space.
fun confirmationCode(raw:String):String {
    val value=raw.trim()
    if(value.isBlank() || value.any{it.isWhitespace() || it.isISOControl()})
        throw Problem("Вставьте код Яндекса целиком, без пробелов")
    if(value.startsWith("http://",true) || value.startsWith("https://",true) ||
        value.startsWith("access_token=") || value.startsWith("#access_token="))
        throw Problem("Нужен код из браузера. Для OAuth-токена есть отдельный вход.")
    return value
}
private fun form(vararg fields:Pair<String,String>)=fields.joinToString("&"){encode(it.first)+"="+encode(it.second)}
class Login(val client:String,val control:Boolean,
            private val verifier:String=b64url(ByteArray(48).apply{SecureRandom().nextBytes(this)})) {
    val scope=if(control)"iot:view iot:control" else "iot:view"
    val url get()=AUTH+"/authorize?"+form("response_type" to "code","client_id" to client,
        "redirect_uri" to "$AUTH/verification_code","scope" to scope,"force_confirm" to "yes",
        "code_challenge" to digest(verifier),"code_challenge_method" to "S256")
    fun exchange(code:String)=form("grant_type" to "authorization_code","client_id" to client,
        "code" to code,"code_verifier" to verifier)
}
class Session(val token:String,val write:Boolean,val expires:Long) {
    fun expired(now:Long)=expires!=0L && now>=expires
}
class Problem(val reason:String,val status:Int=0):Exception(reason)
class Response(val code:Int,val body:String,val retryAfter:String?=null)
fun interface Wire {
    fun send(url:String,token:String?,body:String?):Response
}

object Tls:Wire {
    override fun send(url:String,token:String?,body:String?):Response {
        require((url.startsWith("$API/") && !token.isNullOrEmpty()) || (url=="$AUTH/token" && token==null))
        val conn=URI(url).toURL().openConnection() as HttpsURLConnection
        try{
            conn.instanceFollowRedirects=false
            conn.connectTimeout=8500;conn.readTimeout=11000;conn.useCaches=false
            conn.setRequestProperty("Accept","application/json")
            if(token!=null)conn.setRequestProperty("Authorization","Bearer $token")
            if(body!=null){
                val bytes=body.toByteArray()
                conn.requestMethod="POST"
                conn.setRequestProperty("Content-Type",if(token==null)"application/x-www-form-urlencoded" else "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.doOutput=true;conn.outputStream.use{it.write(bytes)}
            }
            val code=conn.responseCode
            if(code in 300..399)throw Problem("Перенаправление отклонено",code)
            val source=if(code in 200..299)conn.inputStream else conn.errorStream
            val result=source?.bufferedReader(Charsets.UTF_8)?.use{r->
                val chunk=CharArray(8192);val buf=StringBuilder()
                while(true){
                    val n=r.read(chunk);if(n<0)break
                    if(buf.length+n>8_388_608)throw Problem("Слишком большой ответ Яндекса")
                    buf.append(chunk,0,n)
                }
                buf.toString()
            }?:""
            return Response(code,result,if(code==429)conn.getHeaderField("Retry-After") else null)
        }finally{conn.disconnect()}
    }
}
internal fun JsonObject.obj(key:String)=get(key)?.takeIf{it.isJsonObject}?.asJsonObject
internal fun JsonObject.items(key:String)=get(key)?.takeIf{it.isJsonArray}?.asJsonArray
    ?.mapNotNull{if(it.isJsonObject)it.asJsonObject else null}.orEmpty()
internal fun JsonObject.str(key:String)=get(key)?.takeIf{it.isJsonPrimitive}?.asString.orEmpty()
internal fun JsonObject.num(key:String)=str(key).toDoubleOrNull()?.takeIf{it.isFinite()}
internal fun String.clean()=replace(Regex("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]")," ").trim().take(96)
fun decimal(value:Double)=String.format(Locale.ROOT,"%.2f",value).trimEnd('0').trimEnd('.').replace('.',',')
fun whenText(ms:Long):String=SimpleDateFormat("dd.MM HH:mm:ss",Locale.ROOT).format(Date(ms))
data class Reading(val name:String,val value:String,val time:Long=0,val type:String="")
data class Hsv(val h:Int,val s:Int,val v:Int)
data class Dimmer(val low:Int,val high:Int,val step:Int,val level:Int?,val hsv:Hsv?=null) {
    fun accepts(i:Int)=i in low..high && (i-low)%step==0
}
data class Thing(val id:String,val name:String,val home:String,val room:String,val type:String,
                 val online:Boolean?,val power:Boolean?,val canPower:Boolean,val dimmer:Dimmer?,
                 val data:List<Reading>,val motion:Boolean?,val lastMotion:Long,val readAt:Long=0L,val error:String="",
                 val tone:LightTone=LightTone(),val heat:WaterHeat?=null,val heatBlocked:Boolean=false,
                 val canKeepWarm:Boolean=false,val keepWarm:Boolean?=null,val remote:Remote=Remote()) {
    val kind get()=when {
        isStation->Kind.STATION
        type.startsWith("devices.types.light")->Kind.LIGHT
        type.contains("kettle")->Kind.KETTLE
        remote.keys.isNotEmpty() || type.startsWith("devices.types.media_device") ||
            type=="devices.types.remote" || type.startsWith("devices.types.remote.") ||
            type=="devices.types.thermostat.ac"->Kind.REMOTE
        type.contains("socket") || type.contains("switch")->Kind.SOCKET
        type.contains("motion") || type.contains("presence") || motion!=null->Kind.MOTION
        type.contains("sensor") || data.any{it.type=="temperature"} ->Kind.SENSOR
        else ->Kind.OTHER
    }
    val warmChoices get()=if(kind!=Kind.KETTLE || !canKeepWarm)emptyList() else
        listOf(true,false).filter{it!=keepWarm && (!it || !heatBlocked)}
    val warmStatus get()=when{
        !canKeepWarm->"Удержание недоступно через Яндекс"
        keepWarm==null->"Удержание · нет данных"
        keepWarm->"Удержание включено"
        else->"Удержание выключено"
    }
    val summary get()=when{
        error.isNotEmpty()->"Нет данных"
        online==false->"Вне сети"
        motion==true->"Движение"
        motion==false->"Тихо"
        kind==Kind.KETTLE ->data.firstOrNull{it.type=="temperature"}?.value ?: if(power==true)"Нагрев" else "Нет °C"
        power==true ->dimmer?.level?.let{"$it %"}?:"Вкл."
        power==false ->"Выкл."
        data.isNotEmpty()->data.first().value
        online==true ->"В сети"
        else->"Неизвестно"
    }
    fun fresh(now:Long)=readAt>0L && now-readAt in 0..120000L && error.isEmpty()
}
data class Home(val id:String,val name:String,val devices:List<Thing>,val scenarios:List<YandexScenario> = emptyList())
private val titles=mapOf("temperature" to "Температура","humidity" to "Влажность","battery_level" to "Заряд",
    "illumination" to "Освещённость","brightness" to "Яркость","open" to "Открытие","water_leak" to "Протечка",
    "pressure" to "Давление","power" to "Мощность","voltage" to "Напряжение","amperage" to "Ток",
    "co2_level" to "Углекислый газ","motion" to "Движение","presence" to "Присутствие","on" to "Питание",
    "volume" to "Громкость","channel" to "Канал","mute" to "Без звука","pause" to "Пауза",
    "water_level" to "Уровень воды","tv_channel" to "Канал","work_speed" to "Скорость",
    "electricity_meter" to "Энергия","vibration" to "Вибрация","button" to "Кнопка","smoke" to "Дым")
private val units=mapOf("celsius" to "°C","fahrenheit" to "°F","percent" to "%","lux" to "лк",
    "volt" to "В","ampere" to "А","watt" to "Вт","ppm" to "ppm","mmhg" to "мм рт. ст.","kelvin" to "K",
    "kilowatt_hour" to "кВт·ч","pascal" to "Па")
private val events=mapOf("true" to "Вкл.","false" to "Выкл.","detected" to "Обнаружено",
    "not_detected" to "Не обнаружено","opened" to "Открыто","closed" to "Закрыто",
    "leak" to "Есть протечка","dry" to "Сухо","low" to "Низкий","normal" to "Норма",
    "high" to "Высокий","present" to "Есть","absent" to "Нет","pressed" to "Нажатие")
private fun parseThing(raw:JsonObject,base:Thing?,room:String,home:String,now:Long):Thing {
    val id=raw.str("id")
    if(id.isBlank() || id.length>256 || id=="." || id==".." || (base!=null && id!=base.id))throw Problem("Некорректный ID устройства")
    val kind=raw.str("type").ifBlank{base?.type.orEmpty()}
    var power:Boolean?=null;var canPower=false;var motion:Boolean?=null
    var last=base?.lastMotion?:0L
    var dim:Dimmer?=null
    var hsvState:Hsv?=null
    var tone=LightTone(); var heat:WaterHeat?=null;var blocked=false
    val values=mutableListOf<Reading>()
    val caps=raw.items("capabilities")
    val warm=if(kind.contains("kettle"))caps.singleOrNull{cap->
        val name=cap.obj("parameters")?.str("instance").orEmpty()
        val reported=cap.obj("state")?.str("instance").orEmpty()
        cap.str("type")=="devices.capabilities.toggle" &&
            name.ifBlank{reported}=="keep_warm" && reported.ifBlank{name}=="keep_warm"
    }else null
    val enabled=warm?.obj("state")?.get("value")?.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isBoolean}?.asBoolean
    for(item in raw.items("properties")+caps){
        val type=item.str("type")
        if(type.startsWith("devices.capabilities.quasar") || type=="devices.capabilities.custom.button")continue
        val params=item.obj("parameters")
        val state=item.obj("state")
        val instance=state?.str("instance")?.ifBlank{null} ?: params?.str("instance").orEmpty()
        if(instance=="keep_warm")continue // Shown separately from measured water and setpoint.
        if(type==POWER)canPower=true
        val time=((item.num("last_updated")?:state?.num("last_updated")?:0.0)*1000).toLong()
        val absolute=params?.str("random_access")!="false"
        if(type==RANGE && instance=="brightness" && kind.startsWith("devices.types.light") && absolute) {
            val r=params?.obj("range")
            val lo=(r?.num("min")?.toInt()?:1).coerceIn(0,100)
            val hi=(r?.num("max")?.toInt()?:100).coerceIn(lo,100)
            dim=Dimmer(lo,hi,(r?.num("precision")?.toInt()?:1).coerceIn(1,100),state?.num("value")?.toInt())
        }
        val unit=params?.str("unit")?.substringAfterLast('.').orEmpty()
        if(type==RANGE && absolute && instance=="temperature" && kind.contains("kettle") &&
            (unit.isEmpty() || unit=="celsius")){
            val range=params?.obj("range")
            val low=range?.num("min")?:base?.heat?.min
            val high=range?.num("max")?:base?.heat?.max
            if(low!=null && high!=null)heat=WaterHeat(low,high,range?.num("precision")?:base?.heat?.step?:1.0,
                state?.num("value")).takeIf{it.valid()}
        }
        if(type=="devices.capabilities.color_setting" && kind.startsWith("devices.types.light")){
            val model=params?.str("color_model")?.takeIf{it=="rgb" || it=="hsv"}
                ?:instance.takeIf{it=="rgb" || it=="hsv"}?:tone.model.ifBlank{if(params==null)base?.tone?.model.orEmpty() else ""}
            val white=params?.obj("temperature_k")
            val bounds=if(white!=null){
                val lo=white.num("min")?.toInt()?:2000
                val hi=white.num("max")?.toInt()?:9000
                if(lo in 1..20000 && hi in lo..20000)lo..hi else null
            }else tone.whites?:if(params==null)base?.tone?.whites else null
            val hsv=state?.obj("value")
            val color=when(instance){
                "hsv"->hsvToRgb(hsv?.num("h")?:-1.0,hsv?.num("s")?:-1.0,hsv?.num("v")?:-1.0)
                "rgb"->state?.num("value")?.toInt()?.takeIf{it in 0..0xffffff}
                else->null
            }
            val k=if(instance=="temperature_k")state?.num("value")?.toInt() else null
            if(instance=="hsv" && model=="hsv" && hsv!=null && color!=null)
                hsvState=Hsv(hsv.num("h")!!.toInt(),hsv.num("s")!!.toInt(),hsv.num("v")!!.toInt())
            // Scene membership is metadata, not permission inferred from a current value.
            val listed=params?.obj("color_scene")?.items("scenes").orEmpty().mapNotNull{entry->
                entry.get("id")?.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isString}
                    ?.asString?.takeIf(::validSceneId)
            }
            val scenes=tone.scenes+if(params==null)base?.tone?.scenes.orEmpty() else listed.toSet()
            val activeScene=if(instance=="scene")state?.get("value")
                ?.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isString}
                ?.asString?.takeIf(::validSceneId) else null
            tone=LightTone(model,bounds,color?:tone.rgb,k?:tone.kelvin,scenes,
                activeScene?:tone.scene,hsvState?.v)
            if(color!=null)values+=Reading("Цвет",hexColor(color),time,"color")
            if(k!=null)values+=Reading("Белый свет","$k К",time,instance)
            if(activeScene!=null)values+=Reading("Режим света",lightSceneName(activeScene),time,"scene")
            continue
        }
        val value=state?.get("value")?.takeUnless{it.isJsonNull}?:continue
        val literal=if(value.isJsonPrimitive)value.asString else value.toString()
        if(type==POWER && instance=="on") power=literal.toBooleanStrictOrNull()
        if(instance in listOf("motion","presence")){
            motion=when(literal){"detected","true","present"->true;"not_detected","false","absent"->false;else->null}
            if(motion==true && time>0)last=max(last,time)
        }
        if(instance=="controls_locked" && literal=="true" ||
            instance=="water_level" && (literal=="low" || literal=="empty" || literal.toDoubleOrNull()==0.0))blocked=true
        val suffix=units[unit]?:when(instance){"brightness","humidity"->"%";"temperature"->unit.ifBlank{"°C"};else->unit}
        val v=if(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) {
            decimal(value.asDouble)+(if(suffix.isBlank())"" else " $suffix")
        }else events[literal]?:literal.clean()
        val setPoint=instance=="temperature" && type==RANGE
        val label=when{
            setPoint->"Задано"
            instance=="temperature" && kind.contains("kettle")->"Вода сейчас"
            else->titles[instance]?:instance.ifBlank{type.substringAfterLast('.')}.clean()
        }
        values+=Reading(label,v,time,if(setPoint)"target_temperature" else instance)
    }
    // Some lamps expose brightness only as the V component of their HSV state.
    if(dim==null && tone.model=="hsv" && tone.kelvin==null)hsvState?.let{h->
        dim=Dimmer(1,100,1,h.v,h)
        values+=Reading("Яркость",h.v.toString()+" %",type="brightness")
    }
    val online=when(raw.str("state")){"online"->true;"offline"->false;else->null}
    return Thing(id,raw.str("name").clean().ifBlank{base?.name?:"Устройство"},home,room,kind,online,power,canPower,
        dim,values,motion,last,now,tone=tone,heat=heat,heatBlocked=blocked,
        canKeepWarm=warm!=null,keepWarm=enabled,remote=remoteCapabilities(kind,caps))
}

class Yandex(private val wire:Wire=Tls,private val clock:()->Long=System::currentTimeMillis) {
    fun measured(traffic:NetworkTraffic)=Yandex(Wire{url,token,body->
        if(token==null)wire.send(url,null,body)
        else traffic.measure(body!=null){wire.send(url,token,body)}
    },clock)
    private fun call(url:String,session:Session?,post:String?=null):JsonObject{
        if(session?.expired(clock())==true)throw Problem("Войдите в Яндекс заново",401)
        val res=wire.send(url,session?.token,post)
        val root=runCatching{JsonParser.parseString(res.body).asJsonObject}.getOrNull()
        if(res.code !in 200..299 || root==null || (session!=null && root.str("status")!="ok") || root.has("error")){
            val reason=when(res.code){
                401->"Войдите в Яндекс заново"
                403->"Проверьте права приложения"
                404->"Устройство недоступно"
                429->"Слишком много запросов. Опрос продолжится позже"
                in 500..599->"Сервис Яндекса недоступен"
                else->when(root?.str("error")){
                    "invalid_grant","bad_verification_code"->"Код неверный или устарел. Повторите вход"
                    "invalid_client"->"Проверьте Client ID"
                    "invalid_scope"->"Проверьте права в Яндекс OAuth"
                    else->"Не удалось получить ответ Яндекса"
                }
            }
            throw Problem(reason,res.code)
        }
        return root
    }
    fun exchange(login:Login,code:String):Session {
        val exact=confirmationCode(code)
        val root=call("$AUTH/token",null,login.exchange(exact))
        val token=root.str("access_token")
        val scopes=root.str("scope").ifBlank{login.scope}.split(" ")
        if(token.isBlank() || token.any{it.isWhitespace()} || "iot:view" !in scopes)throw Problem("Нет доступа к устройствам")
        val ttl=root.num("expires_in")?.toLong()
        return Session(token,login.control && "iot:control" in scopes,if(ttl==null)0L else clock()+ttl.coerceIn(0L,10_000_000_000L)*1000L)
    }
    fun homes(session:Session):List<Home>{
        val root=call("$API/user/info",session)
        if(root.get("devices")?.isJsonArray!=true)throw Problem("Яндекс не прислал список устройств")
        val names=root.items("households").associate{it.str("id") to it.str("name").clean()}.toMutableMap()
        val rooms=root.items("rooms").associateBy{it.str("id")}
        val items=root.items("devices").map { device ->
            val room=rooms[device.str("room")]
            val house=device.str("household_id").ifBlank{room?.str("household_id").orEmpty()}.ifBlank{names.keys.singleOrNull()?:"unassigned"}
            if(house !in names)names[house]="Без дома"
            parseThing(device,null,room?.str("name")?.clean().orEmpty(),house,0)
        }.distinctBy{it.id}
        if(names.isEmpty())names["unassigned"]="Мой дом"
        // The public API lists scenarios for the account. It normally omits
        // targets and household_id. Never guess a target from the scenario name.
        val actions=scenarios(root)
        return names.map{(id,title)->Home(id,title,items.filter{it.home==id},
            actions.filter{it.home.isEmpty() || it.home==id})}
    }
    fun detail(session:Session,device:Thing):Thing {
        val raw=call("$API/devices/"+encode(device.id).replace("+","%20"),session)
        return parseThing(raw,device,device.room,device.home,clock())
    }
    fun runScenario(session:Session,home:Home,scenario:YandexScenario){
        if(!session.write)throw Problem("Разрешён только просмотр")
        if(!validScenarioId(scenario.id) || scenario !in home.scenarios ||
            scenario.home.isNotEmpty() && scenario.home!=home.id)throw Problem("Обновите список сценариев")
        call("$API/scenarios/"+scenario.id+"/actions",session,"")
    }

    fun press(session:Session,d:Thing,key:RemoteKey){
        if(!d.hasRemote || key !in d.remote.keys)throw Problem("Эта кнопка недоступна")
        sendOne(session,d,key.action())
    }

    fun station(session:Session,d:Thing,action:StationAction,text:String){
        if(!d.isStation || action !in d.remote.speech)throw Problem("Яндекс не передал эту команду Станции")
        sendOne(session,d,action.action(text))
    }

    private fun sendOne(session:Session,d:Thing,action:JsonObject){
        if(!session.write)throw Problem("Разрешён только просмотр")
        if(!d.fresh(clock()) || d.online!=true)throw Problem("Проверьте доступность устройства")
        val device=JsonObject().apply{
            addProperty("id",d.id)
            add("actions",JsonArray().apply{add(action)})
        }
        val payload=JsonObject().apply{add("devices",JsonArray().apply{add(device)})}
        val result=call("$API/devices/actions",session,payload.toString())
        val reply=result.items("devices").singleOrNull{it.str("id")==d.id}
        val state=reply?.items("capabilities")?.singleOrNull{
            it.str("type")==action.str("type") && it.obj("state")?.str("instance")==action.obj("state")?.str("instance")
        }?.obj("state")
        if(state?.obj("action_result")?.str("status")!="DONE")throw Problem("Яндекс не подтвердил команду")
    }
    // Each lamp gets its own action result, even if the outer request succeeded.
    fun lights(session:Session,lamps:List<Thing>,target:Target):Set<String> {
        if(lamps.isEmpty() || lamps.any{it.kind!=Kind.LIGHT || it.home!=lamps[0].home} ||
            lamps.distinctBy{it.id}.size!=lamps.size)throw Problem("Проверьте состав группы")
        return post(session,lamps,target)
    }
    fun groupPower(session:Session,items:List<Thing>,target:Target):Set<String> {
        val on=target.on?:throw Problem("Нужна команда питания")
        if(items.isEmpty() || items.any{it.home!=items[0].home} || items.distinctBy{it.id}.size!=items.size ||
            !canGroupPower(items,on))throw Problem("Нельзя переключить всю группу")
        return post(session,items,target)
    }
    fun effect(session:Session,lamps:List<Thing>,frames:List<LightFrame>):Set<String>{
        if(lamps.size!=frames.size || lamps.isEmpty() || lamps.any{it.home!=lamps[0].home} ||
            lamps.distinctBy{it.id}.size!=lamps.size)throw Problem("Проверьте состав группы")
        return postActions(session,lamps,lamps.mapIndexed{i,d->frames[i].targets(d)})
    }
    private fun post(session:Session,items:List<Thing>,target:Target)=
        postActions(session,items,List(items.size){listOf(target)})

    private fun postActions(session:Session,items:List<Thing>,goals:List<List<Target>>):Set<String> {
        if(!session.write)throw Problem("Разрешён только просмотр")
        val devices=JsonArray()
        for((i,d) in items.withIndex()){
            val actions=JsonArray()
            for(goal in goals[i]){
                goal.checkFor(d,clock())
                actions.add(goal.action(d))
            }
            devices.add(JsonObject().apply{addProperty("id",d.id);add("actions",actions)})
        }
        val payload=JsonObject().apply{add("devices",devices)}
        val reply=call("$API/devices/actions",session,payload.toString())
        val responses=reply.items("devices").groupBy{it.str("id")}
        return items.filterIndexed{i,d->
            val replies=responses[d.id]?.singleOrNull()?.items("capabilities").orEmpty()
            goals[i].all{goal->
                replies.singleOrNull{
                    it.str("type")==goal.type(d) && it.obj("state")?.str("instance")==goal.instance(d)
                }?.obj("state")?.obj("action_result")?.str("status")=="DONE"
            }
        }.map{it.id}.toSet()
    }
    fun command(session:Session,d:Thing,target:Target,stillActive:()->Boolean={true}) {
        if(!session.write)throw Problem("Разрешён только просмотр")
        target.checkFor(d,clock())
        if(target.keepWarm!=null){
            // Only the native toggle. Never emulate holding by cycling power.
            val before=detail(session,d)
            target.checkFor(before,clock())
            if(!stillActive())throw Problem("Изменение удержания отменено")
            if(target.observed(before))return
            if(before.id !in post(session,listOf(before),target))
                throw Problem("Чайник не подтвердил изменение удержания")
        }else if(target.heat!=null){
            // A failed temperature command must never fall back to a normal boil.
            val before=detail(session,d)
            target.checkFor(before,clock())
            if(!stillActive())throw Problem("Нагрев отменён")
            if(before.id !in post(session,listOf(before),target))
                throw Problem(if(target.boil)"Чайник не подтвердил запуск кипячения"
                    else "Чайник не подтвердил установку температуры")
            // The common read-back checks both power and the actual setpoint.
            // Never send another command after a boil request.
            if(target.boil)return
            val checked=detail(session,before)
            val reported=checked.heat?.setting
            if(reported==null || abs(reported-target.heat)>=1e-6 || checked.online!=true){
                val actual=reported?.let{"Получено "+decimal(it)+" °C"}?:"Нет подтверждения"
                throw Problem(actual+" вместо "+decimal(target.heat)+" °C. Включение не отправлено")
            }
            if(checked.power==true)return
            if(before.power==true)throw Problem("Нагрев остановлен. Повторное включение отменено")
            target.checkFor(checked,clock())
            if(!stillActive())throw Problem("Включение отменено")
            if(checked.id !in post(session,listOf(checked),Target(on=true)))
                throw Problem("Температура задана, но включение не подтверждено")
        }else if(d.id !in post(session,listOf(d),target))throw Problem("Устройство не подтвердило команду")
    }
}
