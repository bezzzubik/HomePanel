package ru.homepanel.demo

import kotlin.math.*

interface Actions {
    fun readSnapshot(key:String):ByteArray?=null
    fun writeSnapshot(key:String,bytes:ByteArray):Boolean=false
    fun settings(){notice("Настройки панели доступны на Android")}
    fun input(title:String,current:String,done:(String)->Unit)
    fun confirm(message:String,ok:()->Unit)
    fun notice(message:String)
    fun menu(title:String,body:String,options:List<String>,done:(Int)->Unit){notice(body)}
}

enum class Mode { OVERVIEW, DEVICES, PLAN }
enum class Tool { WALL, DOOR, ROOM, DIVIDER }
data class Hit(val box:Box,val action:()->Unit)
private enum class Drag { BUTTON, PAN, DEVICE, WALL, DOOR, TAP, LIST, ORBIT, ROOM, RESIZE, DIVIDER }

class Panel(initial:Plan, val actions:Actions, save:(Plan)->Unit) {
    private val demo=History(initial,save)
    var history=demo
        private set
    var cloud:Hub?=null
    val live get()=history!==demo
    val template get()=demo.plan.copy(devices=emptyList())
    var divider=0
    var snapDevices=false
    val free get()=plan.rows.count{plan.devices[it].zone==-1}
    val interacting get()=drag!=null
    fun yandex(){cloud?.menu()?:actions.notice("Подключение недоступно")}
    fun remote(d:Device):Thing?=if(live)cloud?.data?.get(d.key) else null
    fun stateOf(d:Device):ChangeState{
        val updates=cloud?.updates?:return ChangeState.READY
        if(!live)return ChangeState.READY
        return plan.group(d.key)?.let{updates.state(it.ids)}?:updates.state(d.key)
    }
    val repaintAfter get()=if(radial.previewing)minOf(100L,cloud?.updates?.repaintAfter?:100L)
        else cloud?.updates?.repaintAfter
    fun visual(d:Device):Device {
        plan.group(d.key)?.let{g->
            val items=g.ids.mapNotNull{cloud?.data?.get(it)}
            return d.copy(kind=if(items.any{it.kind!=d.kind})Kind.OTHER else d.kind,
                on=items.any{it.power==true && it.online==true},online=items.any{it.online==true})
        }
        val t=remote(d)?:return d
        return d.copy(on=t.power==true || t.motion==true,online=t.online!=false && t.error.isBlank())
    }
    fun display(next:Plan?,save:(Plan)->Unit={}) {
        cancel();history=if(next==null)demo else History(next,save)
        clearSelection()
        cam.align(plan);cam.reset();select(Mode.OVERVIEW)
    }
    private fun clearSelection(){room=0;door=0;wallIndex=0;divider=0;device=0;motion.reset();newRoom=0}
    fun roomText(d:Device)=if(d.zone<0)"Не на плане" else plan.rooms[plan.room(d.zone)]
    fun placement(){
        if(plan.rooms.isEmpty()){actions.notice("Добавьте комнату в планировке");return}
        val i=deviceIndex
        val d=plan.devices.getOrNull(i)?:return
        val items=plan.rooms+if(d.zone>=0)listOf("Снять с плана") else emptyList()
        actions.menu("Расположение",plan.title(d),items){j->
            if(plan.devices.getOrNull(i)!=d)return@menu
            if(j==plan.rooms.size)toggleVisibility(i)
            else {
                val next=plan.seat(i,plan.zone(j))
                if(next!=null){change(next);cam.reset()}else actions.notice("Нет места. Увеличьте комнату или переместите другой значок.")
            }
        }
    }
    fun unplaced(){
        val indices=plan.rows.filter{plan.devices[it].zone<0}
        if(indices.isEmpty()){actions.notice("Все устройства размещены");return}
        actions.menu("Не на плане","Выберите устройство",indices.map{plan.title(plan.devices[it])}){n->
            device=indices[n];showRow();placement()
        }
    }
    fun addRoom(){
        actions.input("Новая комната","Комната "+(plan.rooms.size+1)){name->
            val next=plan.addRoom(name)
            if(next==null)actions.notice("Недостаточно места для комнаты")
            else {change(next);room=next.rooms.lastIndex;cam.reset()}
        }
    }
    fun removeRoom(){
        val i=room
        val p=plan
        if(i !in p.rooms.indices)return
        actions.confirm("Убрать комнату «"+plan.rooms[i]+"» и её перегородки? Приборы останутся в списке."){
            if(plan===p){change(p.removeRoom(i));room=0;cam.reset()}
        }
    }
    fun addDivider(){
        if(plan.rooms.isEmpty()){actions.notice("Сначала добавьте комнату");return}
        if(plan.dividers.size>=64){actions.notice("На схеме уже 64 перегородки");return}
        val zones=plan.zones.indices.toList()
        actions.menu("Новая перегородка","Выберите комнату",zones.map{
            plan.rooms[plan.room(it)]+when(plan.origin(it)){2->" · верх";5->" · низ";else->""}
        }){z->
            val n=plan.dividers.count{it.zone==z}
            change(plan.copy(dividers=plan.dividers+Divider(z,v=.30+(n%4)*.14)))
            divider=plan.dividers.lastIndex
        }
    }
    fun changeDivider(op:(Divider)->Divider) {
        val d=plan.dividers.getOrNull(divider)?:return
        change(plan.copy(dividers=plan.dividers.with(divider,op(d).fit())))
    }
    fun removeDivider(){change(plan.copy(dividers=plan.dividers.filterIndexed{i,_->i!=divider}))}
    private var draft:Plan?=null
    val plan get()=draft?:history.plan
    val cam=Camera().also{it.align(initial)}
    var mode=Mode.OVERVIEW
        private set
    var tool=Tool.WALL
        private set
    var wallIndex=0
    var door=0
    var room=0
    var device=0
    val motion=ListMotion()
    val radial=Radial(this)
    var clock:()->Long=System::nanoTime
    val needsFrame get()=motion.animating || radial.animating
    val listRows get()=if(mode==Mode.DEVICES)plan.rows else plan.rows.filter{plan.devices[it].zone>=0}
    val step get()=if(mode==Mode.DEVICES)72.0 else 70.0
    val viewport get()=Box(823.0,205.0,425.0,if(mode==Mode.DEVICES)360.0 else 462.0)
    private fun bounds(){motion.size(listRows.size*step,viewport.h)}
    fun wheel(units:Double){
        if(radial.open || adding || mode==Mode.PLAN)return
        bounds();motion.wheel(units*step*.84)
    }
    fun toggleVisibility(i:Int) {
        val d=plan.devices.getOrNull(i)?:return
        device=i
        if(d.zone>=0){
            change(plan.copy(devices=plan.devices.with(i,d.copy(zone=-1,lastZone=d.zone))))
            return
        }
        if(d.lastZone in plan.zones.indices){
            val restored=plan.copy(devices=plan.devices.with(i,d.copy(zone=d.lastZone,lastZone=-1)))
            if(!restored.conflicts(i)){change(restored);return}
            val next=plan.seat(i,d.lastZone)
            if(next!=null){change(next);return}
        }
        placement()
    }
    fun hideAll(){
        val scope=history
        actions.confirm("Скрыть все значки на плане? Вернуть их можно в разделе «Устройства»."){
            if(scope===history)change(plan.copy(devices=plan.devices.map{d->
                if(d.zone<0)d else d.copy(zone=-1,lastZone=d.zone)
            }))
        }
    }
    fun pickOnMap(i:Int) {
        device=i;showRow()
        val d=plan.devices.getOrNull(i)?:return
        if(d.zone>=0)radial.show(i)
    }
    var adding=false
    var newKind=Kind.LIGHT
    var newRoom=0
    val hits=mutableListOf<Hit>()
    val deviceIndex get()=device.coerceIn(0,plan.devices.lastIndex.coerceAtLeast(0))
    val count get()=when(tool){Tool.WALL->plan.walls.size;Tool.DOOR->plan.doors.size;Tool.ROOM->plan.rooms.size;Tool.DIVIDER->plan.dividers.size.coerceAtLeast(1)}
    val index get()=when(tool){Tool.WALL->wallIndex;Tool.DOOR->door;Tool.ROOM->room;Tool.DIVIDER->divider}
    private var drag:Drag?=null
    private var button:Hit?=null
    private var down=Pt(0.0,0.0)
    private var pan0=down
    private var moved=false
    private var tap:(()->Unit)?=null
    private var dropAllowed=true
    var ghost:Pt?=null
        private set
    var blockedRoom:Box?=null
        private set

    fun draw(g:Paintboard) {
        hits.clear()
        if(mode!=Mode.PLAN && !adding){bounds();motion.frame(clock())}
        if(draft==null) cam.align(plan)
        g.rect(Box(0.0,0.0,1280.0,800.0),0.0,PAPER)
        drawMap(g)
        drawControls(g)
        radial.draw(g)
    }
    fun hit(b:Box,act:()->Unit){hits.add(Hit(b,act))}
    fun choose(i:Int){
        when(tool){Tool.WALL->wallIndex=i;Tool.DOOR->door=i;Tool.ROOM->room=i;Tool.DIVIDER->divider=i}
    }
    private fun cameraMode(){
        cam.editingRooms=mode==Mode.PLAN && tool==Tool.ROOM
        if(!cam.editingRooms && cam.zoom<1.0)cam.reset()
    }
    fun select(m:Mode) {cancel();radial.close();motion.reset();mode=m;adding=false;cameraMode();showRow()}
    fun select(t:Tool){cancel();tool=t;cameraMode();showRow()}
    fun back():Boolean {
        if(radial.open){radial.back();return true}
        if(adding){adding=false;return true}
        if(mode!=Mode.OVERVIEW){select(Mode.OVERVIEW);return true}
        if(cam.zoom>1.0){cam.reset();return true}
        return false
    }
    fun showRow(){
        wallIndex=wallIndex.coerceIn(0,plan.walls.lastIndex.coerceAtLeast(0))
        door=door.coerceIn(0,plan.doors.lastIndex.coerceAtLeast(0))
        room=room.coerceIn(0,plan.rooms.lastIndex.coerceAtLeast(0))
        divider=divider.coerceIn(0,plan.dividers.lastIndex.coerceAtLeast(0))
        newRoom=newRoom.coerceIn(0,plan.rooms.lastIndex.coerceAtLeast(0))
        val rows=listRows
        device=if(deviceIndex in rows)deviceIndex else rows.firstOrNull()?:0
        val pos=rows.indexOf(device).coerceAtLeast(0)
        bounds();motion.reveal(pos*step,step)
    }
    fun change(p:Plan) {
        history.commit(p);cam.align(p);showRow()
    }
    fun undo(redo:Boolean=false) {
        cancel()
        if(redo) history.redo() else history.undo()
        cam.align(plan);showRow()
    }
    fun renameRoom() {
        val i=room
        actions.input("Название комнаты",plan.rooms[i]){ name ->
            if(name.isNotBlank()) change(plan.copy(rooms=plan.rooms.with(i,name.trim().take(24))))
        }
    }
    fun renameDevice(){
        val i=deviceIndex;val d=plan.devices.getOrNull(i)?:return
        plan.group(d.key)?.let{cloud?.editGroup(it);return}
        actions.input(if(live)"Имя на плане" else "Название устройства",d.title) { name->
            val title=name.trim().take(32)
            if(plan.devices.getOrNull(i)==d && (title.isNotEmpty() || live))
                change(plan.copy(devices=plan.devices.with(i,if(live)d.copy(alias=title) else d.copy(name=title))))
        }
    }
    fun deleteDevice() {
        if(live){placement();return}
        val i=deviceIndex;val d=plan.devices.getOrNull(i)?:return
        actions.confirm("Убрать «"+d.name+"» с плана?") {
            change(plan.copy(devices=plan.devices.filterIndexed { k,_->k!=i }))
        }
    }
    fun resetPlan(){
        actions.confirm("Вернуть исходную схему? Дополнительные комнаты и перегородки исчезнут. Устройства из этих комнат останутся в списке."){
            change(Plan(groups=plan.groups,devices=plan.devices.map{
                it.copy(zone=plan.origin(it.zone),lastZone=plan.origin(it.lastZone))
            }));cam.reset()
        }
    }
    fun addDevice() {
        if(live){unplaced();return}
        if(plan.devices.size>=40){actions.notice("На плане уже 40 устройств");return}
        val p=plan.add(newKind,plan.zone(newRoom))
        if(p==null){actions.notice("В этой комнате мало места. Выберите другую.");return}
        device=p.devices.lastIndex;adding=false;change(p)
    }
    fun toggle(i:Int) {
        val d=plan.devices[i]
        device=i; showRow()
        if(live){
            val group=plan.group(d.key)
            if(group==null)cloud?.detail(d.key) else cloud?.groupCard(group)
            return
        }
        when {
            !d.online -> actions.notice("Устройство вне сети")
            d.kind==Kind.MOTION -> actions.notice("Движения нет · деморежим")
            d.kind==Kind.SENSOR || d.kind==Kind.OTHER -> actions.notice("Демонстрационное устройство")
            else -> change(plan.copy(devices=plan.devices.with(i,d.copy(on=!d.on))))
        }
    }
    fun switchAllOff() {
        if(live)return
        change(plan.copy(devices=plan.devices.map { if(it.online && it.kind==Kind.LIGHT) it.copy(on=false) else it }))
    }
    private fun changeWall(next:Plan){
        val axis=history.plan.walls[wallIndex].axis
        if(axis>=12)wallIndex=next.walls.indexOfFirst{it.axis==axis}.coerceAtLeast(0)
        change(next)
    }
    fun nudge(n:Int) {
        if(tool==Tool.WALL)plan.walls.getOrNull(wallIndex)?.let{changeWall(plan.wall(it.axis,it.position+n*5.0))}
        if(tool==Tool.DOOR && plan.doors.isNotEmpty()) {val d=plan.doors[door];change(plan.door(door,d.copy(offset=d.offset+.05*n)))}
    }
    fun width(n:Int) {
        val d=plan.doors[door];change(plan.door(door,d.copy(width=d.width+5*n)))
    }
    fun hideDoor(){
        val d=plan.doors[door];change(plan.door(door,d.copy(visible=!d.visible)))
    }
    fun zoom(p:Pt,factor:Double) {if(radial.open)return;cancel();if(cam.map.contains(p))cam.magnify(p,factor)}
    fun cancel(){if(drag==Drag.ORBIT)radial.cancelGesture();if(drag==Drag.LIST)motion.stop();draft=null;button=null;drag=null;tap=null;ghost=null;blockedRoom=null;dropAllowed=true;moved=false}
    fun press(p:Pt) {
        cancel();down=p;pan0=cam.pan
        val stop=cloud?.playing!=null && effectStopButton.contains(p)
        if(radial.open && !stop){drag=Drag.ORBIT;radial.down(p);return}
        val coasting=motion.animating
        motion.stop()
        val b=hits.lastOrNull{it.box.contains(p)}
        if(mode!=Mode.PLAN && !adding && viewport.contains(p)){
            bounds()
            val thumb=motion.canScroll && p.x>=1230
            drag=Drag.LIST;button=if(thumb || coasting)null else b
            motion.begin(p.y-viewport.y,thumb,clock());return
        }
        if(b!=null){drag=Drag.BUTTON;button=b;return}
        if(!cam.map.contains(p)) {
            return
        }
        val model=plan
        val q=cam.world(p)
        val z=model.zoneAt(q)
        drag=Drag.PAN
        if(adding) {
            if(z>=0){newRoom=model.room(z);drag=Drag.TAP}
            return
        }
        if(mode!=Mode.PLAN) {
            val i=model.rows.filter{model.devices[it].zone>=0}.minByOrNull{cam.screen(model.where(model.devices[it])).distance(p)}
            if(i!=null && cam.screen(model.where(model.devices[i])).distance(p)<=30.0) {
                if(mode==Mode.DEVICES){device=i;showRow();drag=Drag.DEVICE}
                else {drag=Drag.TAP;tap={pickOnMap(i)}}
            }
            return
        }
        if(model.rooms.isEmpty())return
        val walls=model.walls
        when(tool) {
            Tool.WALL -> {
                val i=walls.indices.minByOrNull{walls[it].distance(q)}?:return
                if(walls[i].distance(q)*cam.scale<23) {wallIndex=i;drag=Drag.WALL}
            }
            Tool.DOOR -> {
                val gates=model.gates
                val i=model.doors.indices.minByOrNull{gates[it].opening(model.doors[it]).distance(q)}!!
                if(gates[i].opening(model.doors[i]).distance(q)*cam.scale<26){
                    door=i;drag=Drag.DOOR
                }
            }
            Tool.ROOM -> {
                val box=model.roomBounds(room)
                if(cam.screen(box.at(1.0,1.0)).distance(p)<24.0)drag=Drag.RESIZE
                else if(z>=0){room=model.room(z);drag=Drag.ROOM}
            }
            Tool.DIVIDER -> {
                val i=model.dividers.indices.minByOrNull{j->val d=model.dividers[j];d.segment(model.zones[d.zone]).distance(q)}
                if(i!=null){
                    val d=model.dividers[i]
                    if(d.segment(model.zones[d.zone]).distance(q)*cam.scale<25){divider=i;drag=Drag.DIVIDER}
                }
            }
        }
    }
    fun move(p:Pt){
        if(drag==Drag.ORBIT){radial.move(p);return}
        if(drag==null || (!moved && p.distance(down)<4.0))return
        if(drag==Drag.LIST){
            moved=true;motion.drag(p.y-viewport.y,clock());return
        }
        moved=true
        val from=history.plan
        val delta=cam.world(p)-cam.world(down)
        when(drag) {
            Drag.PAN -> cam.shift(pan0+(p-down))
            Drag.DEVICE -> {
                val point=from.where(from.devices[device])+delta
                val target=if(snapDevices)Pt(round(point.x/20)*20,round(point.y/20)*20)else point
                val next=from.position(device,target)
                dropAllowed=cam.map.contains(p) && from.zoneAt(target)>=0 && !next.conflicts(device)
                ghost=if(dropAllowed)null else cam.screen(target)
                draft=if(dropAllowed)next else from
            }
            Drag.WALL -> {
                val edge=from.walls[wallIndex]
                val d=if(edge.vertical)delta.x else delta.y
                draft=from.wall(edge.axis,edge.position+d)
            }
            Drag.ROOM,Drag.RESIZE -> {
                val b=from.roomBounds(room)
                val next=if(drag==Drag.RESIZE)from.resizeRoom(room,snap(b.w+delta.x),snap(b.h+delta.y))
                    else from.moveRoom(room,delta)
                dropAllowed=next!=null
                ghost=if(dropAllowed)null else p
                blockedRoom=if(dropAllowed)null else if(drag==Drag.RESIZE)
                    b.copy(w=(b.w+delta.x).coerceAtLeast(1.0),h=(b.h+delta.y).coerceAtLeast(1.0))
                else b.copy(x=b.x+delta.x,y=b.y+delta.y)
                draft=next?:from
            }
            Drag.DIVIDER -> {
                val d=from.dividers[divider];val b=from.zones[d.zone]
                val next=d.copy(u=d.u+delta.x/b.w,v=d.v+delta.y/b.h).fit()
                draft=from.copy(dividers=from.dividers.with(divider,next))
            }
            Drag.DOOR -> {
                val middle=from.gates[door].opening(from.doors[door]).along(.5)
                if(from.doors[door].visible)draft=from.slide(door,middle+delta)
            }
            else -> Unit
        }
    }
    fun release(p:Pt) {
        val kind=drag?:return
        if(kind==Drag.ORBIT){drag=null;cancel();radial.up(p);return}
        move(p)
        if(kind==Drag.LIST){
            val act=button?.takeIf{!moved && it.box.contains(p) && viewport.contains(p)}?.action
            motion.release(clock());drag=null;cancel()
            act?.invoke()
            return
        }
        val next=draft;val valid=dropAllowed
        val onClick=if(!moved || p.distance(down)<10) button?.takeIf{it.box.contains(p)}?.action?:tap else null
        cancel()
        when {
            !valid -> actions.notice(if(kind==Drag.DEVICE)"Выберите свободное место внутри комнаты"
                else "Комната выходит за границы или пересекает соседнюю")
            next!=null && kind==Drag.WALL -> changeWall(next)
            next!=null -> change(next)
            else -> onClick?.invoke()
        }
    }
}
