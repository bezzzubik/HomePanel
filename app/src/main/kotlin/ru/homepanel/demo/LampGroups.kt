package ru.homepanel.demo

// The first member anchors the icon. Other members retain their own local
// positions, so undo, disband and a new inventory need no cloud mutations.
data class LampGroup(val name:String,val ids:List<String>){
    val anchor get()=ids.first()
}
data class LampOption(val id:String,val title:String,val selected:Boolean)
// LampGroup and LampOption keep their names to preserve the existing storage
// format and editor API. Membership is local and can include any device type.
fun memberCount(n:Int):String {
    val unit=when{
        n%100 in 11..14 -> "устройств"
        n%10==1 -> "устройство"
        n%10 in 2..4 -> "устройства"
        else -> "устройств"
    }
    return "$n $unit"
}
fun canGroupPower(items:List<Thing>,on:Boolean):Boolean {
    if(items.size<2 || items.map{it.id}.toSet().size!=items.size)return false
    // Never start a kettle/heater or silently skip a read-only member. A
    // sensor group still has a useful overview with independent controls.
    return items.all{d->
        d.home==items.first().home && d.id.isNotBlank() && d.online==true &&
        d.error.isEmpty() && d.canPower && d.power!=null &&
        (d.kind==Kind.LIGHT || d.kind==Kind.SOCKET) &&
        (!on || !d.heatBlocked)
    }
}
// A saved group of lamps may have only one reachable member left.
fun groupPowerAllowed(items:List<Thing>,on:Boolean)=
    if(items.size==1)items[0].let{it.kind==Kind.LIGHT && it.online==true && it.error.isEmpty() &&
        it.canPower && it.power!=null && (!on || !it.heatBlocked)}
    else canGroupPower(items,on)

fun Plan.group(key:String)=groups.firstOrNull{it.anchor==key}
fun Plan.title(d:Device)=group(d.key)?.name?:d.title
val Plan.hiddenLamps get()=groups.flatMap{it.ids.drop(1)}.toSet()
val Plan.rows:List<Int> get(){
    val hidden=hiddenLamps
    return devices.indices.filter{devices[it].key !in hidden}
}
fun Plan.validGroups():Boolean {
    if(groups.isEmpty())return true
    val members=devices.map{it.key}.filter{it.isNotBlank()}.toSet()
    val seen=hashSetOf<String>()
    return groups.size<=512 && groups.all{g->
        g.name.isNotBlank() && g.name.length<=32 && g.ids.size>=2 && g.ids.all{it in members && seen.add(it)}
    }
}
fun Plan.grouped(previous:LampGroup?,name:String,selected:List<String>):Plan? {
    if(previous!=null && previous !in groups)return null
    val members=selected.distinct()
    val first=previous?.anchor?.takeIf{it in members}
        ?:devices.firstOrNull{it.key in members && it.zone>=0}?.key?:members.firstOrNull()?:return null
    val group=LampGroup(name.trim().take(32),listOf(first)+(members-first))
    val updated=if(previous==null)groups+group else groups.with(groups.indexOf(previous),group)
    var next=copy(groups=updated)
    if(!next.validGroups())return null
    if(previous!=null && previous.anchor!=first){
        val old=devices.indexOfFirst{it.key==previous.anchor}
        val fresh=devices.indexOfFirst{it.key==first}
        val a=devices[old];val b=devices[fresh]
        next=next.copy(devices=devices.with(fresh,b.copy(zone=a.zone,u=a.u,v=a.v,lastZone=a.lastZone))
            .with(old,a.copy(zone=b.zone,u=b.u,v=b.v,lastZone=b.lastZone)))
    }
    return next.restoreLamps(previous?.ids.orEmpty()-members.toSet())
}
fun Plan.ungroup(g:LampGroup)=copy(groups=groups-g).restoreLamps(g.ids.drop(1))
private fun Plan.restoreLamps(released:List<String>):Plan {
    var next=this
    for(id in released){
        val i=next.devices.indexOfFirst{it.key==id}
        if(i<0)continue
        val d=next.devices[i]
        if(d.zone>=0 && next.conflicts(i)){
            next=next.seat(i,d.zone)?:next.copy(devices=next.devices.with(i,d.copy(zone=-1,lastZone=d.zone)))
        }
    }
    return next
}
fun Plan.reconcileGroups(old:Plan):Plan {
    if(old.groups.isEmpty())return this
    val members=devices.map{it.key}.filter{it.isNotBlank()}.toSet()
    var next=this
    val valid=mutableListOf<LampGroup>()
    for(g in old.groups){
        val keep=g.ids.filter{it in members}
        if(keep.isEmpty())continue
        if(keep.first()!=g.anchor && devices.none{it.key==g.anchor}){
            val pos=old.devices.firstOrNull{it.key==g.anchor}?:continue
            val i=next.devices.indexOfFirst{it.key==keep.first()}
            next=next.copy(devices=next.devices.with(i,next.devices[i].copy(zone=pos.zone,u=pos.u,v=pos.v,lastZone=pos.lastZone)))
        }
        if(keep.size>=2)valid+=g.copy(ids=keep)
    }
    val retained=valid.flatMap{it.ids}.toSet()
    return next.copy(groups=valid).restoreLamps(old.hiddenLamps.filter{it !in retained})
}
