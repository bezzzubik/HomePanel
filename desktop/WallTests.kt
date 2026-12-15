package ru.homepanel.demo

fun wallTests(verify:(String,Boolean)->Unit) {
    val plan=Plan()
    val aligned=plan.wall(5,plan.axes[4].toDouble())
    val upper=aligned.wall(5,plan.axes[4]-45.0)
    val lower=plan.wall(4,plan.axes[5]+45.0)
    verify("align independent walls",aligned.zones[0].r==aligned.zones[1].r && aligned.valid())
    verify("kitchen edge crosses bedroom",upper.zones[0].r==815.0 && upper.zones[1]==plan.zones[1])
    verify("bedroom edge crosses kitchen",lower.zones[1].r==1015.0 && lower.zones[0]==plan.zones[0])
    for(p in listOf(aligned,upper,lower)){
        val seam=p.walls.single{it.axis==8}
        verify("seam spans both right edges",seam.b.x==maxOf(p.zones[0].r,p.zones[1].r) &&
            p.bounds.r==seam.b.x && p.walls.all{it.length>0})
        verify("crossing survives save and template import",Storage.decode(Storage.encode(p))==p &&
            LayoutSpec.demo.copy(axes=p.axes).checkLayout().axes==p.axes)
        verify("doors and devices stay attached",p.gates==plan.gates &&
            p.devices.all{p.zoneAt(p.where(it))==it.zone})
    }
    val left=plan.wall(0,plan.axes[1]+35.0)
    verify("left side also crosses",left.axes[0]>left.axes[1] && left.bounds.x==left.zones[3].x &&
        left.walls.single{it.axis==9}.a.x==left.bounds.x)
    val squeezed=upper.wall(5,-500.0)
    verify("cannot invert an actual room",squeezed.valid() && squeezed.zones[0].w>=190 &&
        squeezed.zones.indices.all{i->squeezed.zones.take(i).none{it.overlaps(squeezed.zones[i])}})
    val extra=plan.copy(extra=listOf(Box(990.0,340.0,150.0,150.0)),rooms=plan.rooms+"Зал",doors=plan.doors+Door())
    verify("extra room still blocks collision",extra.valid() && extra.wall(4,1060.0)==extra)
    val ui=Panel(plan,TestPlatform()){}
    ui.select(Mode.PLAN)
    fun drag(axis:Int,x:Double){
        ui.render()
        val point=ui.plan.walls.single{it.axis==axis}.along(.5)
        val a=ui.cam.screen(point);val b=ui.cam.screen(Pt(x,point.y))
        ui.press(a);ui.move(b);ui.release(b)
    }
    drag(5,860.0);drag(4,930.0)
    verify("can select each side independently after alignment",ui.plan.axes[5]==860 && ui.plan.axes[4]==930)
    ui.undo();verify("undo returns to aligned edges",ui.plan==aligned)
    ui.undo(true);verify("redo crossed edges",ui.plan.axes[4]==930)
}
