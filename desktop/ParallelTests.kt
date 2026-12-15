package ru.homepanel.demo

import com.google.gson.JsonParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Real Hub, JSON transport and UI callbacks. Hold responses with latches
// rather than requiring the CI machine to finish in a particular duration.
private class ChandelierWire:Wire{
    val ids=(1..5).map{"bulb$it"}
    val writes=CopyOnWriteArrayList<List<String>>()
    val reads=CopyOnWriteArrayList<String>()
    private val on=ConcurrentHashMap<String,Boolean>()
    private val levels=ConcurrentHashMap<String,Int>()
    private val running=AtomicInteger()
    val peak=AtomicInteger()
    val firstWave=CountDownLatch(3)
    val slow=CountDownLatch(1)
    val three=CountDownLatch(1)
    @Volatile var block=false
    @Volatile var offline=""
    @Volatile var limited=false
    @Volatile var staleOnce=""
    override fun send(url:String,token:String?,body:String?):Response{
        check(token=="test-local")
        if(url=="$API/user/info"){
            val devices=ids.joinToString(","){"""{"id":"$it","name":"$it","room":"k","household_id":"flat","type":"devices.types.light"}"""}
            return Response(200,"""{"status":"ok","households":[{"id":"flat","name":"Дом"}],"rooms":[{"id":"k","name":"Кухня","household_id":"flat"}],"devices":[$devices]}""")
        }
        if(url=="$API/devices/actions"){
            val devices=JsonParser.parseString(body!!).asJsonObject.getAsJsonArray("devices")
            val recipients=devices.map{it.asJsonObject.get("id").asString}
            writes.add(recipients)
            if(limited)return Response(429,"{}","60")
            val replies=devices.joinToString(","){item->
                val d=item.asJsonObject
                val id=d.get("id").asString
                val a=d.getAsJsonArray("actions").single().asJsonObject
                val type=a.get("type").asString
                val state=a.getAsJsonObject("state")
                val key=state.get("instance").asString
                when(key){
                    "on"->on[id]=state.get("value").asBoolean
                    "brightness"->levels[id]=state.get("value").asInt
                    else->error("unexpected command")
                }
                """{"id":"$id","capabilities":[{"type":"$type","state":{"instance":"$key","action_result":{"status":"DONE"}}}]}"""
            }
            return Response(200,"""{"status":"ok","devices":[$replies]}""")
        }
        val id=url.substringAfterLast("/")
        check(id in ids && body==null)
        val count=running.incrementAndGet()
        peak.updateAndGet{maxOf(it,count)}
        try{
            reads.add(id)
            var power=on[id]?:false
            val level=levels[id]?:55
            if(id==staleOnce){staleOnce="";power=!power}
            if(block){
                firstWave.countDown()
                if(id==ids.first())check(slow.await(10,TimeUnit.SECONDS))
                else check(three.await(10,TimeUnit.SECONDS))
            }
            if(id==offline)return Response(200,"""{"status":"ok","id":"$id","state":"offline"}""")
            return Response(200,"""{"status":"ok","id":"$id","state":"online","capabilities":[
                {"type":"devices.capabilities.on_off","state":{"instance":"on","value":$power}},
                {"type":"devices.capabilities.range","parameters":{"instance":"brightness","range":{"min":1,"max":100,"precision":1}},
                 "state":{"instance":"brightness","value":$level}}]}""")
        }finally{running.decrementAndGet()}
    }
}

fun parallelTests(verify:(String,Boolean)->Unit){
    var now=1_000_000_000L
    val host=TestPlatform().apply{access=Session("test-local",true,0L)}
    val panel=Panel(Plan(),host){}
    panel.clock={now}
    val wire=ChandelierWire()
    val ids=wire.ids
    val hub=Hub(panel,host,Yandex(wire))
    try{
        hub.start()
        host.waitFor{hub.data.size==5 && hub.data.values.all{it.online==true}}
        panel.change(panel.plan.grouped(null,"Люстра",ids)!!)
        val group=panel.plan.groups.single()
        wire.reads.clear();wire.block=true
        hub.radialSend(ids,Target(on=true))
        host.waitFor{wire.firstWave.count==0L}
        verify("one group POST and exactly three concurrent reads",wire.writes.toList()==listOf(ids) &&
            wire.reads.size==3 && wire.peak.get()==3)
        wire.three.countDown()
        host.waitFor{hub.data.values.count{it.power==true}==4}
        verify("a slow first lamp does not hide four confirmed lamps",hub.updates.progress(ids)=="Подтверждено 4 из 5" &&
            hub.updates.state(ids)==ChangeState.WAITING && wire.reads.toSet()==ids.toSet())
        now+=3_000_000_000L
        verify("group survives timeout with four controls available",hub.radialAllowed(ids) &&
            hub.availableLamps(ids.map{hub.data.getValue(it)}).map{it.id}==ids.drop(1))
        wire.block=false
        hub.radialSend(ids,Target(brightness=68),drag=true)
        host.waitFor{wire.writes.size==2}
        verify("late lamp excluded but full group retained",wire.writes.last()==ids.drop(1) &&
            panel.plan.groups.single()==group)
        hub.endLightGesture()
        wire.slow.countDown()
        host.waitFor{ids.drop(1).all{hub.data[it]?.dimmer?.level==68}}
        host.waitFor{!hub.syncing}
        wire.offline=ids.first()
        hub.radialRefresh(ids)
        host.waitFor{!hub.syncing}
        hub.groupCard(group)
        verify("card shows available controls and preserves individual access",
            "Включить доступные" in host.options && "Задать яркость" in host.options &&
            "Управлять по отдельности" in host.options && "4 из 5" in host.message)
        panel.pickOnMap(panel.plan.devices.indexOfFirst{it.key==group.anchor})
        fun render(){now+=250_000_000L;panel.render()}
        fun tap(name:String){
            val spot=panel.radial.spot(name)?:error("Missing control $name")
            panel.press(spot);panel.release(spot);render()
        }
        render()
        verify("member list still includes offline lamp",panel.radial.ids.count{it.startsWith("member:")}==5)
        tap("center")
        verify("partial lamp group retains inline adjustment and refresh",
            panel.radial.ids.containsAll(listOf("power","brightness","update")))
        panel.radial.close()
        wire.offline=""
        hub.radialRefresh(ids)
        host.waitFor{!hub.syncing}
        verify("manual refresh restores recovered lamp",hub.availableLamps(hub.data.values.toList()).size==5)
        wire.reads.clear()
        wire.staleOnce=ids.last()
        hub.radialSend(ids,Target(on=false))
        host.waitFor{hub.updates.state(ids)==ChangeState.READY && !hub.syncing}
        verify("only the unconfirmed bulb is polled again, without repeating power",
            wire.writes.size==3 && wire.reads.size==6 && wire.reads.last()==ids.last() &&
            ids.dropLast(1).all{id->wire.reads.count{it==id}==1})
        host.choices.add(4);hub.menu()
        verify("diagnostics include timing and omit credentials and device IDs",
            "Последняя группа" in host.message && "мс" in host.message && "test-local" !in host.message &&
            ids.none{it in host.message})
        wire.limited=true
        hub.radialSend(ids,Target(brightness=72))
        host.waitFor{hub.status.contains("Слишком много")}
        hub.radialSend(ids,Target(brightness=78))
        hub.radialRefresh(ids)
        host.choices.add(4);hub.menu()
        verify("HTTP 429 suspends commands and reads and displays a cooldown",
            !hub.radialAllowed(ids) && "Пауза Яндекса" in host.message && wire.writes.size==4 && wire.reads.size==6)
        now+=90_000_000_000L
        verify("a rejected target cannot lock the group after a pause",
            hub.updates.state(ids)==ChangeState.READY && hub.updates.dueIds().toSet()==ids.toSet())
    }finally{
        wire.slow.countDown();wire.three.countDown();hub.close()
    }
}

// Report the timing but assert the behavior, not a wall-clock cutoff on shared CI.
fun groupLatencyTest(verify:(String,Boolean)->Unit){
    val wire=ChandelierWire()
    val delay=java.util.concurrent.atomic.AtomicBoolean(false)
    val transport=Wire{url,token,body->
        if(delay.get())Thread.sleep(300)
        wire.send(url,token,body)
    }
    val host=TestPlatform().apply{access=Session("test-local",true,0L)}
    val panel=Panel(Plan(),host){}
    val hub=Hub(panel,host,Yandex(transport))
    try{
        hub.start()
        host.waitFor{hub.data.size==5 && hub.data.values.all{it.online==true}}
        panel.change(panel.plan.grouped(null,"Люстра",wire.ids)!!)
        wire.reads.clear()
        delay.set(true)
        // Reproduce the 0.4.3 request order against the same fake transport.
        val before=hub.data.values.toList()
        val baseline=Yandex(transport)
        val session=requireNotNull(host.access)
        val oldStart=System.nanoTime()
        baseline.groupPower(session,before,Target(on=false))
        before.forEachIndexed{i,d->
            if(i!=0)Thread.sleep(310)
            check(baseline.detail(session,d).power==false)
        }
        println("BENCH 0.4.3 sequential reference (ms) "+(System.nanoTime()-oldStart)/1_000_000L)
        wire.reads.clear();wire.writes.clear()
        val start=System.nanoTime()
        hub.radialSend(wire.ids,Target(on=true))
        host.waitFor{!hub.syncing && hub.data.values.all{it.power==true}}
        val elapsed=(System.nanoTime()-start)/1_000_000L
        println("BENCH 5 lamps, 300 ms per request, power to confirmed (ms) $elapsed")
        verify("group confirmed on delayed network",wire.writes.single()==wire.ids &&
            wire.reads.size==5 && hub.updates.state(wire.ids)==ChangeState.READY)
        wire.reads.clear();wire.writes.clear()
        val gesture=System.nanoTime()
        for(level in 10..90 step 10)hub.radialSend(wire.ids,Target(brightness=level),drag=true)
        hub.endLightGesture()
        host.waitFor{!hub.syncing && hub.data.values.all{it.dimmer?.level==90}}
        println("BENCH 5 lamps, 9 immediate samples, 300 ms per request, release to confirmed (ms) "+
            (System.nanoTime()-gesture)/1_000_000L)
        verify("slow writes coalesce to first and final samples for all five lamps",
            wire.writes.size==2 && wire.writes.all{it==wire.ids} && wire.reads.size==5 &&
            hub.updates.state(wire.ids)==ChangeState.READY)
    }finally{hub.close()}
}
