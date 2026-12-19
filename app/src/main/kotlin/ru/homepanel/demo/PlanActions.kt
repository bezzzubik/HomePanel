package ru.homepanel.demo

private val Panel.snapshotKey get()=if(live)"home-"+digest(requireNotNull(cloud).activeHome) else "demo"

fun Panel.saveLayout(){
    val scope=history
    val current=scope.plan
    val key=snapshotKey
    fun save(){
        if(scope!==history || current!==scope.plan || key!=snapshotKey)return
        val ok=runCatching{actions.writeSnapshot(key,Storage.encode(current))}.getOrDefault(false)
        actions.notice(if(ok)"Копия планировки сохранена на устройстве" else "Не удалось записать копию планировки")
    }
    if(actions.readSnapshot(key)==null)save()
    else actions.confirm("Заменить сохранённую копию этого дома текущей планировкой?",::save)
}

fun Panel.restoreLayout(){
    val scope=history
    val key=snapshotKey
    val bytes=actions.readSnapshot(key)
    if(bytes==null){actions.notice("Сначала сохраните копию планировки этого дома");return}
    val stored=Storage.decode(bytes)
    if(stored==null){actions.notice("Копия повреждена. Текущий план сохранён");return}
    actions.confirm("Вернуть сохранённую планировку и расстановку? Действие можно отменить."){
        if(scope===history && key==snapshotKey){
            val next=if(live)stored.link(requireNotNull(cloud).data.values.toList()) else stored
            change(next);cam.reset()
            actions.notice("Планировка восстановлена")
        }
    }
}

private fun Panel.distanceInput(title:String,initial:Double,edit:(Double)->Plan?){
    val p=plan
    actions.input(title,decimal(initial)){text->
        if(p!==plan)return@input
        val meters=text.trim().replace(',','.').toDoubleOrNull()
        if(meters==null || !meters.isFinite() || meters<=0){
            actions.notice("Введите положительное число в метрах")
        }else {
            val next=edit(meters)
            if(next==null)actions.notice("Проверьте размер, масштаб и пересечение с другими комнатами")
            else change(next)
        }
    }
}
fun Panel.calibrateWall(){
    val edge=plan.walls.getOrNull(wallIndex)?:return
    distanceInput("Реальная длина стены, м · масштаб всего плана",plan.meters(edge.length)){
        plan.calibrate(edge.length,it)
    }
}
fun Panel.setScale(){
    distanceInput("Масштаб · сколько метров в 100 единицах плана",plan.metersPer100){plan.calibrate(100.0,it)}
}
fun Panel.roomSize(horizontal:Boolean){
    val i=room
    val b=plan.roomBounds(i)
    val title=if(horizontal)"Ширина комнаты, м" else "Глубина комнаты, м"
    distanceInput(title,plan.meters(if(horizontal)b.w else b.h)){meters->
        val n=meters*100/plan.metersPer100
        plan.resizeRoom(i,if(horizontal)n else b.w,if(horizontal)b.h else n)?.copy(dimensions=true)
    }
}
fun Panel.switchSide(){
    val d=plan.doors[door]
    change(plan.door(door,d.copy(side=(plan.doorSide(door)+1)%4,moved=true)))
}
fun Panel.flipDoor(hinge:Boolean){
    val d=plan.doors[door]
    change(plan.door(door,if(hinge)d.copy(flipHinge=!d.flipHinge) else d.copy(outward=!d.outward)))
}

fun Panel.editWallLength(){
    val edge=plan.walls.getOrNull(wallIndex)?:return
    distanceInput("Длина стены, м · изменить чертёж",plan.meters(edge.length)){meters->
        plan.setWallLength(edge,meters)?.let{(next,selected)->wallIndex=selected;next}
    }
}
