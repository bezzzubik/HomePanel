package ru.homepanel.demo

enum class ChangeState { READY, WAITING, LATE }

// Only read-back, never a successful HTTP POST alone, acknowledges a change.
// All calls run on the UI thread. Deadlines use a monotonic clock.
class DeviceUpdates(private val clock:()->Long) {
    private class Expected(val before:Thing,var goals:List<Target>,var deadline:Long){
        var reportedHeat:Double?=null
    }
    private val pending=linkedMapOf<String,Expected>()
    private val due=linkedSetOf<String>()
    private var held=emptySet<String>()

    private class Batch(val ids:Set<String>,var start:Long){
        val confirmed=mutableSetOf<String>()
        var elapsed:Long?=null
    }
    private var batch:Batch?=null
    fun clear(){pending.clear();due.clear();held=emptySet();batch=null}
    fun forget(ids:Collection<String>){
        ids.forEach{pending.remove(it);due.remove(it)}
        if(ids.any{batch?.ids?.contains(it)==true})batch=null
    }
    fun progress(ids:Collection<String>,compact:Boolean=false):String?{
        val group=batch?:return null
        if(group.elapsed!=null || ids.size!=group.ids.size || !group.ids.containsAll(ids))return null
        if(compact)return group.confirmed.size.toString()+"/"+group.ids.size+" готово"
        return "Подтверждено "+group.confirmed.size+" из "+group.ids.size
    }
    fun groupTiming():String?{
        val group=batch?:return null
        val time=group.elapsed?.let{" за $it мс"}.orEmpty()
        return "Последняя группа · "+group.confirmed.size+" из "+group.ids.size+time
    }
    fun expect(items:List<Thing>,goal:Target,drag:Boolean=false) {
        val start=clock()
        val deadline=start+3_000_000_000L
        if(items.size>1)batch=Batch(items.map{it.id}.toSet(),start)
        else if(items.any{batch?.ids?.contains(it.id)==true})batch=null
        for(item in items){
            // Brightness and hue may be edited in the same burst.
            val keep=pending[item.id]?.takeIf{state(item.id)==ChangeState.WAITING}?.goals.orEmpty().filter{
                goal.adjustment && it.adjustment && (goal.brightness==null)!=(it.brightness==null)
            }
            pending[item.id]=Expected(item,keep+goal,deadline)
            due.add(item.id)
        }
        if(drag)held=items.map{it.id}.toSet()
    }
    fun release(){
        if(held.isEmpty())return
        val deadline=clock()+3_000_000_000L
        if(batch?.ids==held)batch?.start=clock()
        for(id in held)pending[id]?.deadline=deadline
        held=emptySet()
    }
    fun state(id:String):ChangeState {
        val expected=pending[id]?:return ChangeState.READY
        return if(id in held || clock()<expected.deadline)ChangeState.WAITING else ChangeState.LATE
    }
    fun state(ids:Collection<String>):ChangeState {
        if(ids.any{state(it)==ChangeState.WAITING})return ChangeState.WAITING
        // A single late member does not make the entire group unresponsive.
        return if(ids.isNotEmpty() && ids.all{state(it)==ChangeState.LATE})ChangeState.LATE else ChangeState.READY
    }
    // A transient offline or empty reply must not dismantle an open menu.
    // These capabilities are only for drawing. Dispatch still checks live data.
    fun forMenu(item:Thing):Thing {
        // If a kettle started at a different setting, show the live stop button.
        if(item.kind==Kind.KETTLE && item.online==true && item.power==true)return item
        return if(state(item.id)==ChangeState.WAITING)pending[item.id]?.before?:item else item
    }
    fun heatWarning(id:String):String? {
        val expectation=pending[id]?:return null
        val goal=expectation.goals.singleOrNull()?.heat?:return null
        val actual=expectation.reportedHeat?:return null
        if(kotlin.math.abs(actual-goal)<1e-6)return null
        return "Задано "+decimal(actual)+" °C вместо "+decimal(goal)+" °C"
    }
    fun observe(item:Thing){
        due.remove(item.id)
        val expectation=pending[item.id]?:return
        val remaining=expectation.goals.filterNot{it.observed(item)}
        if(remaining.isEmpty()){
            pending.remove(item.id)
            val group=batch
            if(group!=null && item.id in group.ids && group.confirmed.add(item.id) &&
                group.confirmed.size==group.ids.size)
                group.elapsed=(clock()-group.start)/1_000_000L
        }else {
            expectation.goals=remaining
            if(item.online==true)expectation.reportedHeat=item.heat?.setting
            if(state(item.id)==ChangeState.WAITING)due.add(item.id)
        }
    }
    // A throttled write may have been rejected. After the pause, read
    // the real values once without waiting for a target that may never arrive.
    fun reconcileAfterPause(){
        due.addAll(pending.keys)
        pending.clear();held=emptySet();batch=null
    }
    // Stopping a local effect needs one read, without a goal to retry.
    fun recheck(ids:Collection<String>){due.addAll(ids)}
    fun nextRead()=due.firstOrNull()
    fun dueIds()=due.toList()
    val repaintAfter:Long? get(){
        val now=clock()
        val end=pending.filterKeys{it !in held}.values.map{it.deadline}.filter{it>now}.minOrNull()?:return null
        return (end-now)/1_000_000L+1
    }
}

val Target.adjustment get()=brightness!=null || kelvin!=null || rgb!=null

// Intermediate HSV requests must keep the last local hue and level even if
// the previous packet has not been read back yet. Never publish this as a reading.
fun Thing.withLightEdit(target:Target):Thing {
    val level=target.brightness?:dimmer?.level
    val current=dimmer?.hsv
    val hsv=if(current==null)null else if(target.rgb!=null){
        val color=rgbToHsv(target.rgb)
        Hsv(color.get("h").asInt,color.get("s").asInt,level?:current.v)
    }else current.copy(v=level?:current.v)
    return copy(dimmer=dimmer?.copy(level=level,hsv=hsv),
        tone=tone.copy(hsvLevel=target.brightness?:tone.hsvLevel))
}
