package ru.homepanel.demo

import kotlin.math.*

data class Divider(val zone:Int,val u:Double=.5,val v:Double=.5,val size:Double=.66,
                   val vertical:Boolean=false,val gap:Boolean=false){
    fun valid(n:Int)=zone in 0..5+n && u in 0.0..1.0 && v in 0.0..1.0 && size in .2..1.0
    fun fit():Divider {
        val x=if(vertical).07 else size/2
        val y=if(vertical)size/2 else .07
        return copy(u=u.coerceIn(x,1.0-x),v=v.coerceIn(y,1.0-y))
    }
    fun segment(b:Box):Segment{
        val center=b.at(u,v)
        val delta=if(vertical)Pt(0.0,b.h*size/2) else Pt(b.w*size/2,0.0)
        return Segment(center-delta,center+delta,if(vertical)0 else 6)
    }
}
fun Box.overlaps(q:Box)=x<q.r && q.x<r && y<q.b && q.y<b
fun Plan.fits():Boolean {
    val rects=zones
    if(rects.indices.any{i->(0 until i).any{rects[i].overlaps(rects[it])}})return false
    return extra.indices.all{i->
        val r=extra[i]
        r.x in -650.0..1550.0 && r.y in -650.0..1550.0 && r.w in 110.0..950.0 && r.h in 110.0..950.0 &&
            r.r<=1800 && r.b<=1800
    }
}
fun snap(x:Double)=(x/5.0).roundToInt()*5.0
fun Plan.setBox(i:Int,b:Box):Plan{
    if(i !in extra.indices)return this
    val box=Box(snap(b.x),snap(b.y),snap(b.w).coerceIn(110.0,950.0),snap(b.h).coerceIn(110.0,950.0))
    val edited=copy(extra=extra.with(i,box))
    return if(edited.fits())edited else this
}
fun Plan.addRoom(name:String):Plan?{
    if(extra.size>=12)return null
    val all=zones
    val anchors=(listOf(point(4,2))+all.flatMap{listOf(Pt(it.r,it.y),Pt(it.x,it.b),Pt(it.r,it.b))}).distinct()
    for(size in listOf(220.0,160.0,115.0)) {
        val candidates=anchors+all.flatMap{listOf(Pt(it.x-size,it.y),Pt(it.x,it.y-size))}
        for(pos in candidates){
            val next=copy(extra=extra+Box(pos.x,pos.y,size,size),rooms=rooms+name.trim().ifBlank{"Комната"}.take(24),doors=doors+Door(width=60))
            if(next.fits())return next
        }
    }
    return null
}
fun Plan.removeRoom(i:Int):Plan{
    if(i !in 5 until rooms.size)return this
    val z=zone(i)
    fun newZone(old:Int)=when{old==z->-1;old>z->old-1;else->old}
    return copy(extra=extra.filterIndexed{j,_->j!=i-5},rooms=rooms.filterIndexed{j,_->j!=i},
        doors=doors.filterIndexed{j,_->j!=i},
        devices=devices.map{it.copy(zone=newZone(it.zone),lastZone=newZone(it.lastZone))},
        dividers=dividers.filter{it.zone!=z}.map{it.copy(zone=newZone(it.zone))})
}
fun Plan.seat(index:Int,z:Int):Plan? {
    if(z !in zones.indices)return null
    val d=devices[index]
    val vacant=copy(devices=devices.filterIndexed{i,_->i!=index}).add(d.kind,z,"Место")?:return null
    val loc=vacant.devices.last()
    return copy(devices=devices.with(index,d.copy(zone=loc.zone,u=loc.u,v=loc.v,lastZone=-1)))
}
private fun canonical(name:String):String=when(val s=name.lowercase().replace("ё","е").trim()){
    "прихожая","холл"->"коридор"
    "ванна","ванная комната"->"ванная"
    "wc","санузел"->"туалет"
    else->s
}
// Keep layout and network state separate. Only a stable cloud ID joins the two.
fun Plan.link(items:List<Thing>):Plan{
    if(items.size>1024)throw Problem("Слишком много устройств для одного плана")
    val known=devices.filter{it.key.isNotEmpty()}.associateBy{it.key}
    val remote=items.associateBy{it.id}
    val kept=known.values.mapNotNull{old->remote[old.key]?.let{old.copy(name=it.name,kind=it.kind,on=false,online=false)}}
    var layout=copy(devices=kept,groups=emptyList()).reconcileGroups(this)
    for(t in items){
        if(t.id in known)continue
        val next=Device(t.name,t.kind,-1,.5,.5,online=false,key=t.id)
        layout=layout.copy(devices=layout.devices+next)
        val room=rooms.indexOfFirst{canonical(it)==canonical(t.room)}
        if(room>=0 && layout.devices.size<=80)layout=layout.seat(layout.devices.lastIndex,zone(room))?:layout
    }
    return layout
}
