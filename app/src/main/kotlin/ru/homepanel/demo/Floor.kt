package ru.homepanel.demo

import kotlin.math.*

private val fills = listOf(0xFAEED6,0xE2E8F4,0xF5F0E7,0xDCEEEB,0xDCEEEB)
private const val WALL=0x304547
private const val BOARD=0xFCFCFA
private val backgroundDots=FloatArray(30*25*2){i->
    if(i%2==0)46f+(i/2/25)*25 else 125f+((i/2)%25)*26
}

fun Panel.drawMap(g:Paintboard) = with(g) {
    val area=cam.map
    val p=plan
    border(area,26.0,BOARD)
    clip(area.pad(4.0))
    val k=cam.scale
    val geometry=mode==Mode.PLAN
    val editingWalls=geometry && tool==Tool.WALL
    val editingDoors=geometry && tool==Tool.DOOR
    val editingRoom=geometry && tool==Tool.ROOM
    val editingDivider=geometry && tool==Tool.DIVIDER
    dots(backgroundDots,if(geometry) 1.15 else .9,if(geometry) 0xD7E1DB else 0xE4E9E4)
    val zones=p.zones
    val wallWidth=(10.5*k).coerceIn(5.5,15.0)
    for(z in zones) {
        val b=cam.screen(z)
        rect(Box(b.x-2,b.y+2,b.w+5,b.h+7),5.0,0xE7EBE5)
    }
    fun style(room:Int)=when(val z=p.origin(p.zone(room))){-1->5;else->z}
    for((i,zone) in zones.withIndex()){
        val b=cam.screen(zone)
        val r=p.room(i)
        val highlight=editingRoom && room==r || adding && newRoom==r
        val fill=if(highlight) 0xBAE6D2 else fills.getOrNull(style(r))?:0xE2EFE7
        rect(b.pad(-.5),0.0,fill)
        if(mode==Mode.DEVICES && snapDevices){
            var x=kotlin.math.ceil(zone.x/20)*20
            while(x<zone.r){
                var y=kotlin.math.ceil(zone.y/20)*20
                while(y<zone.b){circle(cam.screen(Pt(x,y)),1.0,0xABBAB5);y+=20}
                x+=20
            }
        }else if(style(r) in 3..4){
            val tile=30*k
            for(a in 1 until (b.w/tile).toInt()+1)
                line(Pt(b.x+a*tile,b.y),Pt(b.x+a*tile,b.b),0xCFDFDB,1.0)
            for(a in 1 until (b.h/tile).toInt()+1)
                line(Pt(b.x,b.y+a*tile),Pt(b.r,b.y+a*tile),0xCFDFDB,1.0)
        }
    }
    val walls=p.walls
    val gates=p.gates
    val projections=walls.map { Segment(cam.screen(it.a),cam.screen(it.b),it.axis) }
    val focus=projections.getOrNull(wallIndex)
    for(s in projections)line(s.a,s.b,WALL,wallWidth)
    if(editingWalls && focus!=null)line(focus.a,focus.b,GREEN,wallWidth)
    // Cut all openings after drawing both sides of any shared walls.
    for((i,d) in p.doors.withIndex()){
        if(!d.visible)continue
        val opening=gates[i].opening(d)
        val a=cam.screen(opening.a);val b=cam.screen(opening.b)
        val owner=p.doorRoom(i)
        val fill=if(editingRoom && room==owner)0xBAE6D2 else fills.getOrNull(style(owner))?:0xE2EFE7
        line(a,b,fill,wallWidth+1.5)
        val swing=p.swing(i,opening)
        val hinge=cam.screen(swing.hinge)
        val v=cam.screen(swing.closed)-hinge
        val u=cam.screen(swing.open)-hinge
        var last=hinge+v
        for(j in 1..16){
            val angle=PI*.5*j/16
            val next=hinge+v*cos(angle)+u*sin(angle)
            line(last,next,0x99ACA4,1.4);last=next
        }
        line(hinge,last,0x79968F,2.4)
        if(editingDoors)line(a,b,if(door==i)GREEN else 0x76AB98,6.0)
        if(p.entry(i) && p.doorSide(i,opening)==0 && !editingWalls){
            val top=cam.screen(opening.along(.5))
            text("ВХОД",top-Pt(0.0,39.0),14.0,GREEN,true,.5)
            icon("down",top-Pt(0.0,20.0),22.0,GREEN,2.6)
        }
    }
    for((i,d) in p.dividers.withIndex()){
        val seg=d.segment(zones[d.zone])
        val c=if(editingDivider && i==divider)GREEN else WALL
        val w=wallWidth*.72
        if(d.gap){
            line(cam.screen(seg.a),cam.screen(seg.along(.35)),c,w)
            line(cam.screen(seg.along(.65)),cam.screen(seg.b),c,w)
        }else line(cam.screen(seg.a),cam.screen(seg.b),c,w)
    }
    val hidden=p.hiddenLamps
    val absent=Pt(-10000.0,-10000.0)
    val points=p.devices.map{if(it.zone<0 || it.key in hidden)absent else cam.screen(zones[it.zone].at(it.u,it.v))}
    val visible=points.indices.filter{points[it]!==absent}
    // Reserve room for sensor badges before choosing positions for room names.
    val badges=mutableMapOf<Int,Pair<Box,String>>()
    if(mode==Mode.OVERVIEW && live){
        val now=System.currentTimeMillis()
        for((i,d) in p.devices.withIndex()){
            if(d.zone<0 || d.key in hidden)continue
            if(p.group(d.key)!=null)continue
            val t=remote(d)?:continue
            if(t.kind !in listOf(Kind.SENSOR,Kind.KETTLE,Kind.MOTION))continue
            val label=if(t.fresh(now))t.summary else "—"
            val w=(width(label,13.0,true)+16).coerceAtMost(103.0)
            val zone=cam.screen(zones[d.zone])
            val box=listOf(35.0,-35.0).map{dy->Box(points[i].x-w/2,points[i].y+dy-10.5,w,21.0)}.firstOrNull{r->
                zone.contains(r.center) && visible.none{j->i!=j && points[j].distance(r.near(points[j]))<24} &&
                    badges.values.none{(b,_)->abs(b.cx-r.cx)<(b.w+r.w)/2+2 && abs(b.cy-r.cy)<24}
            }
            if(box!=null)badges[i]=box to label
        }
    }
    val occupied=mutableListOf<Box>()
    for(i in p.rooms.indices){
        val b=cam.screen(zones[p.labelZone(i)])
        val font=(if(style(i)>=3)16.0 else 20.0)*sqrt(k/.7).coerceIn(.84,1.25)
        val label=p.rooms[i]
        val maxW=(b.w-19).coerceAtLeast(8.0)
        if(b.w<30 || b.h<font+12)continue
        val width=min(maxW,width(label,font,true))
        val anchors=listOf(cam.screen(p.label(i)),b.center,b.at(.5,.23),b.at(.5,.77),b.at(.3,.5),b.at(.7,.5),b.at(.5,.39),b.at(.28,.22),b.at(.72,.22),b.at(.72,.8),b.at(.28,.8))
        val candidates=anchors.map{Pt(it.x.coerceIn(b.x+width/2+6,b.r-width/2-6),it.y.coerceIn(b.y+font/2+5,b.b-font/2-5))}
        val center=candidates.firstOrNull{ a ->
            p.dividers.none{d->val s=d.segment(zones[d.zone]);s.distance(cam.world(a))*k<(if(d.vertical)width/2+8 else font/2+10)} &&
                badges.values.none{(r,_)->abs(a.y-r.cy)<(font+r.h)/2+4 && abs(a.x-r.cx)<(width+r.w)/2+3} &&
                (geometry || visible.none{j->abs(points[j].y-a.y)<(font/2+26) && abs(points[j].x-a.x)<width/2+25})
        } ?: if(style(i)>=3 && !geometry) b.at(if(points.any{b.contains(it)&&it.x<b.cx}).73 else .29,.5) else continue
        val available=if(style(i)>=3 && !geometry && points.any{ b.contains(it) }) min(maxW,b.w*.50) else maxW
        fitted(label,center,available,font,if(editingRoom && room==i)GREEN else 0x415853,true,.5)
        if(geometry)occupied+=Box(center.x-width/2,center.y-font/2,width,font)
    }
    if(geometry && p.dimensions){
        val controls=if(editingWalls)projections.map{it.along(.5)}
            else if(editingDoors)gates.mapIndexed{i,s->cam.screen(s.opening(p.doors[i]).along(.5))}
            else emptyList()
        occupied+=controls.map{Box(it.x-21,it.y-21,42.0,42.0)}
        occupied+=Box(42.0,116.0,54.0,158.0)
        occupied+=Box(657.0,696.0,118.0,60.0)
        val segments=projections.indices.sortedByDescending{editingWalls && it==wallIndex}
        val drawn=mutableSetOf<Pair<Pt,Pt>>()
        for(i in segments){
            val s=projections[i]
            val active=editingWalls && i==wallIndex
            if(!drawn.add(s.a to s.b))continue
            val label=p.measure(walls[i].length)
            val w=width(label,14.0,true)+14
            if(!active && s.length<(if(s.vertical)45.0 else w+12))continue
            val c=s.along(.5)
            val offset=if(s.vertical)Pt(w/2+25,.0) else Pt(.0,35.0)
            val box=listOf(c-offset,c+offset,s.along(.25)-offset,s.along(.75)+offset).map{
                Box(it.x-w/2,it.y-11,w,22.0)
            }.firstOrNull{r->area.pad(6.0).contains(Pt(r.x,r.y)) && area.pad(6.0).contains(Pt(r.r,r.b)) &&
                occupied.none{it.overlaps(r.pad(-2.0))}}?:continue
            occupied+=box
            border(box,8.0,if(active)GREEN else WHITE,if(active)GREEN else 0xCADBD1)
            text(label,box.center,14.0,if(active)WHITE else GREEN,true,.5)
        }
    }
    if(editingDivider){
        for((i,d) in p.dividers.withIndex()){
            val c=cam.screen(d.segment(zones[d.zone]).along(.5))
            circle(c,17.0,WHITE);circle(c,15.0,if(i==divider)GREEN else GRAY);icon("move",c,18.0,WHITE)
        }
    }else if(editingRoom && room in p.rooms.indices){
        val box=cam.screen(p.roomBounds(room))
        val c=box.at(1.0,1.0)
        circle(c,19.0,WHITE);circle(c,17.0,GREEN);icon("fit",c,19.0,WHITE)
        blockedRoom?.let{
            val target=cam.screen(it)
            rect(target,3.0,0x24B43829)
            for(side in listOf(.0,1.0)){
                line(target.at(side,.0),target.at(side,1.0),RED,2.0)
                line(target.at(.0,side),target.at(1.0,side),RED,2.0)
            }
        }
        ghost?.let{circle(it,21.0,RED);icon("close",it,24.0,WHITE)}
    }else if(editingWalls) {
        val handles=mutableListOf<Pt>()
        for((i,s) in projections.withIndex().sortedByDescending{it.index==wallIndex}){
            val c=s.along(.5)
            if(handles.any{it.distance(c)<35})continue
            handles+=c
            val v=s.vertical
            val active=i==wallIndex
            val handle=Box(c.x-if(v) 12.0 else 21.0,c.y-if(v)21.0 else 12.0,if(v)24.0 else 42.0,if(v)42.0 else 24.0)
            border(handle,11.0,if(active) GREEN else WHITE,if(active)WHITE else 0xB9CCC0,1.8)
            val tint=if(active)WHITE else GREEN
            for(d in listOf(-2.0,2.0)){
                val shift=if(v) Pt(d,0.0) else Pt(0.0,d)
                val dir=if(v) Pt(0.0,7.0) else Pt(7.0,0.0)
                line(c+shift-dir,c+shift+dir,tint,1.7)
            }
        }
    } else if(editingDoors) {
        p.doors.forEachIndexed{i,d->
            val c=cam.screen(gates[i].opening(d).along(.5))
            val active=door==i
            circle(c,18.0,if(active) WHITE else 0xA7BEB3)
            circle(c,16.0,if(active)GREEN else WHITE)
            icon(if(d.visible)"move" else "plus",c,19.0,if(active)WHITE else GREEN)
        }
    } else if(!geometry) {
        for((i,d) in p.devices.withIndex()){
            if(d.zone<0 || d.key in hidden)continue
            val waiting=stateOf(d)==ChangeState.WAITING
            deviceBadge(visual(d),points[i],21.5,mode==Mode.DEVICES && device==i && !adding,true,waiting)
            val group=p.group(d.key)
            if(group!=null){
                val q=points[i]+Pt(17.0,-17.0)
                val count=group.ids.size.toString()
                val w=max(23.0,width(count,13.0,true)+10)
                rect(Box(q.x-w/2-2,q.y-13.5,w+4,27.0),13.5,WHITE)
                rect(Box(q.x-w/2,q.y-11.5,w,23.0),11.5,GREEN)
                text(count,q,13.0,WHITE,true,.5)
            }else if(!waiting && d.kind==Kind.LIGHT && mode==Mode.OVERVIEW){
                val lamp=remote(d)
                val rgb=lamp?.tone?.rgb
                if(rgb!=null && lamp.power==true && lamp.online==true){
                    val q=points[i]+Pt(16.0,-15.0)
                    circle(q,8.0,WHITE);circle(q,6.0,rgb)
                }
            }
            badges[i]?.let{(box,label)->
                rect(box,9.0,WHITE)
                fitted(label,box.center,box.w-8,13.0,INK,true,.5)
            }
        }
        ghost?.let{circle(it,22.0,RED);icon("close",it,24.0,WHITE)}
    }
    restore()

    val group=Box(44.0,119.0,50.0,148.0)
    border(group,17.0,WHITE)
    for((i,name) in listOf("plus","minus","fit").withIndex()){
        val b=Box(group.x,group.y+i*49,50.0,49.0)
        if(i>0) line(Pt(b.x+12,b.y),Pt(b.r-12,b.y),FAINT,1.0)
        icon(name,b.center,23.0,if((i==1 && cam.zoom<=(if(cam.editingRooms).45 else 1.0))||(i==0 && cam.zoom>=3.8))0xAEBBB3 else INK)
        hit(b){when(i){0->cam.magnify(area.center,1.23);1->cam.magnify(area.center,1/1.23);else->cam.reset()}}
    }
    if(cam.zoom!=1.0)text((cam.zoom*100).roundToInt().toString()+" %",Pt(69.0,289.0),15.0,GREEN,true,.5)
    if(mode!=Mode.OVERVIEW && !adding) {
        val controls=Box(659.0,698.0,114.0,56.0)
        border(controls,17.0,WHITE)
        for(i in 0..1) {
            val b=Box(controls.x+57*i,controls.y,57.0,56.0)
            val can=if(i==0)history.undoable else history.redoable
            icon(if(i==0)"undo" else "redo",b.center,24.0,if(can)GREEN else 0xB1BFB8)
            hit(b){if(can)undo(i==1)}
        }
        line(Pt(716.0,710.0),Pt(716.0,742.0),FAINT,1.0)
    }
}
