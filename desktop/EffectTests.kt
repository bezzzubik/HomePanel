package ru.homepanel.demo

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.abs

private val fire=LightEffect.SLOW_FIRE

fun effectTests(folder:File,verify:(String,Boolean)->Unit){
    val step=fire.intervalMs/1000.0
    val samples=(0..2400).map{fire.frame(it*step)}
    verify("warm spectrum and changing light without blackouts",samples.all{
        val hsv=rgbToHsv(it.rgb)
        hsv.get("h").asInt in 7..39 && hsv.get("v").asInt==100 && it.brightness in 28..74
    } && samples.minOf{it.brightness}<32 && samples.maxOf{it.brightness}>70)
    val d=practiceHouse(System.currentTimeMillis()).devices.first{it.tone.model=="hsv"}
    fun channelStep(a:LightFrame,b:LightFrame)=listOf(0,8,16).maxOf{shift->
        abs((a.rgb shr shift and 255)-(b.rgb shr shift and 255))
    }
    fun wireColor(f:LightFrame):Hsv{
        val value=f.targets(d).single().action(d).getAsJsonObject("state").getAsJsonObject("value")
        return Hsv(value["h"].asInt,value["s"].asInt,value["v"].asInt)
    }
    verify("five lamps stay within one brightness point and four RGB units per step",(0..4).all{i->
        (0..2400).map{fire.frame(it*step,i)}.zipWithNext().all{(a,b)->
            abs(a.brightness-b.brightness)<=1 && channelStep(a,b)<=4
        }
    })
    verify("actual HSV commands avoid hue jitter at low brightness",(0..4).all{i->
        (0..2400).map{wireColor(fire.frame(it*step,i))}.zipWithNext().all{(a,b)->
            abs(a.h-b.h)<=1 && abs(a.s-b.s)<=1 && abs(a.v-b.v)<=1
        }
    })
    verify("slow responses cannot skip over a normal frame",step==.75 &&
        fire.advanceSeconds(-1)==.0 && fire.advanceSeconds(100_000_000L)==.1 &&
        fire.advanceSeconds(1_250_000_000L)==step && fire.advanceSeconds(10_000_000_000L)==step)
    verify("fade from bright or dim white stays gradual and meets the wave",(0..4).all{i->
        listOf(1,60,100).all{level->
            val start=LightFrame(0xFFFFFF,level)
            val ramp=(0..32).map{fire.frame(it*step,i,start)}
            ramp.first()==start && ramp.last()==fire.frame(24.0,i) &&
                ramp.zipWithNext().all{(a,b)->abs(a.brightness-b.brightness)<=3 && channelStep(a,b)<=12}
        }
    })
    verify("neighbouring lights have a small phase offset",(0..4).map{fire.frame(10.0,it)}.distinct().size>=3)
    val rgb=d.copy(dimmer=Dimmer(0,100,10,60),tone=LightTone("rgb"))
    val sample=LightFrame(0xFF6600,34)
    verify("RGB plus an absolute stepped dimmer",sample.targets(rgb)==listOf(Target(rgb=0xFF6600),Target(brightness=30)))
    verify("RGB-only lamp uses scaled channels",sample.targets(rgb.copy(dimmer=null)).single().rgb==0x572300)
    verify("HSV sends colour and V together",sample.targets(d).single().action(d).getAsJsonObject("state")
        .getAsJsonObject("value").get("v").asInt==34)
    verify("HSV value requires an HSV colour command",listOf(
        Target(rgb=0xFF7700,hsvLevel=40) to rgb,Target(on=true,hsvLevel=40) to d,
        Target(rgb=0xFF7700,hsvLevel=0) to d,Target(rgb=0xFF7700,preserveLevel=true,hsvLevel=40) to d
    ).all{(goal,device)->runCatching{goal.checkFor(device,device.readAt)}.exceptionOrNull() is Problem})
    verify("frame rejects off, white and non-light devices",
        listOf(d.copy(power=false),d.copy(tone=LightTone(whites=2700..6500)),d.copy(type="devices.types.socket"))
            .all{runCatching{sample.targets(it)}.isFailure})
    practiceEffect(folder,verify)
    networkEffect(verify)
}

private fun practiceEffect(folder:File,verify:(String,Boolean)->Unit){
    val host=TestPlatform()
    val panel=Panel(Plan(),host){}
    var now=1_000_000_000L
    panel.clock={now}
    val hub=Hub(panel,host,Yandex(Wire{_,_,_->error("Practice must stay local")}))
    val radial=panel.radial
    fun render(){now+=300_000_000L;panel.render()}
    fun tap(p:Pt){panel.press(p);panel.release(p);render()}
    fun press(id:String)=tap(radial.spot(id)?:error("Missing $id in "+radial.ids))
    try{
        hub.start();hub.openPractice();render()
        val group=panel.plan.groups.single()
        val ids=group.ids
        val before=hub.data.toMap()
        panel.pickOnMap(panel.plan.devices.indexOfFirst{it.key==group.anchor});render()
        press("center");press("effects")
        verify("effect page previews without sending changes",hub.playing==null && hub.data==before && radial.previewing)
        press("startEffect")
        verify("start button changes to stop",hub.playing==fire && "stopEffect" in radial.ids)
        repeat(8){
            now+=1_200_000_000L
            checkNotNull(host.queue.poll(4,TimeUnit.SECONDS)).invoke()
        }
        verify("playback slows down after delayed ticks",hub.effectPreview(ids.first())==
            fire.frame(8*fire.intervalMs/1000.0,0,LightFrame.from(before.getValue(ids.first()))))
        render()
        check(ImageIO.write(panel.render(),"png",File(folder,"radial_fire.png")))
        verify("only chandelier lamps changed in simulation",ids.all{hub.data[it]?.tone?.rgb!=null} &&
            hub.data.filterKeys{it !in ids}==before.filterKeys{it !in ids})
        press("stopEffect")
        verify("stop keeps last warm shade",hub.playing==null && ids.all{hub.data[it]?.tone?.rgb!=null})
        press("startEffect")
        tap(Pt(1160.0,149.0))
        verify("overview stop works on the first tap even with the overlay open",hub.playing==null && radial.open)
        press("startEffect");radial.close();render()
        verify("closing the menu keeps the effect",hub.playing==fire)
        tap(Pt(1160.0,149.0))
        verify("overview stop always reachable",hub.playing==null)
        hub.radialSend(listOf(ids.first()),Target(on=false))
        val active=ids.drop(1)
        verify("only lit bulbs selected",hub.effectLamps(ids,false).map{it.id}==active &&
            !hub.startEffect(ids,false,ids,fire) && hub.startEffect(ids,false,active,fire))
        hub.radialSend(listOf("test-light-0"),Target(brightness=24))
        verify("unrelated lamp keeps the effect running",hub.playing==fire)
        hub.radialSend(listOf(active.first()),Target(brightness=44))
        verify("manual adjustment of one member cancels effect",hub.playing==null &&
            hub.data.getValue(active.first()).dimmer?.level==44)
        hub.groupCard(group)
        host.choices.add(host.options.indexOfFirst{it.startsWith(fire.title)})
        hub.groupCard(group)
        verify("card also starts the effect",hub.playing==fire)
        hub.visible(false);hub.visible(true)
        verify("returning from background never restarts it",hub.playing==null)
        val mixedIds=ids+listOf("test-pot","test-motion")
        panel.change(panel.plan.ungroup(group).grouped(null,"Разные",mixedIds)!!)
        verify("mixed group cannot target anything except lamps",
            !hub.startEffect(mixedIds,false,active,fire) && hub.startEffect(mixedIds,true,active,fire))
        panel.undo()
        host.waitFor{hub.playing==null}
        verify("changed membership stops the effect",hub.data["test-pot"]?.power==false && hub.data[ids.first()]?.power==false)
        verify("old member list cannot be used",!hub.startEffect(mixedIds,true,active,fire))
    }finally{hub.close()}
}

// Exercise the real transport and writer against one RGB and one HSV lamp.
private class FireWire:Wire{
    val posts=CopyOnWriteArrayList<JsonArray>()
    val release=CountDownLatch(1)
    @Volatile var block=false
    @Volatile var dropDimmer=false
    @Volatile var limited=false
    override fun send(url:String,token:String?,body:String?):Response{
        check(token=="test-local")
        if(url=="$API/user/info")return Response(200,"""{"status":"ok","households":[{"id":"flat","name":"Дом"}],
            "devices":[{"id":"a","type":"devices.types.light"},{"id":"b","type":"devices.types.light"}]}""")
        if(url!="$API/devices/actions"){
            val id=url.substringAfterLast("/")
            val model=if(id=="a")"rgb" else "hsv"
            return Response(200,"""{"status":"ok","id":"$id","state":"online","capabilities":[
                {"type":"devices.capabilities.on_off","state":{"instance":"on","value":true}},
                {"type":"devices.capabilities.color_setting","parameters":{"color_model":"$model"}},
                {"type":"devices.capabilities.range","parameters":{"instance":"brightness","range":{"min":1,"max":100}},
                 "state":{"instance":"brightness","value":60}}]}""")
        }
        val devices=JsonParser.parseString(body!!).asJsonObject.getAsJsonArray("devices")
        posts.add(devices)
        if(block)check(release.await(10,TimeUnit.SECONDS))
        if(limited)return Response(429,"{}","60")
        val response=devices.reversed().joinToString(","){item->
            val id=item.asJsonObject.get("id").asString
            val replies=item.asJsonObject.getAsJsonArray("actions").reversed().mapNotNull{action->
                val a=action.asJsonObject
                val instance=a.getAsJsonObject("state").get("instance").asString
                if(dropDimmer && instance=="brightness")null
                else """{"type":${a.get("type")},"state":{"instance":"$instance","action_result":{"status":"DONE"}}}"""
            }
            """{"id":"$id","capabilities":[${replies.joinToString()}]}"""
        }
        return Response(200,"""{"status":"ok","devices":[$response]}""")
    }
}

private fun networkEffect(verify:(String,Boolean)->Unit){
    val wire=FireWire()
    val access=Session("test-local",true,0L)
    val host=TestPlatform().apply{this.access=access}
    val panel=Panel(Plan(),host){}
    val api=Yandex(wire)
    val hub=Hub(panel,host,api)
    val ids=listOf("a","b")
    try{
        hub.start()
        host.waitFor{hub.data.size==2 && !hub.syncing}
        panel.change(panel.plan.grouped(null,"Свет",ids)!!)
        val lamps=ids.map{hub.data.getValue(it)}
        val sample=listOf(fire.frame(9.0),fire.frame(9.0,1))
        verify("effect respects write access and freshness",runCatching{
            api.effect(Session("test-local",false,0L),lamps,sample)
        }.isFailure && runCatching{api.effect(access,lamps.map{it.copy(readAt=0)},sample)}.isFailure && wire.posts.isEmpty())
        check(hub.startEffect(ids,false,ids,fire))
        host.waitFor{wire.posts.size>=2 && hub.effectPreview("a")!=null}
        val devices=wire.posts.first()
        fun instances(i:Int)=devices[i].asJsonObject.getAsJsonArray("actions").map{
            it.asJsonObject.getAsJsonObject("state").get("instance").asString
        }
        verify("one POST per frame checks both actions and handles reversed replies",
            devices.size()==2 && instances(0)==listOf("rgb","brightness") && instances(1)==listOf("hsv") &&
            devices!=wire.posts[1] && hub.updates.state(ids)==ChangeState.READY && hub.data.values.toList()==lamps)
        wire.dropDimmer=true
        host.waitFor{hub.playing==null}
        verify("partial confirmation stops further writes","нет подтверждения" in hub.status)
        wire.dropDimmer=false
        wire.block=true
        val before=wire.posts.size
        check(hub.startEffect(ids,false,ids,fire))
        host.waitFor{wire.posts.size>before}
        hub.stopEffect()
        wire.release.countDown()
        host.waitFor{!hub.syncing && hub.updates.nextRead()==null}
        verify("late acknowledgement after stop cannot resume playback",hub.playing==null && wire.posts.size==before+1)
        wire.block=false;wire.limited=true
        check(hub.startEffect(ids,false,ids,fire))
        host.waitFor{hub.coolingDown && hub.playing==null}
        verify("rate limit cancels effect and blocks restart",!hub.startEffect(ids,false,ids,fire) &&
            wire.posts.size==before+2)
    }finally{wire.release.countDown();hub.close()}
}
