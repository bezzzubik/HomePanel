package ru.homepanel.demo

import java.io.*
import java.util.zip.CRC32
import kotlin.math.*

data class Pt(val x: Double, val y: Double) {
    operator fun plus(b: Pt) = Pt(x+b.x, y+b.y)
    operator fun minus(b: Pt) = Pt(x-b.x, y-b.y)
    operator fun times(k: Double) = Pt(x*k, y*k)
    fun distance(b: Pt) = hypot(x-b.x, y-b.y)
}

data class Box(val x: Double, val y: Double, val w: Double, val h: Double) {
    val r get() = x+w
    val b get() = y+h
    val cx get() = x+w*.5
    val cy get() = y+h*.5
    val center get() = Pt(cx,cy)
    fun contains(p: Pt) = p.x in x..r && p.y in y..b
    fun near(p: Pt, margin: Double=0.0) = Pt(p.x.coerceIn(x+margin,r-margin),p.y.coerceIn(y+margin,b-margin))
    fun at(u: Double, v: Double) = Pt(x+w*u,y+h*v)
    fun pad(d: Double) = Box(x+d,y+d,w-2*d,h-2*d)
}

enum class Kind(val title: String, val icon: String) {
    LIGHT("Светильник","bulb"), KETTLE("Чайник","kettle"),
    MOTION("Датчик движения","motion"), SOCKET("Розетка","plug"),
    SENSOR("Датчик","sensor"), OTHER("Устройство","devices"),
    REMOTE("Пульт","remote"), STATION("Станция","speaker")
}

// A device belongs to a rectangular part of a room. Two adjacent zones share the hall label.
data class Device(val name:String, val kind:Kind, val zone:Int, val u:Double, val v:Double,
                  val on:Boolean=false, val online:Boolean=true,val key:String="",val alias:String="",val lastZone:Int=-1){
    val title get()=alias.ifBlank{name}
}
data class Door(val offset:Double=.5, val width:Int=74, val visible:Boolean=true, val side:Int=0,
                val flipHinge:Boolean=false, val outward:Boolean=false, val moved:Boolean=false)
data class Segment(val a:Pt, val b:Pt, val axis:Int) {
    val vertical get() = if(axis<12)axis<6 else axis%2==1
    val length get() = a.distance(b)
    fun along(t:Double) = a+(b-a)*t
    fun fraction(p:Pt) = if(vertical) (p.y-a.y)/(b.y-a.y) else (p.x-a.x)/(b.x-a.x)
    fun distance(p:Pt) = p.distance(along(fraction(p).coerceIn(0.0,1.0)))
    fun opening(d:Door):Segment {
        val span = min(d.width.toDouble(),length-18)/length
        val t = 9/length + d.offset*(1-span-18/length).coerceAtLeast(0.0)
        return Segment(along(t),along(t+span),axis)
    }
}

val wallNames get() = LayoutSpec.active.labels

data class Plan(
    val axes:List<Int> = LayoutSpec.active.axes,
    val rooms:List<String> = LayoutSpec.active.rooms,
    val doors:List<Door> = LayoutSpec.active.doors,
    val devices:List<Device> = LayoutSpec.active.devices,
    val extra:List<Box> = emptyList(),
    val dividers:List<Divider> = emptyList(),
    val groups:List<LampGroup> = emptyList(),
    val tiles:List<Tile>? = null,
    val metersPer100:Double = 1.0,
    val dimensions:Boolean = false
) {
    fun point(x:Int,y:Int) = Pt(axes[x].toDouble(),axes[y+6].toDouble())
    fun area(x:Int,y:Int,r:Int,b:Int):Box {
        val a=point(x,y); val end=point(r,b)
        return Box(a.x,a.y,end.x-a.x,end.y-a.y)
    }
    val bounds get():Box {
        val rects=zones
        if(rects.isEmpty())return Box(0.0,0.0,800.0,600.0)
        val x=rects.minOf{it.x};val y=rects.minOf{it.y}
        return Box(x,y,rects.maxOf{it.r}-x,rects.maxOf{it.b}-y)
    }
    val zones get() = tiles?.map{it.box} ?: LayoutSpec.active.areas.map { (x,y,r,b) -> area(x,y,r,b) } + extra
    fun room(zone:Int) = tiles?.getOrNull(zone)?.room ?: when { zone==5->2;zone>=6->zone-1;else->zone }
    fun zone(i:Int) = tiles?.indexOfFirst{it.room==i} ?: if(i>=5)i+1 else i
    fun labelZone(i:Int)=tiles?.indexOfLast{it.room==i} ?: if(i==2)5 else zone(i)
    fun label(i:Int) = zones[labelZone(i)].at(.5, when(origin(zone(i))){0->.245;1->.23;else->.5})
    fun where(d:Device) = if(d.zone<0) Pt(-10000.0,-10000.0) else zones[d.zone].at(d.u,d.v)
    fun zoneAt(p:Pt) = zones.indexOfFirst { it.contains(p) }
    fun position(i:Int,p:Pt):Plan {
        val z=zoneAt(p)
        if(z<0) return this
        val box=zones[z]; val pos=box.near(p,minOf(33.0,box.w/2,box.h/2))
        return copy(devices=devices.with(i,devices[i].copy(zone=z,u=(pos.x-box.x)/box.w,v=(pos.y-box.y)/box.h)))
    }
    fun conflicts(i:Int):Boolean {
        val p=where(devices[i])
        return rows.any { it!=i && devices[it].zone>=0 && where(devices[it]).distance(p)<64.0 }
    }
    fun add(kind:Kind,zone:Int,name:String=kind.title):Plan? {
        if(zone !in zones.indices)return null
        val order = listOf(zone)+zones.indices.filter{it!=zone && room(it)==room(zone)}
        val name2 = if(devices.none{it.name==name}) name else
            (2..devices.size+1).asSequence().map{"$name $it"}.first{n->devices.none{it.name==n}}
        val areas=zones
        val hidden=hiddenLamps
        val occupied=devices.filter{it.zone>=0 && it.key !in hidden}.map{areas[it.zone].at(it.u,it.v)}
        for(z in order) {
            val box=areas[z]
            if(box.w<64 || box.h<64)continue
            val points = mutableListOf(box.at(.5,.65))
            for(y in 34..(box.h.toInt()-33) step 14) for(x in 34..(box.w.toInt()-33) step 14)
                points.add(Pt(box.x+x,box.y+y))
            val center=label(room(z))
            val point=points.asSequence().filter{it==box.near(it,32.0)}.mapNotNull{p->
                val spacing=occupied.minOfOrNull{it.distance(p)}?:150.0
                if(spacing<68.0)null else p to
                    (min(85.0,center.distance(p)) - p.distance(box.center)*.30 + min(150.0,spacing)*.48)
            }.maxByOrNull{it.second}?.first
            if(point!=null) return copy(devices=devices+Device(name2,kind,z,
                (point.x-box.x)/box.w,(point.y-box.y)/box.h))
        }
        return null
    }
    fun range(i:Int)=LayoutSpec.geometry.range(axes,i)
    fun wall(i:Int,value:Double):Plan {
        if(i>=12)return moveFace(i,value)
        val sameDirection=if(i<6)0..5 else 6..11
        val alignment=sameDirection.filter{it!=i}.map{axes[it]}.minByOrNull{abs(it-value)}
        val snapped=alignment?.takeIf{abs(it-value)<=2.5}?:((value/5).roundToInt()*5)
        val next=copy(axes=axes.with(i,snapped.coerceIn(range(i))))
        return if(next.fits())next else this
    }
    fun door(i:Int,d:Door) = copy(doors=doors.with(i,d.copy(width=d.width.coerceIn(35,105),offset=d.offset.coerceIn(0.0,1.0))))
    fun slide(i:Int,p:Pt):Plan {
        val s=gates[i]; val opening=s.opening(doors[i])
        val free = s.length-opening.length-18
        val t=if(free<.001) .5 else (s.fraction(p)*s.length-9-opening.length*.5)/free
        return door(i,doors[i].copy(offset=t))
    }
    val walls get()=layoutWalls()
    val gates get()=doorWalls()
    fun valid():Boolean {
        if(!LayoutSpec.geometry.valid(axes) || metersPer100 !in .01..100.0 || !validRooms())return false
        val last=zones.lastIndex
        return rooms.all{it.isNotBlank() && it.length<=32} && doors.size==rooms.size &&
            doors.all{it.width in 35..105 && it.offset in 0.0..1.0 && it.side in 0..3} && devices.size<=1024 &&
            devices.all{it.name.isNotBlank() && it.name.length<=96 && it.zone in -1..last && it.u in 0.0..1.0 &&
                it.v in 0.0..1.0 && it.key.length<=256 && it.alias.length<=32 && it.lastZone in -1..last} &&
            validGroups() && fits() && dividers.size<=64 && dividers.all{it.valid(last)}
    }
}

fun <E> List<E>.with(i:Int,value:E) = toMutableList().apply { set(i,value) }.toList()

class History(start:Plan,val save:(Plan)->Unit) {
    var plan = start
        private set
    private val past=mutableListOf<Plan>()
    private val future=mutableListOf<Plan>()
    val undoable get()=past.isNotEmpty()
    val redoable get()=future.isNotEmpty()
    fun commit(next:Plan) {
        if(plan==next) return
        require(next.valid())
        if(past.size>=64) past.removeAt(0)
        past.add(plan); future.clear()
        plan=next; save(plan)
    }
    fun undo() { if(undoable) {future.add(plan);plan=past.removeAt(past.lastIndex);save(plan)} }
    fun redo() { if(redoable) {past.add(plan);plan=future.removeAt(future.lastIndex);save(plan)} }
}

object Storage {
    fun encode(plan:Plan):ByteArray {
        require(plan.valid())
        val buf=ByteArrayOutputStream()
        DataOutputStream(buf).use { out ->
            val remember=plan.devices.any{it.lastZone>=0}
            val v5=plan.tiles!=null || plan.dimensions || plan.metersPer100!=1.0 ||
                plan.doors.any{it.flipHinge || it.outward || it.moved}
            out.writeInt(if(v5)0x48504c05 else if(remember)0x48504c04 else 0x48504c03)
            if(v5){
                out.writeDouble(plan.metersPer100);out.writeBoolean(plan.dimensions)
                out.writeInt(plan.rooms.size)
                out.writeBoolean(plan.tiles!=null)
                plan.tiles?.let{tiles->
                    out.writeInt(tiles.size)
                    for(t in tiles){
                        out.writeInt(t.room);out.writeInt(t.origin)
                        out.writeDouble(t.box.x);out.writeDouble(t.box.y);out.writeDouble(t.box.w);out.writeDouble(t.box.h)
                    }
                }
            }
            out.writeInt(plan.extra.size)
            plan.extra.forEach{out.writeDouble(it.x);out.writeDouble(it.y);out.writeDouble(it.w);out.writeDouble(it.h)}
            out.writeInt(plan.dividers.size)
            plan.dividers.forEach{out.writeInt(it.zone);out.writeDouble(it.u);out.writeDouble(it.v);out.writeDouble(it.size);out.writeBoolean(it.vertical);out.writeBoolean(it.gap)}
            plan.axes.forEach{out.writeInt(it)}
            plan.rooms.forEach{out.writeUTF(it)}
            plan.doors.forEachIndexed{i,d->
                out.writeDouble(d.offset);out.writeInt(d.width);out.writeBoolean(d.visible)
                if(v5 || i>=5)out.writeInt(d.side)
                if(v5){out.writeBoolean(d.flipHinge);out.writeBoolean(d.outward);out.writeBoolean(d.moved)}
            }
            out.writeInt(plan.devices.size)
            plan.devices.forEach{
                out.writeUTF(it.name); out.writeUTF(it.kind.name); out.writeInt(it.zone)
                out.writeDouble(it.u); out.writeDouble(it.v); out.writeBoolean(it.on);out.writeBoolean(it.online)
                out.writeUTF(it.key); out.writeUTF(it.alias)
                if(v5 || remember)out.writeInt(it.lastZone)
            }
            out.writeInt(plan.groups.size)
            plan.groups.forEach{g->out.writeUTF(g.name);out.writeInt(g.ids.size);g.ids.forEach(out::writeUTF)}
            out.writeLong(CRC32().apply{update(buf.toByteArray())}.value)
        }
        return buf.toByteArray()
    }
    fun decode(bytes:ByteArray):Plan? = runCatching {
        require(bytes.size in 16..2_000_000)
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version=input.readInt()
            require(version in 0x48504c01..0x48504c05)
            val v2=version>=0x48504c02
            fun count(max:Int)=input.readInt().also{require(it in 0..max)}
            val v5=version==0x48504c05
            val scale=if(v5)input.readDouble() else 1.0
            val dimensions=v5 && input.readBoolean()
            val nRooms=if(v5)count(17) else null
            val tiles=if(v5 && input.readBoolean())List(count(18)){
                Tile(count(16),input.readInt(),Box(input.readDouble(),input.readDouble(),input.readDouble(),input.readDouble()))
            } else null
            val extra=if(v2) List(count(12)){Box(input.readDouble(),input.readDouble(),input.readDouble(),input.readDouble())} else emptyList()
            val dividers=if(v2) List(count(64)){Divider(input.readInt(),input.readDouble(),input.readDouble(),input.readDouble(),input.readBoolean(),input.readBoolean())} else emptyList()
            val a=List(12){input.readInt()}
            val r=List(nRooms?:5+extra.size){input.readUTF()}
            val d=List(r.size){i->Door(input.readDouble(),input.readInt(),input.readBoolean(),
                if(v5 || i>=5)count(3) else 0,v5 && input.readBoolean(),v5 && input.readBoolean(),v5 && input.readBoolean())}
            val n=count(1024)
            val items=List(n){Device(input.readUTF(),Kind.valueOf(input.readUTF()),input.readInt(),
                input.readDouble(),input.readDouble(),input.readBoolean(),input.readBoolean(),
                if(v2)input.readUTF() else "",if(v2)input.readUTF() else "",if(version>=0x48504c04)input.readInt() else -1)}
            val groups=if(version>=0x48504c03)List(count(512)){
                LampGroup(input.readUTF(),List(count(n)){input.readUTF()})
            }else emptyList()
            require(input.available()==8 && input.readLong()==CRC32().apply{update(bytes,0,bytes.size-8)}.value)
            Plan(a,r,d,items,extra,dividers,groups,tiles,scale,dimensions).also{require(it.valid())}
        }
    }.getOrNull()
}
