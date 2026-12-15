package ru.homepanel.demo

import com.google.gson.JsonParser
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Exercise the real asynchronous Hub, including response parsing. Only HTTP
// and the UI clock are synthetic. Each gate holds a reply, not the UI thread.
private class TimingWire:Wire {
    @Volatile var reads=0
    @Volatile var powerWrites=0
    val powerReply=CountDownLatch(1)
    val staleReply=CountDownLatch(1)
    val levels=CopyOnWriteArrayList<Int>()
    private var on=true
    private var level=75

    override fun send(url:String,token:String?,body:String?):Response {
        if(url=="$API/user/info")return Response(200,"""{"status":"ok",
          "households":[{"id":"flat","name":"Дом"}],
          "rooms":[{"id":"k","name":"Кухня","household_id":"flat"}],
          "devices":[{"id":"lamp","name":"Свет","type":"devices.types.light","room":"k","household_id":"flat"}]}""")
        if(url=="$API/devices/lamp"){
            val reply="""{"status":"ok","id":"lamp","state":"online","capabilities":[
              {"type":"devices.capabilities.on_off","state":{"instance":"on","value":$on}},
              {"type":"devices.capabilities.range","parameters":{"instance":"brightness","range":{"min":1,"max":100,"precision":1}},
               "state":{"instance":"brightness","value":$level}}]}"""
            when(++reads){
                2->return Response(200,"""{"status":"ok","id":"lamp","state":"offline"}""")
                3->check(powerReply.await(12,TimeUnit.SECONDS))
                4->check(staleReply.await(12,TimeUnit.SECONDS))
            }
            return Response(200,reply)
        }
        check(url=="$API/devices/actions" && body!=null)
        val a=JsonParser.parseString(body).asJsonObject.getAsJsonArray("devices")[0].asJsonObject
            .getAsJsonArray("actions")[0].asJsonObject
        val type=a.get("type").asString
        val state=a.getAsJsonObject("state")
        val key=state.get("instance").asString
        when(key){
            "on"->{on=state.get("value").asBoolean;powerWrites++}
            "brightness"->{level=state.get("value").asInt;levels.add(level)}
            else->error("unexpected action")
        }
        return Response(200,"""{"status":"ok","devices":[{"id":"lamp","capabilities":[
          {"type":"$type","state":{"instance":"$key","action_result":{"status":"DONE"}}}]}]}""")
    }
}

fun timingTests(verify:(String,Boolean)->Unit){
    var now=1_000_000_000L
    val host=TestPlatform().apply{access=Session("sample",true,0L)}
    val panel=Panel(Plan(),host){}
    panel.clock={now}
    val wire=TimingWire()
    val hub=Hub(panel,host,Yandex(wire))
    val menu=panel.radial
    fun render(ms:Long=0){now+=ms*1_000_000;panel.render()}
    fun tap(id:String){
        val spot=menu.spot(id)?:error("Missing $id in "+menu.ids)
        panel.press(spot);panel.release(spot);render()
    }
    try {
        hub.start()
        host.waitFor{hub.data["lamp"]?.online==true}
        val item=hub.data.getValue("lamp")
        val changes=DeviceUpdates{now}
        changes.expect(listOf(item),Target(on=false))
        changes.observe(item)
        verify("stale state is not confirmation",changes.state("lamp")==ChangeState.WAITING &&
            changes.nextRead()=="lamp" && changes.state("other")==ChangeState.READY)
        changes.observe(item.copy(power=false))
        verify("fast acknowledgement needs no timeout",changes.state("lamp")==ChangeState.READY &&
            changes.nextRead()==null && changes.repaintAfter==null)

        val d=panel.plan.devices.single{it.key=="lamp"}
        panel.pickOnMap(panel.plan.devices.indexOf(d))
        render(300)
        tap("power")
        host.waitFor{hub.data["lamp"]?.online==false}
        render()
        verify("temporary offline response keeps the ring but cannot authorize a command",
            "power" in menu.ids && "brightness" in menu.ids && "update" !in menu.ids && !hub.radialAllowed(listOf("lamp")))
        host.waitFor{wire.reads==3}
        verify("pending power keeps the controls and grays only the selected device",
            panel.stateOf(d)==ChangeState.WAITING && "power" in menu.ids && "update" !in menu.ids)
        render(2999)
        verify("no fallback at 2999 ms","power" in menu.ids && "update" !in menu.ids)
        render(1)
        verify("refresh replaces actions at 3000 ms even during blocked HTTP",
            panel.stateOf(d)==ChangeState.LATE && "update" in menu.ids && "power" !in menu.ids)
        wire.powerReply.countDown()
        host.waitFor{hub.data["lamp"]?.power==false}
        render()
        verify("a late reply restores actions without a second command",
            panel.stateOf(d)==ChangeState.READY && "power" in menu.ids && wire.powerWrites==1)

        tap("brightness");render(200)
        val c=menu.center
        panel.press(c+Pt(-112.0,0.0))
        host.waitFor{wire.levels.isNotEmpty()}
        verify("first network write before release",wire.levels.toList()==listOf(18))
        // Do not yield to callbacks between these samples.
        panel.move(c+Pt(-95.0,-35.0))
        panel.move(c+Pt(-60.0,-80.0))
        panel.move(c+Pt(0.0,-112.0))
        host.waitFor{wire.levels.lastOrNull()==51}
        render(4000)
        verify("drag coalesces writes, defers reads and keeps the dial after three seconds",
            wire.levels.toList()==listOf(18,51) && wire.reads==3 &&
                panel.stateOf(d)==ChangeState.WAITING && "plus" in menu.ids && "apply" !in menu.ids)
        panel.release(c+Pt(0.0,-112.0))
        host.waitFor{wire.reads==4}
        tap("plus")
        host.waitFor{wire.levels.lastOrNull()==52}
        verify("a blocked read does not delay a new light command",wire.staleReply.count==1L)
        wire.staleReply.countDown()
        host.waitFor{
            check(hub.data["lamp"]?.dimmer?.level!=51){"A stale read overwrote a newer edit"}
            hub.data["lamp"]?.dimmer?.level==52
        }
        render()
        verify("readback preserves the new dial value and open controls",
            wire.levels.toList()==listOf(18,51,52) && wire.reads==5 &&
                panel.stateOf(d)==ChangeState.READY && "plus" in menu.ids && "apply" !in menu.ids)
    }finally{
        wire.powerReply.countDown();wire.staleReply.countDown();hub.close()
    }
}
