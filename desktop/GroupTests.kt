package ru.homepanel.demo

import com.google.gson.JsonParser

// Exercise the actual command dispatcher without any external traffic.
private class GroupWire:Wire {
    val lamps=linkedMapOf("lamp" to true,"socket" to true)
    var failId=""
    var writes=0
    var reads=0
    override fun send(url:String,token:String?,body:String?):Response {
        check(token=="test-local")
        val response=when(url){
            "$API/user/info"->"""{"status":"ok","households":[{"id":"flat","name":"Дом"}],
                "devices":[{"id":"lamp","household_id":"flat","name":"Свет","type":"devices.types.light"},
                {"id":"socket","household_id":"flat","name":"Розетка","type":"devices.types.socket"}]}"""
            "$API/devices/actions"->{
                writes++
                val devices=JsonParser.parseString(body!!).asJsonObject.getAsJsonArray("devices")
                check(devices.size()==2 && devices.map{it.asJsonObject.get("id").asString}.toSet()==lamps.keys)
                val entries=devices.joinToString(","){item->
                    val row=item.asJsonObject
                    val key=row.get("id").asString
                    val action=row.getAsJsonArray("actions").single().asJsonObject
                    check(action.get("type").asString=="devices.capabilities.on_off")
                    val state=action.getAsJsonObject("state")
                    check(state.get("instance").asString=="on")
                    if(key!=failId)lamps[key]=state.get("value").asBoolean
                    val verdict=if(key==failId)"ERROR" else "DONE"
                    """{"id":"$key","capabilities":[{"type":"devices.capabilities.on_off",
                        "state":{"instance":"on","action_result":{"status":"$verdict"}}}]}"""
                }
                """{"status":"ok","devices":[$entries]}"""
            }
            else->{
                val key=url.substringAfterLast('/')
                check(key in lamps && body==null)
                synchronized(this){reads++}
                val state=lamps.getValue(key)
                """{"status":"ok","id":"$key","state":"online","capabilities":[
                    {"type":"devices.capabilities.on_off","state":{"instance":"on","value":$state}}]}"""
            }
        }
        return Response(200,response)
    }
}

fun groupTests(verify:(String,Boolean)->Unit) {
    val demo=practiceHouse(System.currentTimeMillis())
    val lamp=demo.devices.first()
    val socket=lamp.copy(id="socket",type="devices.types.socket",dimmer=null,tone=LightTone())
    val pot=demo.devices.first{it.kind==Kind.KETTLE}
    val motion=demo.devices.first{it.kind==Kind.MOTION}
    val climate=demo.devices.first{it.kind==Kind.SENSOR}
    val unknown=socket.copy(id="unsupported",type="devices.types.unknown",canPower=false,power=null)
    val raw=Plan().link(demo.devices+socket+unknown)
    val keys=listOf(pot.id,motion.id,climate.id,socket.id,unknown.id)
    val pack=raw.grouped(null,"Приборы",keys)!!
    val group=pack.groups.single()
    verify("general group supports sensors, sockets, heaters and unknown types",pack.valid() && group.ids.toSet()==keys.toSet())
    verify("general group persistence",Storage.decode(Storage.encode(pack))==pack)
    verify("general group only one map anchor",pack.rows.count{pack.devices[it].key in keys}==1)
    verify("group survives inventory reorder",pack.link(listOf(unknown,socket)+demo.devices.reversed()).groups==pack.groups)
    val moved=pack.position(pack.devices.indexOfFirst{it.key==group.anchor},pack.zones[1].center)
    val changed=moved.grouped(group,"Датчики",listOf(lamp.id,socket.id))!!
    val icon=changed.devices.single{it.key==changed.groups.single().anchor}
    verify("anchor replacement preserves map coordinates",changed.where(icon)==pack.zones[1].center)
    val ix=moved.devices.indexOfFirst{it.key==group.anchor}
    val hidden=moved.copy(devices=moved.devices.with(ix,moved.devices[ix].copy(zone=-1,lastZone=1)))
    val switched=hidden.grouped(group,"Скрытая",listOf(lamp.id,socket.id))!!
    val replacement=switched.devices.first{it.key==switched.groups.single().anchor}
    verify("hidden group still knows its last room",replacement.zone == -1 && replacement.lastZone==1)
    verify("group rejects missing ID",raw.grouped(null,"Нет",listOf("missing",pot.id))==null)
    verify("group rejects shared membership",pack.grouped(null,"Повтор",listOf(motion.id,lamp.id))==null)
    verify("ungroup keeps every device",pack.ungroup(group).devices.map{it.key}==raw.devices.map{it.key})
    verify("group power for light and socket",canGroupPower(listOf(lamp,socket),true) && canGroupPower(listOf(lamp,socket),false))
    verify("no group heating",!canGroupPower(listOf(lamp,pot),true) && !canGroupPower(listOf(pot,pot.copy(id="pot2")),true))
    verify("no partial power on sensors",!canGroupPower(listOf(socket,motion),true))
    verify("offline blocks group power",!canGroupPower(listOf(lamp,socket.copy(online=false)),false))
    verify("do not mix homes",!canGroupPower(listOf(lamp,socket.copy(home="elsewhere")),true))

    val demoHost=TestPlatform()
    val demoPanel=Panel(Plan(),demoHost){}
    val preview=Hub(demoPanel,demoHost,Yandex(Wire{_,_,_->error("unexpected network in demo")}))
    preview.openPractice()
    demoHost.inputValue="Измерения"
    demoHost.chosenLamps=listOf(pot.id,climate.id,motion.id)
    preview.editGroup(null)
    val mixed=demoPanel.plan.groups.single{it.name=="Измерения"}
    verify("mixed group editor",mixed.ids.size==3 && preview.activeHome==PRACTICE_HOME)
    preview.groupCard(mixed)
    verify("mixed group has only individual device control",demoHost.options.any{it=="Управлять по отдельности"} &&
        demoHost.options.none{it.startsWith("Включить") || it.startsWith("Нагреть") || it.startsWith("Пресеты")})
    val saved=preview.data.getValue(pot.id)
    preview.radialSend(mixed.ids,Target(on=true))
    preview.radialSend(mixed.ids,Target(heat=80.0))
    preview.radialSend(mixed.ids,Target(keepWarm=true))
    verify("group cannot start keep warm",preview.data.getValue(pot.id).keepWarm==saved.keepWarm)
    verify("radial never heats with group actions",preview.data.getValue(pot.id).let{it.power==saved.power && it.heat==saved.heat})
    val chandelier=demoPanel.plan.groups.first()
    val sentinel=listOf("no dialog")
    demoHost.options=sentinel
    preview.radialSend(chandelier.ids.reversed(),Target(brightness=40))
    preview.radialRefresh(chandelier.ids)
    verify("full group accepts arbitrary ID order",chandelier.ids.all{preview.data.getValue(it).dimmer?.level==40})
    preview.radialSend(chandelier.ids.take(2),Target(brightness=60))
    preview.radialSend(chandelier.ids+chandelier.ids.first(),Target(on=false))
    verify("cannot issue ad hoc subset or duplicate writes",chandelier.ids.all{preview.data.getValue(it).dimmer?.level==40 && preview.data.getValue(it).power==true})
    preview.radialSend(listOf(chandelier.ids.last()),Target(on=false))
    verify("radial can select one member",chandelier.ids.count{preview.data.getValue(it).power==false}==1)
    verify("no demo dialogs on map",demoHost.options==sentinel)
    val bulbs=chandelier.ids
    val last=bulbs.last()
    for(id in bulbs.dropLast(1))preview.data[id]=preview.data.getValue(id).copy(online=false)
    preview.radialSend(bulbs,Target(on=true))
    preview.radialSend(bulbs,Target(brightness=73))
    verify("last reachable bulb accepts both power and brightness",
        preview.data[last]?.power==true && preview.data[last]?.dimmer?.level==73 &&
        bulbs.dropLast(1).all{preview.data[it]?.dimmer?.level==40})
    preview.data[last]=preview.data.getValue(last).copy(online=false)
    preview.groupCard(chandelier)
    preview.radialSend(bulbs,Target(brightness=60))
    verify("fully offline group offers refresh without fabricating a command",
        !preview.radialAllowed(bulbs) && "Обновить группу" in demoHost.options &&
        "Задать яркость" !in demoHost.options && preview.data[last]?.dimmer?.level==73)
    preview.close()
    verify("closed hub blocks radial",!preview.radialAllowed(chandelier.ids))

    val fake=GroupWire()
    val host=TestPlatform().apply{access=Session("test-local",true,0)}
    val panel=Panel(Plan(),host){}
    val hub=Hub(panel,host,Yandex(fake))
    try {
        hub.start()
        host.waitFor{hub.data.size==2 && hub.data.values.all{it.online==true}}
        val ids=fake.lamps.keys.toList()
        verify("must group before dispatch",!hub.radialAllowed(ids))
        panel.change(panel.plan.grouped(null,"Пара",ids)!!)
        verify("complete registered group allowed",hub.radialAllowed(ids))
        host.options=sentinel
        val old=hub.data.getValue("lamp")
        hub.data["lamp"]=old.copy(readAt=1)
        verify("stale readings blocked",!hub.radialAllowed(ids))
        hub.data["lamp"]=old
        hub.radialSend(ids.reversed(),Target(on=false))
        verify("repeat blocked during write",!hub.radialAllowed(ids))
        host.waitFor{hub.radialAllowed(ids)}
        verify("one mixed power POST and readback",fake.writes==1 && fake.reads==4 && hub.data.values.all{it.power==false})
        fake.failId="socket"
        hub.radialSend(ids,Target(on=true))
        host.waitFor{hub.radialAllowed(ids)}
        verify("partial result named inline",fake.writes==2 && hub.status.contains("Розетка") && hub.data.getValue("socket").power==false)
        val reads=fake.reads
        hub.radialRefresh(ids)
        host.waitFor{hub.radialAllowed(ids)}
        verify("refresh only reads",fake.reads==reads+2 && fake.writes==2 && host.options==sentinel)
    }finally{hub.close()}
}
