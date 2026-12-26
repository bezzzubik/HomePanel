package ru.homepanel.demo

import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

// Synthetic pointer events drive the same controller that Android uses.
fun interactionTests(folder:File,verify:(String,Boolean)->Unit){
    val host=TestPlatform()
    val panel=Panel(Plan(),host){}
    val hub=Hub(panel,host,Yandex(Wire{_,_,_->error("Unexpected HTTP in practice house")}))
    var time=1_000_000_000L
    panel.clock={time}
    val menu=panel.radial
    fun settle(){time+=300_000_000;panel.render()}
    fun tap(p:Pt){panel.render();panel.press(p);panel.release(p);settle()}
    fun press(id:String)=tap(menu.spot(id)?:error("Missing $id in "+menu.ids))
    fun pick(key:String){
        val d=panel.plan.devices.single{it.key==key}
        tap(panel.cam.screen(panel.plan.where(d)))
    }
    fun snap(name:String){check(ImageIO.write(panel.render(),"png",File(folder,"radial_$name.png")))}
    fun outside()=tap(Pt(700.0,720.0))
    hub.openPractice()
    try {
        settle()
        val group=panel.plan.groups.single()
        val start=panel.plan
        pick(group.anchor)
        verify("map opens the five labelled members",menu.ids.count{it.startsWith("member:")}==5 && "center" in menu.ids)
        snap("group")
        press("member:test-light-3")
        press("power")
        verify("only selected bulb switched",group.ids.filter{hub.data[it]?.power==false}==listOf("test-light-3"))
        press("power")
        press("back")
        press("center")
        val controls=listOf("white","brightness","presets","power","color")
        verify("center switches to group actions",menu.ids.containsAll(controls))
        press("brightness")
        val c=menu.center
        panel.press(c+Pt(-112.0,0.0))
        verify("touch immediately changes brightness",group.ids.all{hub.data[it]?.dimmer?.level==18})
        panel.move(c+Pt(0.0,-112.0))
        verify("drag changes light before release",group.ids.all{hub.data[it]?.dimmer?.level==51})
        panel.release(c+Pt(0.0,-112.0));settle()
        verify("brightness stays open without apply","apply" !in menu.ids && "plus" in menu.ids)
        snap("brightness")
        verify("one brightness gesture for all lamps",group.ids.all{hub.data[it]?.dimmer?.level==51})
        press("plus")
        verify("plus applies brightness",group.ids.all{hub.data[it]?.dimmer?.level==52})
        press("back");press("white");tap(menu.center+Pt(0.0,-112.0))
        verify("white dial honors common bounds",group.ids.all{hub.data[it]?.tone?.kelvin==4600})
        press("back");press("center")
        verify("return to members",menu.ids.any{it=="member:test-light-4"})
        outside()
        verify("outside tap closes without pass through",!menu.open && panel.mode==Mode.OVERVIEW)
        pick("test-light-0")
        verify("lamp menu within map",menu.ids.containsAll(controls) &&
            menu.ids.all{panel.cam.map.pad(32.0).contains(menu.spot(it)!!)})
        snap("light")
        press("color")
        tap(menu.center+Pt(108.0,0.0))
        snap("color")
        verify("colour stays open without apply","back" in menu.ids && "apply" !in menu.ids)
        verify("color wheel to RGB",hub.data["test-light-0"]?.tone?.rgb==0xff0000)
        press("back");press("presets");snap("presets")
        press("next");verify("next preset page","preset:6" in menu.ids)
        press("prev");press("preset:2")
        verify("sunset via actual tile",hub.data["test-light-0"]?.tone?.rgb==0xFF794B)
        verify("preset returns to the lighting controls",menu.ids.containsAll(controls))
        outside()
        pick("test-pot")
        verify("kettle actions",menu.ids.containsAll(listOf("heat","water","power")))
        hub.detail("test-pot")
        verify("hold offered once on a supported kettle card",host.options.count{it=="Включить удержание температуры"}==1)
        press("warmOn")
        verify("hold asks for confirmation","confirm" in menu.ids && hub.data["test-pot"]?.keepWarm==false)
        press("cancel");verify("cancel does not start holding",hub.data["test-pot"]?.keepWarm==false)
        press("warmOn");press("confirm")
        verify("warm toggle works separately from power and temperature",hub.data.getValue("test-pot").let{
            it.keepWarm==true && it.power==false && it.heat?.setting==80.0
        } && "warmOff" in menu.ids && "warmOn" !in menu.ids)
        press("warmOff");press("confirm")
        verify("hold turns off independently",hub.data["test-pot"]?.keepWarm==false)
        press("water")
        verify("water details on plan","refresh" in menu.ids)
        press("back");press("heat");press("plus");snap("heat");press("apply")
        verify("kettle requires confirmation",hub.data["test-pot"]?.power==false && "confirm" in menu.ids)
        press("cancel")
        verify("cancel preserves target",hub.data["test-pot"]?.heat?.setting==80.0 && hub.data["test-pot"]?.power==false)
        press("heat");press("plus");press("apply");press("confirm")
        verify("confirmed heat target",hub.data["test-pot"]?.heat?.setting==85.0 && hub.data["test-pot"]?.power==true)
        fun stopHeating(){
            press("power");press("confirm")
            check(hub.data["test-pot"]?.power==false)
        }
        press("heat");press("max");press("apply")
        verify("boil never cycles active heater","confirm" !in menu.ids && hub.data["test-pot"]?.heat?.setting==85.0)
        press("back")
        stopHeating()
        press("heat")
        val endOfScale=menu.center+Pt(79.2,79.2)
        val overshoot=menu.center+Pt(-28.0,108.0)
        panel.press(endOfScale);panel.move(overshoot);panel.release(overshoot);settle()
        press("apply")
        verify("100 still needs explicit confirmation",hub.data["test-pot"]?.heat?.setting==85.0)
        press("confirm")
        verify("kettle stays at 100 after crossing gap",hub.data["test-pot"]?.heat?.setting==100.0)
        press("heat");tap(menu.center+Pt(-79.2,79.2));press("apply");press("confirm")
        verify("minimum remains selectable with new gesture",hub.data["test-pot"]?.heat?.setting==40.0)
        stopHeating()
        press("heat")
        panel.press(menu.center+Pt(-79.2,79.2));panel.move(menu.center)
        panel.release(endOfScale);settle();press("apply");press("confirm")
        verify("quick move through centre from 40 to 100 reaches maximum",hub.data["test-pot"]?.heat?.setting==100.0)
        stopHeating()
        press("heat");press("min");press("max");press("apply");press("confirm")
        verify("tap on maximum caption selects 100",hub.data["test-pot"]?.heat?.setting==100.0)
        stopHeating()
        // Android can dispatch successive taps between two draw calls.
        fun fastTap(id:String){
            val spot=checkNotNull(menu.spot(id))
            panel.press(spot);panel.release(spot)
        }
        press("heat");press("min")
        fastTap("max");fastTap("apply");settle();press("confirm")
        verify("100 C after quick taps without redraw",hub.data["test-pot"]?.heat?.setting==100.0)
        stopHeating()
        press("heat");press("max")
        fastTap("min");fastTap("apply");settle();press("confirm")
        verify("40 C must not use a previous boiling target",hub.data["test-pot"]?.heat?.setting==40.0)
        val mismatch=hub.data.getValue("test-pot")
        hub.updates.expect(listOf(mismatch.copy(power=false)),Target(heat=100.0))
        hub.updates.observe(mismatch)
        settle()
        verify("live kettle can be stopped while waiting for 100 C","power" in menu.ids && hub.updates.forMenu(mismatch).power==true)
        time+=3_100_000_000L;settle()
        verify("late kettle retains stop but no heat","power" in menu.ids && "heat" !in menu.ids)
        stopHeating()
        hub.updates.clear();settle()
        press("heat");press("min");press("apply");press("confirm")
        outside()
        panel.select(Mode.DEVICES)
        val eye=Pt(1201.0,241.0)
        tap(eye)
        val hidden=panel.plan
        verify("one eye hides group, membership is intact",hidden.devices.first().zone<0 && panel.listRows==start.rows &&
            panel.free==1 && hidden.groups==start.groups)
        snap("devices")
        tap(Pt(1164.0,650.0))
        verify("hidden group still controllable from Devices",host.options.contains("Задать яркость") && panel.plan==hidden)
        val reloaded=Storage.decode(Storage.encode(host.plan!!))!!.link(hub.data.values.reversed())
        verify("saved visibility survives refreshed inventory",hidden==reloaded && reloaded.devices.first().lastZone==1)
        panel.select(Mode.OVERVIEW)
        verify("hidden group excluded from overview",0 !in panel.listRows)
        panel.select(Mode.DEVICES);tap(eye)
        verify("eye restores exact original location",panel.plan==start)
        // Another device may take the vacated position while a lamp is hidden.
        val j=start.devices.indexOfFirst{it.key=="test-light-0"}
        val destination=start.where(start.devices[j])
        val other=start.devices.indexOfFirst{it.key=="test-pot"}
        panel.toggleVisibility(j)
        panel.change(panel.plan.position(other,destination))
        panel.toggleVisibility(j)
        verify("restore into occupied room finds another free space",!panel.plan.conflicts(j) &&
            panel.plan.devices[j].zone==start.devices[j].zone && panel.plan.where(panel.plan.devices[other]).distance(destination)<.001)
        repeat(3){panel.undo()}
        verify("undo restore and collision move",panel.plan==start)
        host.approve=false;tap(Pt(1110.0,596.0))
        verify("hide all cancelled",panel.plan==start)
        host.approve=true;tap(Pt(1110.0,596.0))
        verify("hide all retains every ID",panel.free==start.rows.size && panel.plan.devices.map{it.key}==start.devices.map{it.key})
        panel.select(Mode.OVERVIEW)
        verify("all hidden shows empty overview",panel.listRows.isEmpty())
        tap(Pt(1010.0,510.0))
        verify("empty state opens full list",panel.mode==Mode.DEVICES && panel.listRows==start.rows)
        panel.undo()
        verify("hide all undone in one action",panel.plan==start)
        panel.select(Mode.OVERVIEW)
        val all=start.ungroup(group)
        val mixed=all.grouped(null,"Кухня и спальня",all.devices.map{it.key})!!
        panel.change(mixed)
        pick(mixed.groups.single().anchor)
        verify("mixed group has neutral icon",panel.visual(panel.plan.devices.first()).kind==Kind.OTHER)
        verify("large group paginated",menu.ids.count{it.startsWith("member:")}==6 && "next" in menu.ids)
        press("next")
        verify("all remaining members accessible",menu.ids.count{it.startsWith("member:")}==all.devices.size-6)
        press("center")
        verify("no all-device start on a mixed group","power" !in menu.ids && "heat" !in menu.ids)
        val kettle=hub.data.getValue("test-pot")
        val sensor=hub.data.getValue("test-sensor")
        press("lights")
        verify("mixed group offers dedicated lighting controls",menu.ids.containsAll(controls))
        press("presets");press("preset:1")
        verify("moonlight changes all six lamps only",
            hub.data.values.filter{it.kind==Kind.LIGHT}.all{it.tone.rgb==0xABC8FF} &&
            hub.data["test-pot"]?.power==kettle.power && hub.data["test-pot"]?.heat==kettle.heat &&
            hub.data["test-sensor"]?.data==sensor.data)
        press("power");press("confirm")
        verify("mixed group lighting off preserves kettle state",hub.data.values.filter{it.kind==Kind.LIGHT}.all{it.power==false} &&
            hub.data["test-pot"]?.power==true)
        press("back")
        verify("back from lights returns to mixed actions","lights" in menu.ids && "power" !in menu.ids)
        outside()
        pick(mixed.groups.single().anchor)
        panel.display(null)
        settle()
        verify("switching home dismisses old controls",!menu.open)
    }finally{hub.close()}

    val list=Panel(Plan(devices=List(35){Device("Лампа $it",Kind.LIGHT,-1,.5,.5)}),host){}
    list.clock={time}
    list.select(Mode.DEVICES)
    list.render()
    list.press(Pt(975.0,499.0));time+=32_000_000
    val end=Pt(975.0,406.0)
    list.move(end)
    verify("rows follow the finger before release",abs(list.motion.offset-93.0)<.01)
    list.release(end);time+=32_000_000;list.render()
    verify("momentum after release",list.motion.offset>93 && list.motion.animating)
    val hold=list.motion.offset
    list.press(end);list.release(end);time+=32_000_000;list.render()
    verify("tap stops motion without selection",list.motion.offset==hold && !list.motion.animating && list.device==0)
    list.wheel(-1.0)
    verify("mouse wheel moves partial rows",abs(list.motion.offset-hold+72*.84)<.001)
    list.render()
    val tail=Pt(1239.0,564.0)
    list.press(tail);list.release(tail)
    verify("scroll track reaches last device",list.motion.offset==30*72.0)
    list.wheel(-500.0)
    verify("scroll clamps to first row",list.motion.offset==0.0)
}
