package ru.homepanel.demo

private const val X=842.0
private const val W=386.0
private const val CX=1035.0
internal val effectStopButton=Box(1108.0,126.0,120.0,46.0)

private class Controls(val panel:Panel,g:Paintboard):Paintboard by g {
    val plan get()=panel.plan
    fun button(b:Box,title:String="",symbol:String="",bg:Int=LIGHT,tint:Int=INK,size:Double=18.0,act:()->Unit) {
        rect(b,15.0,bg)
        if(title=="") icon(symbol,b.center,23.0,tint)
        else {
            if(symbol!="") icon(symbol,Pt(b.cx-width(title,size,true)/2-8,b.cy),22.0,tint)
            text(title,Pt(b.cx+if(symbol=="")0.0 else 15.0,b.cy),size,tint,true,.5)
        }
        panel.hit(b,act)
    }
    fun header() {
        rect(Box(30.0,24.0,50.0,50.0),16.0,GREEN)
        icon("home",Pt(55.0,49.0),29.0,WHITE,2.1)
        fitted(if(panel.live)panel.cloud?.title?:"Мой дом" else "Мой дом",Pt(96.0,49.0),239.0,29.0,INK,true)
        panel.hit(Box(25.0,12.0,305.0,74.0)){panel.actions.settings()}
        val titles=listOf("Обзор","Устройства","Планировка")
        val icons=listOf("home","devices","plan")
        val widths=listOf(150.0,200.0,210.0)
        var x=360.0
        rect(Box(x-5,18.0,570.0,62.0),21.0,0xE7ECE6)
        for(i in titles.indices){
            val on=panel.mode.ordinal==i
            button(Box(x,23.0,widths[i],52.0),titles[i],icons[i],if(on)WHITE else 0xE7ECE6,if(on)GREEN else GRAY){panel.select(Mode.values()[i])}
            x+=widths[i]
        }
        val connected=panel.live && panel.cloud?.simulation!=true
        val badge=Box(963.0,26.0,107.0,46.0)
        rect(badge,16.0,if(connected)MINT else 0xF9EACE)
        val title=if(!connected)"Демо" else if(panel.cloud?.writable==true)"Контроль" else "Просмотр"
        text(title,badge.center,15.0,if(connected)GREEN else 0x835418,true,.5)
        button(Box(1082.0,22.0,168.0,54.0),"Яндекс","cloud",if(connected)GREEN else INK,WHITE){panel.yandex()}
        border(Box(814.0,100.0,442.0,676.0),26.0,WHITE)
    }
    fun devices(){
        val edit=panel.mode==Mode.DEVICES
        val list=plan.devices
        val rows=panel.listRows
        val lit=list.count{it.kind==Kind.LIGHT && it.online && it.on && it.zone>=0}
        text(if(edit)"Расстановка" else "Устройства",Pt(X,150.0),28.0,INK,true)
        val live=panel.live
        val playing=panel.cloud?.playing
        val summary=when{
            edit && panel.free>0->"Не на плане · "+panel.free+"   ›"
            edit->"Глаз скрывает значок с плана"
            live->panel.cloud?.status.orEmpty()
            else->list.count{it.online}.toString()+" в сети  ·  "+list.count{!it.online}+" вне сети"
        }
        fitted(summary,Pt(X,185.0),if(edit)292.0 else 337.0,17.0,if(edit && panel.free>0)GREEN else GRAY)
        if(edit && panel.free>0)panel.hit(Box(X,166.0,236.0,34.0)){panel.unplaced()}
        if(edit && live)button(Box(1050.0,126.0,110.0,46.0),"Группы",bg=MINT,tint=GREEN,size=16.0){panel.cloud?.groupsMenu()}
        if(edit)button(Box(1168.0,126.0,60.0,54.0),symbol=if(live)"move" else "plus",bg=GREEN,tint=WHITE){
            if(live)panel.unplaced() else if(plan.rooms.isEmpty())panel.actions.notice("Сначала добавьте комнату в планировке") else{
                panel.newRoom=list.getOrNull(panel.deviceIndex)?.let{plan.room(it.zone).coerceAtLeast(0)}?:0
                panel.adding=true
            }
        }
        else if(playing!=null){
            button(effectStopButton,"Стоп",playing.icon,0xFFE6C9,0x923819,16.0){panel.cloud?.stopEffect()}
        }else {circle(Pt(1204.0,150.0),22.0,MINT);text(rows.size.toString(),Pt(1204.0,150.0),20.0,GREEN,true,.5)}
        if(rows.isEmpty() && !edit && list.isNotEmpty()) {
            icon("eyeOff",Pt(CX,339.0),52.0,GRAY)
            text("Все значки скрыты",Pt(CX,399.0),22.0,INK,true,.5)
            text("Выберите, что показать на плане",Pt(CX,435.0),17.0,GRAY,false,.5)
            button(Box(X,486.0,W,56.0),"Открыть устройства","devices",GREEN,WHITE){panel.select(Mode.DEVICES)}
            return
        }
        if(list.isEmpty()) {
            icon("devices",Pt(CX,349.0),48.0,GREEN)
            text("На плане пока пусто",Pt(CX,406.0),21.0,INK,true,.5)
            button(Box(X,455.0,W,56.0),if(live)"Обновить список" else "Добавить устройство",if(live)"refresh" else "plus",GREEN,WHITE){
                if(live)panel.cloud?.refresh(true)
                else if(plan.rooms.isEmpty()){panel.select(Mode.PLAN);panel.select(Tool.ROOM);panel.addRoom()}
                else{panel.select(Mode.DEVICES);panel.adding=true}
            }
            return
        }
        val area=panel.viewport;val step=panel.step
        val top=panel.motion.offset
        val start=(top/step).toInt()
        clip(area)
        for(j in start until rows.size){
            val y=area.y+j*step-top+step*.5
            if(y-step*.5>=area.b)break
            val i=rows[j];val d=list[i];val group=plan.group(d.key)
            val b=Box(X-9,y-step*.47,W+14,step*.94)
            val chosen=edit && i==panel.device
            if(chosen || !edit && panel.radial.owner==i)rect(b,16.0,MINT)
            if(!edit && j>0)line(Pt(X+65,y-step/2),Pt(X+W,y-step/2),0xE8EEE9,1.0)
            val state=panel.stateOf(d)
            deviceBadge(panel.visual(d),Pt(X+25,y),22.5,waiting=state==ChangeState.WAITING)
            fitted(plan.title(d),Pt(X+64,y-11),if(edit)243.0 else 194.0,18.5,INK,true)
            val t=panel.remote(d)
            val where=if(group!=null)panel.roomText(d)+" · "+if(group.ids.all{id->panel.cloud?.data?.get(id)?.kind==Kind.LIGHT})lampCount(group.ids.size) else memberCount(group.ids.size) else if(d.zone<0 && !t?.room.isNullOrBlank()) "Не на плане · "+t.room else panel.roomText(d)
            fitted(where,Pt(X+64,y+13),211.0,15.5,if(d.zone<0)0x996222 else GRAY)
            if(edit){
                val eye=Pt(X+W-27,y)
                circle(eye,21.5,if(chosen)WHITE else if(d.zone<0)0xF9EEE2 else LIGHT)
                icon(if(d.zone>=0)"eye" else "eyeOff",eye,24.0,if(d.zone>=0)GREEN else 0x9E6331)
            } else if(live){
                val value=when{
                    state==ChangeState.WAITING->group?.let{panel.cloud?.updates?.progress(it.ids,true)}?:"Ждём…"
                    state==ChangeState.LATE->"Проверить"
                    playing!=null && panel.cloud?.effectOn(group?.ids?:listOf(d.key))==true->playing.shortTitle
                    group!=null->panel.cloud?.groupSummary(group)?:"—"
                    t==null || t.error.isNotBlank()->"Нет данных"
                    t.readAt==0L->"Запрос…"
                    !t.fresh(System.currentTimeMillis())->"Устарело"
                    else->t.summary
                }
                fitted(value,Pt(X+W-23,y),96.0,15.5,if(t?.online==true)GREEN else GRAY,true,1.0)
                icon("right",Pt(X+W-5,y),17.0,GRAY)
            } else if(d.kind in listOf(Kind.SENSOR,Kind.OTHER,Kind.REMOTE,Kind.STATION)){
                text("Демо",Pt(X+W-4,y),16.0,GRAY,true,1.0)
            } else if(!d.online || d.kind==Kind.MOTION) {
                text(if(!d.online)"Вне сети" else "Тихо",Pt(X+W-4,y),16.0,if(!d.online) GRAY else 0x306C9A,true,1.0)
            } else {
                val sw=Box(X+W-59,y-16,56.0,32.0)
                rect(sw,16.0,if(d.on)GREEN else 0xDCE4E0)
                circle(Pt(if(d.on)sw.r-16 else sw.x+16,y),12.0,WHITE)
            }
            panel.hit(b){if(edit)panel.device=i else panel.pickOnMap(i)}
            if(edit)panel.hit(Box(X+W-55,y-29,56.0,58.0)){panel.toggleVisibility(i)}
            else if(live)panel.hit(Box(X+W-41,y-29,49.0,58.0)){panel.toggle(i)}
        }
        if(panel.motion.canScroll){
            rect(Box(1237.0,area.y,4.0,area.h),2.0,LIGHT)
            rect(Box(1236.0,area.y+panel.motion.knobPos,6.0,panel.motion.knob),3.0,0x88ADA1)
        }
        restore()
        if(edit){
            if(live){
                button(Box(X,571.0,180.0,42.0),"Сетка "+if(panel.snapDevices)"вкл." else "выкл.",bg=if(panel.snapDevices)MINT else LIGHT,tint=GREEN,size=15.0){panel.snapDevices=!panel.snapDevices}
                button(Box(1032.0,571.0,196.0,42.0),if(panel.free==rows.size)"Разместить" else "Скрыть все",if(panel.free==rows.size)"plus" else "eyeOff",LIGHT,GREEN,15.0){if(panel.free==rows.size)panel.unplaced() else panel.hideAll()}
            }else
            button(Box(942.0,571.0,154.0,42.0),if(panel.snapDevices)"Сетка включена" else "Без сетки",bg=if(panel.snapDevices)MINT else LIGHT,tint=GREEN,size=15.0){panel.snapDevices=!panel.snapDevices}
            val chosen=list[panel.deviceIndex]
            if(live){
                button(Box(X,626.0,118.0,50.0),if(plan.group(chosen.key)!=null)"Состав" else "Имя","edit",LIGHT,GREEN,15.0){panel.renameDevice()}
                button(Box(970.0,626.0,124.0,50.0),"Комната","move",LIGHT,GREEN,15.0){panel.placement()}
                button(Box(1104.0,626.0,124.0,50.0),"Карточка","info",MINT,GREEN,15.0){panel.toggle(panel.deviceIndex)}
            }else{
                button(Box(X,626.0,130.0,50.0),"Имя","edit",LIGHT,GREEN){panel.renameDevice()}
                button(Box(982.0,626.0,178.0,50.0),"Комната","move",MINT,GREEN){panel.placement()}
                button(Box(1170.0,626.0,58.0,50.0),symbol="trash",bg=0xFCEDE8,tint=RED){panel.deleteDevice()}
            }
            done()
        } else {
            if(rows.size<=6)text(if(live)"Нажмите на значок для управления" else if(lit>0)"Свет включён · "+lit else "Весь свет выключен",Pt(X,655.0),17.0,GRAY)
            if(live){
                button(Box(X,695.0,181.0,56.0),"Группы","group",MINT,GREEN,16.0){panel.cloud?.groupsMenu()}
                button(Box(X+192,695.0,194.0,56.0),"Обновить","refresh",GREEN,WHITE,17.0){panel.cloud?.refresh(true)}
            }
            else if(lit>0)button(Box(X,695.0,W,56.0),"Выключить весь свет","power",GREEN,WHITE){panel.switchAllOff()}
            else button(Box(X,695.0,W,56.0),"Расставить устройства","devices",GREEN,WHITE){panel.select(Mode.DEVICES)}
        }
    }
    fun add(){
        text("Новое устройство",Pt(X,151.0),25.0,INK,true)
        button(Box(1182.0,126.0,46.0,46.0),symbol="close"){panel.adding=false}
        text("Тип устройства",Pt(X,210.0),17.0,GRAY,true)
        // Remotes and speakers require capabilities from a connected home.
        for((i,kind) in Kind.entries.filterNot{it==Kind.REMOTE || it==Kind.STATION}.withIndex()){
            val active=panel.newKind==kind
            val b=Box(X+(i%2)*198,236.0+(i/2)*93,188.0,82.0)
            border(b,16.0,if(active)MINT else WHITE,if(active)GREEN else FAINT,1.5)
            val c=if(active) GREEN else INK
            icon(kind.icon,Pt(b.cx,b.y+25),27.0,c)
            text(kind.title,Pt(b.cx,b.y+58),16.0,c,true,.5)
            panel.hit(b){panel.newKind=kind}
        }
        text("Комната",Pt(X,546.0),17.0,GRAY,true)
        chooser(598.0,plan.rooms[panel.newRoom]){panel.newRoom=(panel.newRoom+it+plan.rooms.size)%plan.rooms.size}
        text("Или коснитесь комнаты на плане",Pt(X,656.0),17.0,GRAY)
        button(Box(X,695.0,W,56.0),"Добавить на план","plus",GREEN,WHITE){panel.addDevice()}
    }
    fun chooser(y:Double,name:String,change:(Int)->Unit) {
        button(Box(X,y-25,48.0,50.0),symbol="left"){change(-1)}
        fitted(name,Pt(CX,y),W-105,18.0,INK,true,.5)
        button(Box(X+W-48,y-25,48.0,50.0),symbol="right"){change(1)}
    }
    fun adjust(y:Double,label:String,less:String,more:String,act:(Int)->Unit){
        text(label,Pt(X,y),17.0,INK,true)
        button(Box(1107.0,y-25,55.0,50.0),symbol=less,bg=MINT,tint=GREEN){act(-1)}
        button(Box(1173.0,y-25,55.0,50.0),symbol=more,bg=MINT,tint=GREEN){act(1)}
    }
    fun done()=button(Box(X,695.0,W,56.0),"Готово","check",GREEN,WHITE){panel.select(Mode.OVERVIEW)}
    fun planFooter(){
        button(Box(X,638.0,W,45.0),"Вернуть исходный план",bg=WHITE,tint=GRAY,size=16.0){panel.resetPlan()}
        button(Box(X,695.0,126.0,56.0),"Сохранить",bg=MINT,tint=GREEN,size=16.0){panel.saveLayout()}
        button(Box(978.0,695.0,116.0,56.0),"Открыть",bg=LIGHT,tint=GREEN,size=16.0){panel.restoreLayout()}
        button(Box(1104.0,695.0,124.0,56.0),"Готово","check",GREEN,WHITE,16.0){panel.select(Mode.OVERVIEW)}
    }
    fun floor(){
        text("Планировка",Pt(X,151.0),27.0,INK,true)
        val part=panel.tool==Tool.DIVIDER
        button(Box(1040.0,125.0,188.0,49.0),"Перегородки","plan",if(part)GREEN else MINT,if(part)WHITE else GREEN,16.0){panel.select(Tool.DIVIDER)}
        val tabs=listOf("Стены","Проёмы","Комнаты")
        for((i,title) in tabs.withIndex()){
            val on=panel.tool.ordinal==i
            button(Box(X+i*131,196.0,124.0,50.0),title,bg=if(on)GREEN else LIGHT,tint=if(on)WHITE else GRAY,size=17.0){panel.select(Tool.values()[i])}
        }
        planFooter()
        if(plan.rooms.isEmpty()){
            icon("plan",Pt(CX,334.0),52.0,GREEN)
            text("На плане пока нет комнат",Pt(CX,400.0),21.0,INK,true,.5)
            button(Box(X,458.0,W,55.0),"Добавить комнату","plus",MINT,GREEN){
                panel.select(Tool.ROOM);panel.addRoom()
            }
            return
        }
        val wall=panel.tool==Tool.WALL
        val edges=plan.walls
        val idx=if(wall)panel.index.coerceAtMost(edges.lastIndex) else panel.index
        if(part){
            text("Тяните за ручку на линии.",Pt(X,292.0),18.0,GRAY)
            val d=plan.dividers.getOrNull(idx)
            if(d!=null) {
                chooser(353.0,(idx+1).toString()+" · "+plan.rooms[plan.room(d.zone)]){panel.choose((idx+it+panel.count)%panel.count)}
                adjust(423.0,"Длина · "+plan.measure(d.segment(plan.zones[d.zone]).length),"minus","plus"){n->panel.changeDivider{it.copy(size=(it.size+.1*n).coerceIn(.2,1.0))}}
                button(Box(X,473.0,179.0,52.0),"Повернуть",bg=LIGHT,tint=GREEN){panel.changeDivider{it.copy(vertical=!it.vertical)}}
                button(Box(X+190,473.0,196.0,52.0),if(d.gap)"Убрать проём" else "С проёмом",bg=LIGHT,tint=GREEN){panel.changeDivider{it.copy(gap=!it.gap)}}
            }
            button(Box(X,557.0,304.0,54.0),"Добавить перегородку","plus",MINT,GREEN,17.0){panel.addDivider()}
            if(d!=null)button(Box(1159.0,557.0,69.0,54.0),symbol="trash",bg=0xFCEDE8,tint=RED){panel.removeDivider()}
            return
        }
        val title=when(panel.tool){
            Tool.WALL->{
                val a=edges[idx].axis
                if(a<12)wallNames[a] else plan.rooms[plan.room((a-12)/4)]+" · "+edgeNames[a%4]
            }
            Tool.DOOR->if(plan.entry(idx))"Вход" else plan.rooms[plan.doorRoom(idx)]
            Tool.ROOM->plan.rooms[idx]
            Tool.DIVIDER->return
        }
        if(panel.tool==Tool.DOOR){
            val side=edgeNames[plan.doorSide(idx)]
            button(Box(X,262.0,W,50.0),"Сменить стену · $side","door",MINT,GREEN,17.0){panel.switchSide()}
        }else{
            val guide=if(wall)"Тяните стену или задайте масштаб" else "Тяните комнату, за угол меняйте размер"
            fitted(guide,Pt(X,285.0),W,17.0,GRAY)
        }
        chooser(349.0,title){panel.choose((idx+it+panel.count)%panel.count)}
        if(panel.tool==Tool.ROOM){
            val b=plan.roomBounds(idx)
            button(Box(X,389.0,187.0,48.0),"Ширина · "+plan.measure(b.w),bg=LIGHT,tint=GREEN,size=15.0){panel.roomSize(true)}
            button(Box(1040.0,389.0,188.0,48.0),"Глубина · "+plan.measure(b.h),bg=LIGHT,tint=GREEN,size=15.0){panel.roomSize(false)}
            button(Box(X,448.0,W,53.0),"Переименовать","edit",MINT,GREEN){panel.renameRoom()}
            button(Box(X,516.0,270.0,55.0),"Добавить комнату","plus",LIGHT,GREEN,17.0){panel.addRoom()}
            button(Box(1122.0,516.0,106.0,55.0),"Удалить",bg=0xFCEDE8,tint=RED,size=16.0){panel.removeRoom()}
            text("Кнопка «−» уменьшает весь план",Pt(X,606.0),16.0,GRAY)
        }else if(wall){
            val edge=edges[idx]
            adjust(414.0,"Сдвинуть стену",if(edge.vertical)"left" else "up",if(edge.vertical)"right" else "down"){panel.nudge(it)}
            button(Box(X,454.0,183.0,51.0),"Длина · "+plan.measure(edge.length),bg=MINT,tint=GREEN,size=16.0){panel.editWallLength()}
            button(Box(1036.0,454.0,192.0,51.0),"Масштаб по стене",bg=MINT,tint=GREEN,size=16.0){panel.calibrateWall()}
            button(Box(X,515.0,W,49.0),"100 ед. плана = "+plan.measure(100.0),bg=LIGHT,tint=GREEN,size=17.0){panel.setScale()}
            button(Box(X,575.0,W,49.0),if(plan.dimensions)"Скрыть размеры" else "Показать размеры",
                if(plan.dimensions)"eyeOff" else "eye",LIGHT,GREEN,17.0){panel.change(plan.copy(dimensions=!plan.dimensions))}
        }else{
            val d=plan.doors[idx]
            if(d.visible){
                val edge=plan.gates[idx]
                val start=plan.entry(idx)!=d.flipHinge
                val hinge=if(edge.vertical){if(start)"сверху" else "снизу"}else{if(start)"слева" else "справа"}
                button(Box(X,386.0,189.0,48.0),"Петли · $hinge",bg=LIGHT,tint=GREEN,size=16.0){panel.flipDoor(true)}
                button(Box(1042.0,386.0,186.0,48.0),if(d.outward)"Наружу" else "Внутрь",bg=LIGHT,tint=GREEN,size=16.0){panel.flipDoor(false)}
                adjust(468.0,"Сдвинуть проём",if(edge.vertical)"up" else "left",if(edge.vertical)"down" else "right"){panel.nudge(it)}
                adjust(533.0,"Ширина · "+plan.measure(edge.opening(d).length),"minus","plus"){panel.width(it)}
            }
            button(Box(X,if(d.visible)580.0 else 448.0,W,47.0),if(d.visible)"Закрыть проём" else "Добавить проём","door",LIGHT,INK,17.0){panel.hideDoor()}
        }
    }
}
fun Panel.drawControls(g:Paintboard){
    with(Controls(this,g)){
        header()
        when{adding->add();mode==Mode.PLAN->floor();else->devices()}
    }
}
