package ru.homepanel.demo

import com.google.gson.JsonParser
import java.io.*
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import javax.imageio.ImageIO

private val listJson="""{
 "status":"ok","households":[{"id":"flat","name":"Квартира"},{"id":"other","name":"Дача"}],
 "rooms":[{"id":"k","name":"Кухня","household_id":"flat"},{"id":"c","name":"Прихожая","household_id":"flat"},
          {"id":"b","name":"Спальня","household_id":"flat"}],
 "devices":[
  {"id":"lamp","name":"Свет","type":"devices.types.light","room":"k","household_id":"flat"},
  {"id":"boil","name":"Чайник","type":"devices.types.cooking.kettle","room":"k","household_id":"flat"},
  {"id":"motion","name":"Датчик движения","type":"devices.types.sensor.motion","room":"c","household_id":"flat"},
  {"id":"weather","name":"Климат","type":"devices.types.sensor","room":"b","household_id":"flat"},
  {"id":"socket","name":"Розетка","type":"devices.types.socket","room":"b","household_id":"flat"},
  {"id":"new","name":"Без комнаты","type":"devices.types.future","room":null,"household_id":"flat"},
  {"id":"garden","name":"Свет","type":"devices.types.light","household_id":"other"}]}"""
private val lamp="""{"status":"ok","id":"lamp","state":"online","capabilities":[
  {"type":"devices.capabilities.on_off","state":{"instance":"on","value":true},"last_updated":1800000000.125},
  {"type":"devices.capabilities.range","parameters":{"instance":"brightness","range":{"min":1,"max":100,"precision":1}},
   "state":{"instance":"brightness","value":70}}]}"""
private val kettle="""{"status":"ok","id":"boil","state":"online","capabilities":[
  {"type":"devices.capabilities.on_off","state":{"instance":"on","value":false}}],
  "properties":[{"type":"devices.properties.float","parameters":{"unit":"unit.temperature.celsius"},
       "state":{"instance":"temperature","value":63.4},"last_updated":1800000001}]}"""
private val motion="""{"status":"ok","id":"motion","state":"online","properties":[
   {"type":"devices.properties.event","state":{"instance":"motion","value":"detected"},"last_updated":1800000002.5}]}"""
private val climate="""{"status":"ok","id":"weather","state":"online","properties":[
   {"type":"devices.properties.float","state":{"instance":"temperature","value":22.6},"parameters":{"unit":"unit.temperature.celsius"}},
   {"type":"devices.properties.float","state":{"instance":"humidity","value":48},"parameters":{"unit":"unit.percent"}},
   {"type":"devices.properties.float","state":null}]}"""
private val done="""{"status":"ok","devices":[{"id":"lamp","capabilities":[{"type":"devices.capabilities.on_off",
"state":{"instance":"on","action_result":{"status":"DONE"}}}]}]}"""
private class Sim:Wire{
    var writes=0
    var lampReads=0
    var lastPayload=""
    var error=0
    var action=done
    var authBody=""
    var invalid=false
    override fun send(url:String,token:String?,body:String?):Response {
        if(error!=0)return Response(error,"{}")
        if(url=="$AUTH/token"){
            check(token==null && body!=null)
            authBody=body
            return Response(200,"""{"access_token":"sample","expires_in":86400,"scope":"iot:view iot:control"}""")
        }
        check(token=="sample")
        if(invalid)return Response(200,"not-json")
        val response=when(url){
            "$API/user/info"->listJson
            "$API/devices/lamp"->{lampReads++;lamp}
            "$API/devices/boil"->kettle
            "$API/devices/motion"->motion
            "$API/devices/weather"->climate
            "$API/devices/socket"->"""{"status":"ok","id":"socket","state":"offline"}"""
            "$API/devices/new"->"""{"status":"ok","id":"new","state":"online","capabilities":null}"""
            "$API/devices/actions"->{writes++;lastPayload=body!!;action}
            else->throw IllegalStateException("Unexpected URL")
        }
        return Response(200,response)
    }
}
class TestPlatform:Platform {
    val queue=LinkedBlockingQueue<()->Unit>()
    var choices=mutableListOf<Int>()
    var plan:Plan?=null
    val copies=mutableMapOf<String,ByteArray>()
    override fun readSnapshot(key:String)=copies[key]
    override fun writeSnapshot(key:String,bytes:ByteArray):Boolean {copies[key]=bytes;return true}
    var access:Session?=null
    var message=""
    var approve=true
    var confirmation=""
    var draft:String?=null
    override fun openStationDraft(text:String):Boolean{draft=text;return true}
    var options=emptyList<String>()
    var inputValue="Кабинет"
    override fun ui(task:()->Unit){queue.add(task)}
    override fun redraw(){}
    override fun client()="exampleapp"
    override fun rememberClient(value:String){}
    override fun open(url:String)=false
    var chosenLamps=listOf<String>()
    override fun pickLights(name:String,choices:List<LampOption>,done:(String,List<String>)->Unit){
        done(inputValue,choices.map{it.id}.filter{it in chosenLamps})
    }
    override fun code(url:String,receive:(String)->Unit){
        if(url.isEmpty())receive("sample") else {check("code_challenge=" in url);receive("09Ab-q_P+Z.7/=")}
    }
    override fun session()=access
    override fun persist(value:Session?){access=value}
    override fun readPlan(home:String)=plan
    override fun storePlan(home:String,plan:Plan){this.plan=plan}
    override fun lastHome()="flat"
    override fun selectHome(id:String){}
    override fun promptId(value:String,done:(String)->Unit){done(client())}
    override fun input(title:String,current:String,done:(String)->Unit){done(inputValue)}
    override fun confirm(message:String,ok:()->Unit){confirmation=message;if(approve)ok()}
    override fun notice(message:String){this.message=message}
    override fun menu(title:String,body:String,options:List<String>,done:(Int)->Unit) {
        message=body
        this.options=options
        if(choices.isNotEmpty())done(choices.removeAt(0))
    }
    fun waitFor(condition:()->Boolean) {
        val until=System.currentTimeMillis()+9000
        while(!condition() && System.currentTimeMillis()<until)queue.poll(350,TimeUnit.MILLISECONDS)?.invoke()
        check(condition()){"timeout $message"}
    }
}
private fun oldData(p:Plan):ByteArray {
    val bytes=ByteArrayOutputStream()
    DataOutputStream(bytes).use {o->
        o.writeInt(0x48504c01)
        p.axes.forEach{o.writeInt(it)};p.rooms.forEach{o.writeUTF(it)}
        p.doors.forEach{o.writeDouble(it.offset);o.writeInt(it.width);o.writeBoolean(it.visible)}
        o.writeInt(p.devices.size)
        p.devices.forEach{o.writeUTF(it.name);o.writeUTF(it.kind.name);o.writeInt(it.zone);o.writeDouble(it.u);o.writeDouble(it.v);o.writeBoolean(it.on);o.writeBoolean(it.online)}
        o.writeLong(CRC32().apply{update(bytes.toByteArray())}.value)
    }
    return bytes.toByteArray()
}

fun integrationTests(folder:File,verify:(String,Boolean)->Unit){
    val sim=Sim()
    val api=Yandex(sim)
    val login=Login("exampleapp",true,"dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
    verify("PKCE RFC 7636 vector",login.url.contains("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM") && "code_verifier" !in login.url)
    verify("scope default", "control" !in Login("exampleapp",false).url)
    val write=api.exchange(login,"1234567")
    val read=api.exchange(Login("exampleapp",false),"7654321")
    verify("token exchange without client secret", "code_verifier=" in sim.authBody && "secret" !in sim.authBody && !read.write && write.write)
    verify("empty code refused",runCatching{api.exchange(login,"   ")}.isFailure)
    verify("internal whitespace refused",runCatching{api.exchange(login,"A B")}.isFailure)
    api.exchange(login," 09Ab-q_P+Z.7/= ")
    verify("opaque code URL encoded once","code=09Ab-q_P%2BZ.7%2F%3D&" in sim.authBody)
    api.exchange(login,"0a".repeat(1024))
    verify("code is not truncated",("0a".repeat(1024)) in sim.authBody)
    val homes=api.homes(read)
    val list=homes.first().devices
    verify("household separation",list.size==6 && homes[1].devices.single().id=="garden")
    verify("room id join",list[0].room=="Кухня" && list.last().room=="")
    val items=list.map{api.detail(write,it)}
    val light=items[0]
    verify("power and brightness",light.power==true && light.dimmer?.level==70)
    verify("temperature",items[1].summary=="63,4 °C")
    verify("motion timestamp",items[2].lastMotion==1800000002500 && items[2].motion==true)
    verify("humidity and null field",items[3].data.size==2 && items[3].data.last().value=="48 %")
    verify("offline separate from unknown",items[4].online==false && list[4].online==null && items[5].power==null)
    fun refuse(s:Session,d:Thing,t:Target)=runCatching{api.command(s,d,t)}.isFailure
    verify("read only blocked",refuse(read,light,Target(false)))
    verify("offline blocked",refuse(write,light.copy(online=false),Target(false)))
    verify("stale reading blocked",refuse(write,light.copy(readAt=1),Target(false)))
    verify("unsupported sensor blocked",refuse(write,items[2],Target(true)))
    verify("brightness outside range blocked",refuse(write,light,Target(brightness=112)) && sim.writes==0)
    api.command(write,light,Target(on=false))
    val request=JsonParser.parseString(sim.lastPayload).asJsonObject.getAsJsonArray("devices").single().asJsonObject
    verify("single target POST",request.get("id").asString=="lamp" && !request.getAsJsonArray("actions")[0].asJsonObject.getAsJsonObject("state").get("value").asBoolean)
    sim.action=done.replace("DONE","ERROR")
    verify("per-device rejection",refuse(write,light,Target(false)))
    sim.action=done.replace("lamp","other")
    verify("wrong response id",refuse(write,light,Target(false)))
    sim.action=done.replace("on_off","range").replace("\"on\"","\"brightness\"")
    api.command(write,light,Target(brightness=56))
    verify("absolute brightness",sim.lastPayload.contains("\"value\":56") && sim.lastPayload.contains("\"relative\":false"))
    for(code in listOf(401,403,429,503)){
        sim.error=code
        verify("HTTP $code",(runCatching{api.homes(read)}.exceptionOrNull() as? Problem)?.status==code)
    }
    sim.error=0;sim.invalid=true
    verify("malformed response",runCatching{api.homes(read)}.isFailure)
    sim.invalid=false
    val plan=Plan()
    verify("v1 migration",Storage.decode(oldData(plan))==plan)
    val mapped=plan.link(items)
    verify("bind by room and no demo leak",mapped.devices.size==6 && mapped.devices.all{it.key!=""} && mapped.devices.first().zone==0 && mapped.devices.last().zone == -1)
    val moved=mapped.position(0,plan.zones[1].center)
    val linked=moved.link(items.reversed().map{it.copy(name=it.name+" 2")})
    verify("ID survives remote rename and reorder",linked.devices.first().key=="lamp" && linked.devices.first().zone==1)
    val extra=linked.addRoom("Кабинет")!!
    val sideDoor=extra.door(5,Door(side=1,width=55,offset=.3))
    verify("extra door persisted",sideDoor.gates[5].vertical && Storage.decode(Storage.encode(sideDoor))==sideDoor)
    verify("extra door removed",sideDoor.removeRoom(5).doors==linked.doors)
    val assigned=extra.seat(5,6)!!
    verify("place unknown device in extra room",assigned.devices.last().zone==6 && assigned.room(6)==5)
    verify("new room collision",assigned.setBox(0,assigned.zones[0])==assigned)
    val split=assigned.copy(dividers=listOf(Divider(6,gap=true),Divider(1,vertical=true)))
    verify("v2 full persistence",Storage.decode(Storage.encode(split))==split)
    val removed=split.removeRoom(5)
    verify("room removal keeps cloud ID",removed.devices.last().key=="new" && removed.devices.last().zone == -1 && removed.dividers.size==1)
    val host=TestPlatform()
    val panel=Panel(plan,host){}
    val hub=Hub(panel,host,api)
    fun drag(a:Pt,b:Pt){panel.render();panel.press(a);panel.move(b);panel.release(b)}
    fun click(x:Double,y:Double)=drag(Pt(x,y),Pt(x,y))
    fun snapshot(name:String){ImageIO.write(panel.render(),"png",File(folder,"$name.png"))}
    panel.select(Mode.PLAN);panel.select(Tool.ROOM)
    click(978.0,547.0)
    verify("add room via toolbar",panel.room==5 && panel.plan.rooms.last()=="Кабинет")
    val corner=panel.cam.screen(panel.plan.extra[0].at(1.0,1.0))
    drag(corner,corner+Pt(45.0,39.0))
    verify("new room resize",panel.plan.extra[0].w>220)
    snapshot("rooms")
    panel.select(Tool.DOOR);panel.choose(5)
    click(978.0,296.0)
    verify("switch door side",panel.plan.doors[5].side==1)
    val handle=panel.cam.screen(panel.plan.gates[5].opening(panel.plan.doors[5]).along(.5))
    drag(handle,handle+Pt(.0,28.0))
    verify("move additional door",panel.plan.doors[5].offset>.5)
    panel.undo();panel.undo()
    verify("undo additional door edits",panel.plan.doors[5].side==0 && panel.plan.doors[5].offset==.5)
    panel.select(Tool.DIVIDER)
    host.choices.add(1);click(953.0,580.0)
    val mid=panel.cam.screen(panel.plan.zones[1].at(.5,.3))
    drag(mid,mid+Pt(48.0,11.0))
    click(928.0,495.0);click(1103.0,495.0)
    verify("partition drag rotation and opening",panel.plan.dividers.single().let{it.vertical && it.gap && it.u>.5})
    snapshot("partitions")
    panel.select(Mode.DEVICES);click(1017.0,593.0)
    val z=panel.cam.screen(panel.plan.where(panel.plan.devices.first()))
    drag(z,panel.cam.screen(panel.plan.where(panel.plan.devices[2])))
    verify("grid collision refused",panel.plan.where(panel.plan.devices.first()).distance(panel.cam.world(z))<.1)
    drag(z,panel.cam.screen(Pt(473.0,414.0)))
    verify("grid snapped drop",panel.plan.where(panel.plan.devices.first()).distance(Pt(480.0,420.0))<.1)
    val demoBefore=panel.plan
    hub.start();host.choices.add(0)
    click(1160.0,50.0)
    host.waitFor{panel.live && hub.data.size==6 && hub.data.values.all{it.readAt>0}}
    verify("UI accepts alphanumeric code","code=09Ab-q_P%2BZ.7%2F%3D&" in sim.authBody)
    verify("login and async refresh",!hub.writable && panel.free==1 && hub.data["motion"]?.motion==true)
    snapshot("yandex")
    val count=sim.writes
    click(1207.0,239.0)
    verify("lamp card is read only",host.message.contains("Только просмотр") && host.options.size==1 && sim.writes==count)
    verify("API with no scene metadata",host.message.contains("Режимы от Яндекса · не переданы"))
    click(1207.0,378.0)
    verify("motion time shown",host.message.contains("Последнее замеченное движение") && host.options.size==1)
    panel.select(Mode.DEVICES)
    host.choices.add(0);host.choices.add(5)
    panel.unplaced()
    verify("cloud placement and persistence",host.plan?.devices?.last()?.zone==6 && panel.free==0)
    panel.renameDevice()
    verify("local alias keeps original",panel.plan.devices.last().alias=="Кабинет" && panel.plan.devices.last().name=="Без комнаты")
    panel.deleteDevice()
    verify("no remove call",sim.writes==count && panel.plan.devices.size==6)
    host.choices.add(2);hub.menu()
    host.waitFor{hub.writable && panel.live && hub.data.size==6 && hub.data["lamp"]?.readAt!=0L}
    verify("control re-login keeps map",panel.plan.devices.last().alias=="Кабинет" && panel.free==0)
    host.approve=false
    host.choices.add(1);hub.detail("lamp")
    verify("cancel switch",host.confirmation.contains("Выключить") && sim.writes==count)
    host.inputValue="56"
    host.confirmation=""
    host.approve=true
    sim.action=done
    val before=sim.lampReads
    host.choices.add(1);hub.detail("lamp")
    host.waitFor{host.message.startsWith("Команда принята")}
    verify("read back real state after POST",sim.writes==count+1 && sim.lampReads>before && hub.data["lamp"]?.power==true)
    sim.action=done.replace("on_off","range").replace("\"on\"","\"brightness\"")
    host.message="";host.confirmation="";host.approve=false
    val previousReads=sim.lampReads
    host.choices.add(2);hub.detail("lamp")
    host.waitFor{sim.lampReads>previousReads && sim.writes==count+2}
    verify("card applies brightness without confirmation",host.confirmation.isEmpty() && sim.lastPayload.contains("\"value\":56"))
    host.approve=true
    host.choices.add(3);hub.menu()
    verify("logout cleans token and restores demo",host.access==null && !panel.live && panel.plan==demoBefore)
    hub.close()
    val byToken=TestPlatform()
    val readPanel=Panel(plan,byToken){}
    val readHub=Hub(readPanel,byToken,api)
    byToken.choices.addAll(listOf(3,0));readHub.menu()
    byToken.waitFor{readPanel.live}
    verify("explicit token login read-only",byToken.access?.write==false && !readHub.writable)
    readHub.close()
    val practice=TestPlatform()
    val demoPanel=Panel(plan,practice){}
    val offline=Hub(demoPanel,practice,Yandex(Wire{_,_,_->error("demo must not use HTTP")}))
    practice.choices.add(4);offline.menu()
    verify("practice without credentials",offline.simulation && demoPanel.plan.groups.single().ids.size==5 && practice.access==null)
    ImageIO.write(demoPanel.render(),"png",File(folder,"chandelier.png"))
    val group=demoPanel.plan.groups.single()
    practice.choices.add(2);offline.groupCard(group)
    verify("switch all five",group.ids.all{offline.data[it]?.power==false})
    practice.choices.add(1);offline.groupCard(group)
    verify("switch group on",group.ids.all{offline.data[it]?.power==true})
    practice.inputValue="30";practice.choices.add(3);offline.groupCard(group)
    verify("group brightness",group.ids.all{offline.data[it]?.dimmer?.level==30})
    practice.inputValue="4500";practice.choices.add(4);offline.groupCard(group)
    verify("group white",group.ids.all{offline.data[it]?.tone?.kelvin==4500})
    practice.inputValue="#EE20AC";practice.choices.add(5);offline.groupCard(group)
    verify("group colour",group.ids.all{offline.data[it]?.tone?.rgb==0xEE20AC})
    offline.detail(group.ids.first())
    verify("lamp card lists native modes only",practice.message.contains("Режимы от Яндекса · Чтение, Океан, Вечеринка") &&
        !practice.message.contains("Закатный"))
    practice.inputValue="100";practice.approve=false;practice.choices.add(2);offline.detail("test-pot")
    verify("card asks to boil and respects cancellation",practice.confirmation.contains("кипячение до 100 °C") &&
        offline.data["test-pot"]?.power==false)
    practice.approve=true;practice.choices.add(2);offline.detail("test-pot")
    verify("card confirms boil",offline.data["test-pot"]?.heat?.setting==100.0 && offline.data["test-pot"]?.power==true)
    practice.inputValue="80";practice.choices.add(2);offline.detail("test-pot")
    verify("kettle card heating",offline.data["test-pot"]?.power==true && practice.message.contains("41,2 °C") && practice.message.contains("80 °C"))
    practice.inputValue="Тройная";practice.chosenLamps=group.ids.take(3);offline.editGroup(group)
    verify("edit five to three",demoPanel.plan.groups.single().ids.size==3 && demoPanel.plan.rows.size==offline.data.size-2)
    demoPanel.undo()
    verify("undo group edit",demoPanel.plan.groups.single()==group)
    practice.choices.add(8);offline.groupCard(group)
    verify("disband without removing lamps",demoPanel.plan.groups.isEmpty() && demoPanel.plan.devices.size==offline.data.size)
    practice.inputValue="Свет";practice.chosenLamps=group.ids.take(2);offline.editGroup(null)
    verify("new pair from picker",demoPanel.plan.groups.single().name=="Свет" && practice.plan?.groups?.single()?.ids?.size==2)
    practice.choices.add(1);offline.menu()
    verify("exit demo",!demoPanel.live && practice.access==null)
    offline.close()
}
