package ru.homepanel.demo

fun layoutTests(verify:(String,Boolean)->Unit){
    val p=Plan()
    val host=TestPlatform()
    var auto=p
    val ui=Panel(p,host){auto=it}
    fun drag(a:Pt,b:Pt){
        ui.render();ui.press(a);ui.move(b);ui.release(b)
    }
    fun tap(x:Double,y:Double)=drag(Pt(x,y),Pt(x,y))
    ui.select(Mode.PLAN)
    ui.select(Tool.DOOR)
    val entrance=p.gates[0].opening(p.doors[0])
    val initial=p.swing(0,entrance)
    tap(898.0,410.0)
    val flipped=ui.plan.swing(0,entrance)
    tap(1110.0,410.0)
    val outside=ui.plan.swing(0,entrance)
    verify("hinge and swing are independent",initial.hinge==flipped.closed && flipped.hinge==outside.hinge &&
        outside.open.y<outside.hinge.y && flipped.open.y>flipped.hinge.y && initial.hinge.y==outside.hinge.y)
    repeat(2){tap(952.0,290.0)}
    verify("lower hall door reaches exterior",ui.plan.gates.first().a.y==p.zones[5].b)
    verify("new door flags persist",Storage.decode(Storage.encode(auto))==ui.plan)
    ui.select(Tool.WALL)
    host.inputValue="3,60"
    tap(1130.0,481.0)
    val scale=ui.plan
    verify("wall calibration preserves geometry",scale.dimensions && scale.metersPer100==1.5 &&
        scale.measure(scale.walls.first().length)=="3,6 м" && p.zones==scale.zones)
    host.inputValue="3,72"
    tap(930.0,481.0)
    verify("length input changes the wall but keeps calibration",ui.plan.walls[ui.wallIndex].length==248.0 &&
        ui.plan.metersPer100==1.5 && ui.plan.valid())
    ui.undo()
    for(bad in listOf("0","NaN","-2","Infinity","99999999","абв")){
        host.inputValue=bad;ui.calibrateWall();ui.setScale()
        check(scale==ui.plan)
    }
    tap(1099.0,601.0)
    verify("dimensions can be hidden",!ui.plan.dimensions)
    ui.undo()
    ui.select(Tool.ROOM)
    val c=ui.cam.screen(p.zones.first().center)
    drag(c,c+Pt(50.0,.0))
    val shifted=ui.plan
    verify("original kitchen moves with appliances",shifted.tiles!=null && shifted.zones[0].x>p.zones[0].x &&
        shifted.zones.drop(1)==p.zones.drop(1) && shifted.devices==p.devices &&
        shifted.where(p.devices.first()).x>p.where(p.devices.first()).x && shifted.gates[0].a.x==shifted.zones[0].x)
    verify("collision and out-of-bounds prevented",shifted.moveRoom(0,Pt(-140.0,.0))==null &&
        shifted.moveRoom(0,Pt(3500.0,.0))==null)
    ui.undo();verify("undo returns template axes",ui.plan==scale)
    ui.undo(true)
    tap(890.0,725.0)
    host.inputValue="4,50"
    tap(916.0,407.0)
    verify("typed room width follows scale",ui.plan.zones.first().w==300.0)
    host.approve=false
    tap(1160.0,539.0);tap(900.0,725.0);tap(1015.0,725.0)
    verify("decline delete, overwrite and restore",ui.plan.rooms.size==5 && ui.plan.zones.first().w==300.0)
    host.approve=true
    tap(1160.0,539.0)
    val deleted=ui.plan
    verify("delete original room keeps device list",deleted.rooms.size==4 && deleted.devices.size==p.devices.size &&
        deleted.devices.first().zone== -1 && deleted.devices[2].zone==0 && deleted.doors.size==4)
    tap(1015.0,725.0)
    verify("copy independent of autosave and restorable",auto==shifted && ui.plan==shifted)
    ui.undo();verify("snapshot restore can be undone",ui.plan==deleted)
    val again=Panel(auto,host){}
    again.restoreLayout()
    verify("copy survives panel restart",again.plan==shifted)
    host.copies.values.first()[2]=0
    ui.restoreLayout();verify("corrupt copy leaves plan alone",ui.plan==deleted)
    val from=p.copy(dividers=listOf(Divider(2),Divider(5),Divider(1)),
        devices=p.devices+Device("Скрытый",Kind.SENSOR,-1,.2,.3,lastZone=5))
    val hall=from.moveRoom(2,Pt(900.0,.0))!!
    verify("two-part hall moves as one",listOf(2,5).all{hall.zones[it].x==p.zones[it].x+900} &&
        hall.dividers==from.dividers && hall.gates[2].a.x==hall.zones[2].x &&
        hall.walls.none{!it.vertical && it.a.y==hall.zones[2].b && it.a.x==hall.zones[2].x})
    val gone=hall.removeRoom(2)
    verify("both hall areas removed and hidden locations remapped",gone.zones.size==4 &&
        gone.dividers.single().zone==1 && gone.devices.last().lastZone== -1 && gone.valid())
    val seam=shifted.walls.first{it.axis==12+4+3}
    val adjusted=shifted.wall(seam.axis,seam.position+10)
    verify("shared edges still follow a wall after moving a room",adjusted.zones[1].x==610.0 &&
        adjusted.zones[5].r==610.0 && adjusted.zones[0]==shifted.zones[0] && adjusted.valid())
    val tiny=p.resizeRoom(0,40.0,60.0)!!
    verify("small rooms refuse oversized icons without crashing",tiny.valid() && tiny.add(Kind.LIGHT,0)==null)
    val precise=shifted.setWallLength(shifted.walls.first(),5.19)!!
    verify("free wall can be resized outside the drag grid",precise.first.walls[precise.second].length==346.0 &&
        precise.first.metersPer100==1.5 && precise.first.valid())
    var free=from.addRoom("Кабинет")!!
    while(free.rooms.isNotEmpty()){
        free=free.removeRoom(0)
        check(free.valid() && Storage.decode(Storage.encode(free))==free)
        ui.change(free)
        for(tool in Tool.values()){ ui.select(tool);ui.render() }
    }
    verify("empty plan and new first room",free.zones.isEmpty() && free.devices.all{it.zone<0} &&
        free.addRoom("Новая")!!.let{it.valid() && it.rooms.size==1 && it.seat(0,0)!=null})
    val random=kotlin.random.Random(1823)
    var sample=from
    repeat(750){step->
        if(sample.rooms.isEmpty())sample=sample.addRoom("Холл")!!
        val r=random.nextInt(sample.rooms.size)
        val wall=sample.walls.random(random)
        val door=sample.doors[r]
        sample=when(random.nextInt(8)){
            0->sample.removeRoom(r)
            1->sample.addRoom("Новая")?:sample
            2->sample.moveRoom(r,Pt(random.nextDouble(-250.0,250.0),random.nextDouble(-250.0,250.0)))?:sample
            3->sample.resizeRoom(r,random.nextDouble(40.0,450.0),random.nextDouble(40.0,450.0))?:sample
            4->sample.wall(wall.axis,wall.position+random.nextInt(-25,26))
            5->sample.setWallLength(wall,random.nextDouble(.4,4.0))?.first?:sample
            6->sample.door(r,door.copy(side=random.nextInt(4),moved=true,outward=!door.outward))
            else->sample.copy(dimensions=true)
        }
        check(sample.valid() && Storage.decode(Storage.encode(sample))==sample)
        check(sample.gates.all{it.length>18} && sample.walls.all{it.length>0})
        if(step%50==0){ui.change(sample);ui.render()}
    }
    verify("750 mixed edits and save cycles",sample.valid())
    val practice=Panel(p,host){}
    val hub=Hub(practice,host)
    hub.openPractice()
    val group=practice.plan.groups.single()
    practice.saveLayout()
    practice.change(practice.plan.removeRoom(0))
    practice.restoreLayout()
    verify("per-home backup keeps group and actual inventory",host.copies.size==2 &&
        practice.plan.groups.single()==group && practice.plan.devices.map{it.key}.toSet()==hub.data.keys)
    hub.close()
}
