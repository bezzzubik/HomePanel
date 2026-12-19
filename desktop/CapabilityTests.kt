package ru.homepanel.demo

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

// Test transport only. No account, external requests or device commands.
private class DeviceWire:Wire {
    var target=60.0
    var heating=false
    var warm:Boolean?=null
    var reportWarm=true
    var lowWater=false
    var returnTarget=true
    var blocked=false
    var haveProbe=true
    var ignoreSetting=false
    var autoStart=false
    var separateBoil=false
    var stopOnSet=false
    var failId=""
    var excludeId=""
    var allowRandom=true
    var hsvOnly=false
    val posts=mutableListOf<List<JsonObject>>()
    private fun kettle(id:String):String {
        val probe=if(haveProbe)"""{"type":"devices.properties.float","parameters":{"instance":"temperature","unit":"unit.temperature.celsius"},"state":{"instance":"temperature","value":33.7}}""" else ""
        val hold=warm?.let{
            val value=if(reportWarm)"""{"instance":"keep_warm","value":$it}""" else "null"
            """{"type":"devices.capabilities.toggle","parameters":{"instance":"keep_warm"},"state":$value},"""
        }.orEmpty()
        val low=if(lowWater)"""{"type":"devices.properties.event","state":{"instance":"water_level","value":"low"}},""" else ""
        val state=if(returnTarget)"""{"instance":"temperature","value":$target}""" else "null"
        return """{"status":"ok","id":"$id","state":"online","properties":[$low$probe],"capabilities":[$hold
            {"type":"devices.capabilities.on_off","state":{"instance":"on","value":$heating}},
            {"type":"devices.capabilities.toggle","state":{"instance":"controls_locked","value":$blocked}},
            {"type":"devices.capabilities.range","parameters":{"instance":"temperature","random_access":$allowRandom,
              "unit":"unit.temperature.celsius","range":{"min":40,"max":100,"precision":5}},"state":$state}]}"""
    }
    private fun lamp(id:String):String{
        val hsv=id.endsWith("2")
        val model=if(hsv)"hsv" else "rgb"
        val value=if(hsv)"""{"h":120,"s":100,"v":100}""" else "16711680"
        val min=if(hsv)3000 else 2700
        return """{"status":"ok","id":"$id","state":"online","capabilities":[
            {"type":"devices.capabilities.on_off","state":{"instance":"on","value":true}},
            {"type":"devices.capabilities.range","parameters":{"instance":"brightness","range":{"min":0,"max":100,"precision":5}},
             "state":{"instance":"brightness","value":75}},
            {"type":"devices.capabilities.color_setting","parameters":{"color_model":"$model","temperature_k":{"min":$min,"max":6500}},
             "state":{"instance":"$model","value":$value}}]}"""
    }
    override fun send(url:String,token:String?,body:String?):Response {
        check(url.startsWith("$API/") && token=="test")
        val name=url.substringAfterLast('/')
        if(body==null)return Response(200,if(name=="test-pot")kettle(name) else if(hsvOnly)
            lamp(name).replace("devices.capabilities.range","devices.capabilities.other") else lamp(name))
        check(url=="$API/devices/actions")
        val asks=JsonParser.parseString(body).asJsonObject.getAsJsonArray("devices").map{it.asJsonObject}
        posts.add(asks)
        val results=JsonArray()
        for(row in asks.reversed()){
            val id=row.get("id").asString
            if(id==excludeId)continue
            val action=row.getAsJsonArray("actions").single().asJsonObject
            val type=action.get("type").asString
            val state=action.getAsJsonObject("state")
            val instance=state.get("instance").asString
            val status=if(id==failId)"ERROR" else "DONE"
            if(status=="DONE" && id=="test-pot"){
                if(instance=="temperature" && !ignoreSetting){
                    target=state.get("value").asDouble
                    // This provider treats numeric 100 as a 40 °C warm setting.
                    if(separateBoil && target==100.0){target=40.0;heating=true}
                    if(autoStart)heating=true
                    if(stopOnSet)heating=false
                }
                if(instance=="keep_warm")warm=state.get("value").asBoolean
                if(instance=="on"){
                    heating=state.get("value").asBoolean
                    if(separateBoil && heating)target=100.0
                }
            }
            results.add(JsonParser.parseString("""{"id":"$id","capabilities":[{"type":"$type",
                "state":{"instance":"$instance","action_result":{"status":"$status"}}}]}"""))
        }
        return Response(200,"""{"status":"ok","devices":$results}""")
    }
    fun states()=posts.flatMap{batch->batch.map{it.getAsJsonArray("actions").single().asJsonObject.getAsJsonObject("state")}}
}
private fun v2Bytes(p:Plan):ByteArray {
    // v2 has neither a group count nor group records.
    check(p.groups.isEmpty())
    val v3=Storage.encode(p)
    val raw=v3.copyOfRange(0,v3.size-12)
    raw[3]=2
    val stream=ByteArrayOutputStream()
    DataOutputStream(stream).use{it.write(raw);it.writeLong(CRC32().apply{update(raw)}.value)}
    return stream.toByteArray()
}

fun capabilityTests(verify:(String,Boolean)->Unit){
    val house=practiceHouse(System.currentTimeMillis())
    val transport=DeviceWire()
    val api=Yandex(transport)
    val write=Session("test",true,0)
    val read=Session("test",false,0)
    val bases=house.devices.take(5)
    val lights=bases.map{api.detail(write,it)}
    val a=lights[0];val b=lights[1]
    verify("parse RGB and HSV",a.tone.rgb==0xff0000 && b.tone.rgb==0x00ff00)
    verify("white intersection",commonWhites(lights)==3000..6500)
    verify("brightness common steps",commonBrightness(lights).size==21 && commonBrightness(lights)[1]==5.0)
    verify("missing group capability",commonWhites(listOf(a,b.copy(tone=LightTone())))==null &&
        commonBrightness(listOf(a,b.copy(dimmer=null))).isEmpty())
    verify("colour input",parseHex("#ff02C4")==0xff02c4 && parseHex("DD")==null && hexColor(45)=="#00002D")
    fun rejected(t:Target)=runCatching{api.lights(write,lights,t)}.isFailure
    verify("reject unsupported colour",rejected(Target(rgb=16777216)) && rejected(Target(kelvin=2900)))
    verify("reject conflicting controls",rejected(Target(on=true,rgb=4)))
    verify("reject partially supported brightness",rejected(Target(brightness=78)))
    verify("group view only",runCatching{api.lights(read,lights,Target(on=false))}.isFailure)
    verify("reject duplicate and foreign group",runCatching{api.lights(write,listOf(a,a),Target(on=true))}.isFailure &&
        runCatching{api.lights(write,listOf(a,b.copy(home="other")),Target(on=true))}.isFailure)
    verify("no invalid writes",transport.posts.isEmpty())
    transport.hsvOnly=true
    val fallback=api.detail(write,b)
    verify("HSV lamp supports brightness without range",fallback.dimmer?.level==100)
    api.command(write,fallback,Target(brightness=35))
    val hsvV=transport.states().single().getAsJsonObject("value")
    verify("HSV brightness preserves tone",hsvV.get("h").asInt==120 && hsvV.get("s").asInt==100 && hsvV.get("v").asInt==35)
    transport.hsvOnly=false;transport.posts.clear()
    val ok=api.lights(write,lights,Target(rgb=0x0000ff))
    verify("five in one request",ok.size==5 && transport.posts.single().size==5)
    val state=transport.states()
    verify("mixed per-lamp wire model",state[0].get("instance").asString=="rgb" && state[0].get("value").asInt==255 &&
        state[1].get("instance").asString=="hsv" && state[1].getAsJsonObject("value").get("h").asInt==240)
    transport.posts.clear()
    api.command(write,a,Target(kelvin=4500))
    val white=transport.states().single()
    verify("white light request",white.get("instance").asString=="temperature_k" && white.get("value").asInt==4500 && !white.has("relative"))
    transport.failId=b.id;transport.excludeId=lights[3].id
    val partial=api.lights(write,lights,Target(brightness=20))
    verify("failed and missing lamp are not counted",partial==setOf(a.id,lights[2].id,lights[4].id))
    transport.failId="";transport.excludeId="";transport.posts.clear()
    val pot=house.devices.first{it.kind==Kind.KETTLE}
    fun get()=api.detail(write,pot)
    val first=get()
    verify("measured vs configured water temperature",first.summary=="33,7 °C" && first.heat?.setting==60.0 && first.data.any{it.name=="Задано"})
    transport.haveProbe=false
    verify("never present target as measured",!get().summary.contains("60"))
    transport.haveProbe=true;transport.allowRandom=false
    verify("relative-only range not selectable",get().heat==null)
    transport.allowRandom=true
    val range=WaterHeat(40.0,98.5,.5,80.0)
    verify("precision for fractional heating",range.accepts(76.5) && !range.accepts(76.4) &&
        LevelChoice("Нагрев","°C",range.levels(),null).parse("76,5")==76.5)
    fun refuse(c:Double)=runCatching{api.command(write,first,Target(heat=c))}.isFailure
    verify("heating min max step guarded",refuse(35.0) && refuse(100.5) && refuse(74.0) && refuse(Double.NaN))
    verify("heat read-only",runCatching{api.command(read,first,Target(heat=80.0))}.isFailure)
    transport.blocked=true
    verify("kettle locked on preflight",refuse(80.0) && transport.posts.isEmpty())
    transport.blocked=false;transport.failId=pot.id
    verify("failed target never powers on",refuse(80.0) && transport.posts.size==1 && !transport.heating)
    transport.failId="";transport.posts.clear();transport.ignoreSetting=true
    verify("mismatched target prevents power",refuse(80.0) && transport.posts.size==1 && !transport.heating)
    transport.ignoreSetting=false;transport.returnTarget=false;transport.posts.clear()
    verify("missing confirmation never boils",refuse(80.0) && transport.posts.size==1 && !transport.heating)
    transport.returnTarget=true;transport.posts.clear()
    api.command(write,get(),Target(heat=90.0))
    verify("range confirmed before on",transport.states().map{it.get("instance").asString}==listOf("temperature","on") &&
        transport.target==90.0 && transport.heating)
    transport.heating=false;transport.autoStart=true;transport.posts.clear()
    api.command(write,get(),Target(heat=75.0))
    verify("auto start no duplicate on",transport.heating && transport.posts.size==1)
    transport.heating=false;transport.autoStart=false;transport.posts.clear()
    transport.target=40.0;transport.ignoreSetting=true
    verify("40 returned for 95 never triggers any start",refuse(95.0) && !transport.heating &&
        transport.states().single().get("value").asInt==95)
    transport.ignoreSetting=false;transport.posts.clear()
    api.command(write,get(),Target(heat=95.0))
    val hottest=transport.states().first()
    verify("absolute 95 C reaches kettle before power",hottest.get("value").toString()=="95" &&
        !hottest.get("relative").asBoolean && transport.target==95.0 && transport.heating)
    transport.posts.clear()
    transport.stopOnSet=true
    verify("external stop during a temperature edit never restarts heat",refuse(80.0) && !transport.heating &&
        transport.states().single().get("instance").asString=="temperature")
    transport.stopOnSet=false;transport.posts.clear()
    transport.target=40.0;transport.separateBoil=true
    val boil=Target(heat=100.0)
    val idle=get()
    verify("boil requires write access",runCatching{api.command(read,idle,boil)}.isFailure && transport.posts.isEmpty())
    transport.blocked=true
    verify("boil preflight rejects a lock",refuse(100.0) && transport.posts.isEmpty())
    transport.blocked=false;transport.allowRandom=false
    verify("boil preflight rejects lost range",refuse(100.0) && transport.posts.isEmpty())
    transport.allowRandom=true
    verify("background cancellation prevents boiling",runCatching{api.command(write,idle,boil){false}}.isFailure &&
        transport.posts.isEmpty())
    transport.heating=true
    verify("boil rejected if kettle started after selection",refuse(100.0) && transport.posts.isEmpty())
    transport.heating=false;transport.failId=pot.id
    verify("rejected boil has no retry or numeric fallback",refuse(100.0) && transport.posts.size==1 &&
        transport.states().single().get("instance").asString=="on" && !transport.heating)
    transport.failId="";transport.posts.clear()
    api.command(write,idle,boil)
    val start=transport.states().single()
    val action=transport.posts.single().single().getAsJsonArray("actions").single().asJsonObject
    verify("100 C sends only the same action as the power button",action==Target(on=true).action(idle) &&
        start.get("instance").asString=="on" && start.get("value").asBoolean && !start.has("relative"))
    verify("boil from 40 C reaches 100 C on separate-mode kettle",transport.heating && transport.target==100.0 && boil.observed(get()))
    transport.posts.clear()
    verify("100 during heating never cycles power",refuse(100.0) && transport.posts.isEmpty())
    val pendingHeat=DeviceUpdates{0L}
    pendingHeat.expect(listOf(first),Target(heat=100.0))
    val hot=get()
    pendingHeat.observe(hot.copy(heat=hot.heat?.copy(setting=40.0)))
    verify("wrong heat target stays visible",pendingHeat.heatWarning(hot.id)=="Задано 40 °C вместо 100 °C")
    pendingHeat.observe(hot)
    verify("heat warning clears on actual confirmation",pendingHeat.heatWarning(hot.id)==null &&
        pendingHeat.state(hot.id)==ChangeState.READY)
    val hold=Target(keepWarm=true)
    val stopHold=Target(keepWarm=false)
    fun noHold(item:Thing,goal:Target=hold)=runCatching{api.command(write,item,goal)}.isFailure
    verify("no hold fallback on unsupported devices",!first.canKeepWarm && first.warmChoices.isEmpty() &&
        noHold(first) && noHold(a) && transport.posts.isEmpty())
    transport.heating=false;transport.target=80.0;transport.warm=false
    val offered=get()
    verify("kettle native keep_warm toggle parsed",offered.keepWarm==false && offered.warmChoices==listOf(true))
    verify("hold rejects read-only, stale, offline and mixed targets",runCatching{api.command(read,offered,hold)}.isFailure &&
        noHold(offered.copy(readAt=0)) && noHold(offered.copy(online=false)) &&
        noHold(offered,Target(heat=80.0,keepWarm=true)) && noHold(offered,Target(on=true,keepWarm=true)))
    transport.blocked=true
    verify("lock on preflight prevents hold",noHold(offered))
    transport.blocked=false;transport.lowWater=true
    verify("low water on preflight prevents hold",noHold(offered))
    transport.lowWater=false;transport.warm=null
    verify("lost capability prevents hold",noHold(offered))
    transport.warm=false
    verify("cancelled hold performs no writes",runCatching{api.command(write,offered,hold){false}}.isFailure && transport.posts.isEmpty())
    transport.failId=pot.id
    verify("hold refusal never falls back to power",noHold(offered) && transport.posts.size==1 && !transport.heating)
    transport.failId="";transport.posts.clear()
    api.command(write,offered,hold)
    val toggle=transport.posts.single().single().getAsJsonArray("actions").single().asJsonObject
    val set=transport.states().single()
    verify("only native boolean toggle sent",toggle.get("type").asString=="devices.capabilities.toggle" &&
        set.get("instance").asString=="keep_warm" && set.get("value").asJsonPrimitive.isBoolean &&
        set.get("value").asBoolean && !set.has("relative") && !transport.heating && transport.target==80.0)
    val pendingWarm=DeviceUpdates{0L}
    pendingWarm.expect(listOf(offered),hold);pendingWarm.observe(offered)
    transport.reportWarm=false
    val unknown=get()
    pendingWarm.observe(unknown)
    verify("absent toggle state is never confirmation",unknown.canKeepWarm && unknown.keepWarm==null &&
        unknown.warmChoices==listOf(true,false) && pendingWarm.state(pot.id)==ChangeState.WAITING)
    transport.reportWarm=true
    pendingWarm.observe(get())
    verify("keep warm confirmed by fresh state",pendingWarm.state(pot.id)==ChangeState.READY && hold.observed(get()))
    api.command(write,offered,hold)
    verify("already holding requires no repeat",transport.posts.size==1)
    transport.blocked=true
    api.command(write,get(),stopHold)
    verify("stop hold remains possible when locked",stopHold.observed(get()) && transport.posts.size==2 &&
        !transport.states().last().get("value").asBoolean && !transport.heating)
    val raw=Plan().link(house.devices)
    val grouped=raw.grouped(null,"Плафон",lights.map{it.id})!!
    verify("v2 migration",Storage.decode(v2Bytes(raw))==raw)
    verify("group persistence",Storage.decode(Storage.encode(grouped))==grouped)
    verify("one icon for 5",grouped.rows.size==raw.devices.size-4)
    verify("reject single, duplicate group",raw.grouped(null,"bad",listOf(a.id))==null &&
        grouped.grouped(null,"other",listOf(a.id,b.id))==null)
    val again=grouped.link(house.devices.reversed().map{it.copy(name="Новая "+it.name)})
    verify("group survives rename & reorder",again.groups==grouped.groups)
    val reduced=again.link(house.devices.filter{it.id!=a.id})
    verify("lost first lamp reassigns anchor",reduced.valid() && reduced.groups.single().ids.size==4)
    val single=reduced.link(house.devices.filter{it.kind!=Kind.LIGHT || it.id==b.id})
    verify("last lamp stands alone",single.valid() && single.groups.isEmpty() && single.devices.any{it.key==b.id})
    verify("disband restores positions",grouped.ungroup(grouped.groups.first())==raw)
}
