package ru.homepanel.demo

import kotlin.math.*

// The original template couples room edges by axes. Once a template room is
// detached, keep its actual rectangles and their original zone numbers. The
// two parts of the hall still share a room, a label, and one entrance.
data class Tile(val room:Int,val origin:Int,val box:Box)

fun Plan.origin(z:Int)=if(tiles==null)z.takeIf{it in 0..5}?:-1 else tiles.getOrNull(z)?.origin?:-1
fun Plan.validRooms():Boolean {
    val parts=tiles?:return extra.size<=12 && rooms.size==5+extra.size
    if(extra.isNotEmpty() || rooms.size>17 || parts.size>18 ||
        parts.any{it.room !in rooms.indices || it.origin !in -1..5})return false
    val known=parts.map{it.origin}.filter{it>=0}
    if(known.distinct().size!=known.size)return false
    return rooms.indices.all{i->
        val group=parts.filter{it.room==i}
        group.size==1 && group.single().origin !in listOf(2,5) ||
            group.map{it.origin}==listOf(2,5)
    }
}
fun Plan.doorRoom(i:Int)=if(tiles!=null)i else when(i){0->2;1,2->i-1;else->i}
fun Plan.entry(i:Int)=origin(zone(doorRoom(i)))==2
fun Plan.freeLayout():Plan {
    if(tiles!=null)return this
    val parts=zones.mapIndexed{z,b->Tile(room(z),origin(z),b)}
    val openings=rooms.indices.map{r->
        val i=doors.indices.first{doorRoom(it)==r}
        doors[i].copy(side=doorSide(i))
    }
    return copy(tiles=parts,extra=emptyList(),doors=openings)
}
fun Plan.roomBounds(i:Int):Box {
    val boxes=zones.filterIndexed{z,_->room(z)==i}
    val x=boxes.minOf{it.x};val y=boxes.minOf{it.y}
    return Box(x,y,boxes.maxOf{it.r}-x,boxes.maxOf{it.b}-y)
}
fun Plan.moveRoom(i:Int,delta:Pt):Plan? {
    val moving=roomBounds(i)
    val others=zones.filterIndexed{z,_->room(z)!=i}
    fun align(value:Double,targets:List<Double>):Double {
        val closest=targets.minByOrNull{abs(it-value)}
        return if(closest!=null && abs(closest-value)<=2.5)closest else snap(value)
    }
    val dx=align(delta.x,others.flatMap{listOf(it.r-moving.x,it.x-moving.r)})
    val dy=align(delta.y,others.flatMap{listOf(it.b-moving.y,it.y-moving.b)})
    if(dx==.0 && dy==.0)return this
    fun shift(b:Box)=b.copy(x=b.x+dx,y=b.y+dy)
    if(tiles==null && i>=5)return copy(extra=extra.with(i-5,shift(extra[i-5]))).takeIf{it.fits()}
    val p=freeLayout()
    val next=p.copy(tiles=p.tiles!!.map{if(it.room==i)it.copy(box=shift(it.box)) else it})
    return next.takeIf{it.fits()}
}
fun Plan.resizeRoom(i:Int,width:Double,height:Double):Plan? {
    if(!width.isFinite() || !height.isFinite())return null
    val bounds=roomBounds(i)
    val w=round(width);val h=round(height)
    if(w==bounds.w && h==bounds.h)return this
    if(tiles==null && i>=5)return copy(extra=extra.with(i-5,bounds.copy(w=w,h=h))).takeIf{it.fits()}
    if(w !in 40.0..1800.0 || h !in 40.0..1800.0)return null
    val p=freeLayout()
    fun x(v:Double)=bounds.x+round((v-bounds.x)*w/bounds.w)
    fun y(v:Double)=bounds.y+round((v-bounds.y)*h/bounds.h)
    val next=p.copy(tiles=p.tiles!!.map{tile->
        val b=tile.box
        if(tile.room!=i)tile else tile.copy(box=Box(x(b.x),y(b.y),x(b.r)-x(b.x),y(b.b)-y(b.y)))
    })
    return next.takeIf{it.fits()}
}
val edgeNames=listOf("сверху","справа","снизу","слева")
private fun Box.edge(side:Int,z:Int):Segment {
    val axis=12+z*4+side
    return when(side){
        0->Segment(Pt(x,y),Pt(r,y),axis)
        1->Segment(Pt(r,y),Pt(r,b),axis)
        2->Segment(Pt(x,b),Pt(r,b),axis)
        else->Segment(Pt(x,y),Pt(x,b),axis)
    }
}
fun Plan.doorSide(i:Int,opening:Segment?=null):Int {
    if(tiles!=null || i>=5 || doors[i].moved)return doors[i].side
    val z=zone(doorRoom(i))
    val edge=opening?:LayoutSpec.geometry.walls(this)[i]
    val b=zones[z]
    return (if(edge.vertical)listOf(1,3) else listOf(0,2)).minByOrNull{b.edge(it,z).distance(edge.along(.5))}!!
}
fun Plan.doorWalls():List<Segment> {
    val boxes=zones
    val original=if(tiles==null)LayoutSpec.geometry.walls(this) else emptyList()
    return doors.mapIndexed{i,d->
        if(i<5 && tiles==null && !d.moved)original[i] else {
            val r=doorRoom(i)
            val outside=boxes.indices.filter{room(it)==r}.map{boxes[it].edge(d.side,it)}
            if(d.side==0 || d.side==3)outside.minByOrNull{it.position}!!
            else outside.maxByOrNull{it.position}!!
        }
    }
}
data class Swing(val hinge:Pt,val closed:Pt,val open:Pt)
fun Plan.swing(i:Int,s:Segment):Swing {
    val d=doors[i]
    val start=entry(i)!=d.flipHinge
    val hinge=if(start)s.a else s.b
    val opposite=if(start)s.b else s.a
    val inward=when(doorSide(i,s)){
        0->Pt(.0,1.0);1->Pt(-1.0,.0);2->Pt(.0,-1.0);else->Pt(1.0,.0)
    }
    return Swing(hinge,opposite,hinge+inward*(if(d.outward)-s.length else s.length))
}

private val Segment.low get()=if(vertical)a.y else a.x
private val Segment.high get()=if(vertical)b.y else b.x
val Segment.position get()=if(vertical)a.x else a.y
private fun Segment.shared(s:Segment)=vertical==s.vertical && position==s.position &&
    max(low,s.low)<min(high,s.high)
private fun Segment.atDistance(v:Double)=if(vertical)Pt(a.x,v) else Pt(v,a.y)

fun Plan.layoutWalls():List<Segment> {
    val result=mutableListOf<Segment>()
    if(tiles==null)result+=LayoutSpec.geometry.walls(this)
    val boxes=zones
    for((z,b) in boxes.withIndex()){
        if(tiles==null && z<6)continue
        for(side in 0..3){
            val edge=b.edge(side,z)
            // Exclude the interior seam, retaining any exposed part of a stepped hall.
            val joint=boxes.indices.firstOrNull{it!=z && room(it)==room(z) &&
                edge.shared(boxes[it].edge((side+2)%4,it))}
            if(joint==null)result+=edge
            else {
                val seam=boxes[joint].edge((side+2)%4,joint)
                if(seam.low>edge.low)result+=edge.copy(b=edge.atDistance(seam.low))
                if(seam.high<edge.high)result+=edge.copy(a=edge.atDistance(seam.high))
            }
        }
    }
    return result
}

// Moving a shared wall changes all touching rectangles on the same line.
// Rooms merely aligned elsewhere on the plan are independent.
fun Plan.moveFace(axis:Int,value:Double,exact:Boolean=false):Plan {
    val p=freeLayout()
    val boxes=p.zones
    val z=(axis-12)/4
    if(z !in boxes.indices)return this
    val edge=boxes[z].edge(axis%4,z)
    val delta=if(exact)value-edge.position else snap(value-edge.position)
    if(delta==.0)return this
    val sides=boxes.flatMapIndexed{j,b->(0..3).map{b.edge(it,j)}}.filter{
        it.vertical==edge.vertical && it.position==edge.position
    }
    val linked=mutableSetOf(edge)
    do {
        val added=linked.addAll(sides.filter{s->linked.any{t->s.shared(t) ||
            (p.room((s.axis-12)/4)==p.room((t.axis-12)/4) && (s.low==t.high || s.high==t.low))}})
    }while(added)
    val parts=p.tiles!!.toMutableList()
    for(side in linked){
        val j=(side.axis-12)/4;val b=boxes[j]
        parts[j]=parts[j].copy(box=when(side.axis%4){
            0->b.copy(y=b.y+delta,h=b.h-delta)
            1->b.copy(w=b.w+delta)
            2->b.copy(h=b.h+delta)
            else->b.copy(x=b.x+delta,w=b.w-delta)
        })
    }
    return p.copy(tiles=parts).takeIf{it.fits()}?:this
}

fun Plan.meters(length:Double)=length*metersPer100/100.0
fun Plan.measure(length:Double)=decimal(meters(length))+" м"
fun Plan.calibrate(length:Double,meters:Double):Plan? {
    if(length<=0 || !meters.isFinite())return null
    val scale=meters*100/length
    return if(scale in .01..100.0)copy(metersPer100=scale,dimensions=true) else null
}

// Resize the selected run in world coordinates, without recalibrating the
// other measurements. Prefer its far end. If blocked, try the near end.
// Accept the edit only if the resulting visible segment has both desired ends.
fun Plan.setWallLength(edge:Segment,meters:Double):Pair<Plan,Int>? {
    val units=round(meters*100/metersPer100)
    if(units !in 1.0..4100.0)return null
    for(far in listOf(true,false)){
        val start=if(far)edge.low else edge.high-units
        val end=start+units
        val old=if(far)edge.high else edge.low
        val value=if(far)end else start
        fun result(p:Plan):Pair<Plan,Int>? {
            val j=p.walls.indexOfFirst{it.axis==edge.axis && it.a==edge.atDistance(start) && it.b==edge.atDistance(end)}
            return if(j<0)null else p.copy(dimensions=true) to j
        }
        if(edge.axis<12){
            val candidates=if(edge.vertical)6..11 else 0..5
            for(a in candidates){
                if(axes[a].toDouble()!=old || value.toInt() !in range(a))continue
                val next=copy(axes=axes.with(a,value.toInt()))
                if(next.valid())result(next)?.let{return it}
            }
        }else{
            val z=(edge.axis-12)/4
            val side=if(edge.vertical){if(far)2 else 0}else{if(far)1 else 3}
            val moving=zones[z].edge(side,z)
            if(moving.position==old)result(moveFace(moving.axis,value,exact=true))?.let{return it}
        }
    }
    return null
}
