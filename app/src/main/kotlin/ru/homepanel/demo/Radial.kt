package ru.homepanel.demo

import kotlin.math.*

private const val TEAL=0x165F50
private const val CAPTION=0x47615B
private const val PEACH=0xFFE2BE
private const val COPPER=0x9C481E
private const val ICE=0xE2F0FA
private const val BLUE=0x245E83
private const val BASE=0xFAFCF9

private fun dir(angle:Double):Pt{
    val a=angle*PI/180
    return Pt(cos(a),sin(a))
}
private fun Paintboard.arcBand(origin:Pt,r:Double,start:Double,extent:Double,w:Double,a:Int,b:Int=a){
    if(extent<.01)return
    val n=ceil(extent/4).toInt()
    var p=origin+dir(start)*r
    for(i in 1..n){
        val t=i.toDouble()/n;val q=origin+dir(start+extent*t)*r
        line(p,q,if(a==b)a else interpolate(a,b,t),w);p=q
    }
}
private enum class Page { ACTIONS, MEMBERS, BRIGHT, WHITE_TEMP, HEAT, COLOR, PRESETS, EFFECTS, REMOTE, POWER, DETAILS }
private data class Petal(val id:String,val name:String,val icon:String,
    val fill:Int=MINT,val ink:Int=TEAL,val chip:Int?=null,val action:()->Unit)
private data class Touch(val id:String,val pos:Pt,val radius:Double,val box:Box?=null,val action:()->Unit){
    fun contains(q:Pt)=box?.contains(q)?: (pos.distance(q)<=radius)
}

// All overlay geometry and touch tests use the same coordinates on both platforms.
// Keep a snapshot of IDs, never a row number alone, while the inventory can refresh.
class Radial(private val panel:Panel) {
    var owner=-1
        private set
    val open get()=owner>=0
    var center=Pt(.0,.0)
        private set
    private var anchor=Pt(.0,.0)
    private var created=0L
    private var opening=false
    private var settlingTap=false
    private var lightsOnly=false
    private val controls=mutableListOf<Touch>()
    private var pressed:Touch?=null
    private var dragging=false
    private var first=Pt(.0,.0)
    private var mode=Page.ACTIONS
    private var effectChoice=LightEffect.SLOW_FIRE
    private var previewStart=0L
    private val playingHere get()=panel.live && hub?.effectOn(activeIds)==true
    val previewing get()=open && mode==Page.EFFECTS && !playingHere
    private var member:String?=null
    private var group:LampGroup?=null
    private var history:History?=null
    private var home=""
    private var key=""
    private var index=0
    private var dialAngle=0.0
    private var page=0
    private var membersPage=0
    private var options=emptyList<Double>()
    private var rgb=0
    private var colorPoint=Pt(.0,.0)
    private var target:Target?=null
    private var message=""
    private var foot=""
    private var activeIds=emptyList<String>()
    private var lamps=emptyList<Thing>()
    private var recipients=emptyList<String>()
    private var confirmedSelection=emptyList<String>()
    private val partial get()=forGroup && lamps.size<recipients.size
    private val progress get()=if(forGroup)hub?.updates?.progress(recipients) else null
    private val availability get()="Доступно "+lamps.size+" из "+recipients.size
    private var feedback=""
    private var feedbackEnd=0L
    private var scale=1.0
    private val fake=mutableMapOf<Int,Thing>()
    private val demo by lazy{practiceHouse(System.currentTimeMillis()).devices}
    private val hub get()=panel.cloud
    private val device get()=panel.plan.devices[owner]
    private val forGroup get()=group!=null && member==null
    private val selected get()=lamps.first()
    private val label get()=if(lightsOnly)"Свет · "+group!!.name else if(forGroup)group!!.name else if(member!=null)
        panel.plan.devices.firstOrNull{it.key==member}?.title?:selected.name else device.title
    private val state get()=if(panel.live)hub?.updates?.state(recipients)?:ChangeState.READY else ChangeState.READY
    private val waiting get()=state==ChangeState.WAITING
    private val controllable get()=if(panel.live)state!=ChangeState.LATE &&
        hub?.radialAllowed(activeIds,lightsOnly,display=true)==true else device.online
    private val canStopKettle get()=!forGroup && selected.kind==Kind.KETTLE && selected.power==true &&
        selected.canPower && (!panel.live || hub?.radialAllowed(activeIds)==true)
    private val lightDial get()=mode==Page.BRIGHT || mode==Page.WHITE_TEMP || mode==Page.COLOR
    private var lastValue:Target?=null
    var animating=false
        private set
    fun spot(id:String)=controls.firstOrNull{it.id==id}?.pos
    val ids get()=controls.map{it.id}
    private fun preview():Thing{
        val d=device
        val prev=fake[owner]?.takeIf{it.kind==d.kind}
        val item=prev?:demo.firstOrNull{it.kind==d.kind}?:Thing("preview-$owner",d.title,PRACTICE_HOME,"",
            if(d.kind==Kind.SOCKET)"devices.types.socket" else "devices.types.other",true,d.on,d.kind==Kind.SOCKET,null,emptyList(),null,0)
        return simulate(item.copy(name=d.title,online=d.online,power=if(item.canPower)d.on else null),null,System.currentTimeMillis())
    }
    fun show(i:Int){
        close()
        val d=panel.plan.devices.getOrNull(i)?:return
        if(d.zone<0)return
        owner=i;history=panel.history;home=hub?.activeHome.orEmpty()
        key=d.key;group=panel.plan.group(key)
        anchor=panel.cam.screen(panel.plan.where(d))
        val bounds=panel.cam.map.pad(212.0)
        if(!panel.cam.map.contains(anchor))anchor=panel.cam.map.center
        center=bounds.near(anchor)
        switch(if(group!=null)Page.MEMBERS else Page.ACTIONS,enter=true)
    }
    fun cancelGesture(){
        if(dragging && lightDial)hub?.endLightGesture()
        dragging=false;pressed=null;settlingTap=false
    }
    fun close(){
        cancelGesture()
        owner=-1;member=null;group=null;history=null;controls.clear();pressed=null
        lightsOnly=false;settlingTap=false
        animating=false;dragging=false;membersPage=0;feedback="";feedbackEnd=0L;target=null
    }
    private fun sync():Boolean{
        if(!open || history!==panel.history || panel.mode!=Mode.OVERVIEW || home!=hub?.activeHome.orEmpty())return false
        if(panel.plan.devices.getOrNull(owner)?.key!=key || panel.plan.group(key)!=group)return false
        activeIds=when{member!=null->listOf(member!!);forGroup->group!!.ids;else->listOf(key)}
        val items=if(panel.live){
            val live=hub?:return false
            activeIds.mapNotNull{live.data[it]?.let(live.updates::forMenu)}
        }else listOf(preview())
        if(items.size!=activeIds.size)return false
        val all=if(lightsOnly)items.filter{it.kind==Kind.LIGHT} else items
        recipients=all.map{it.id}
        // Keep every member on the selection page, including offline lamps.
        lamps=if(forGroup && mode!=Page.MEMBERS && panel.live)
            hub?.availableLamps(all)?.takeIf{it.isNotEmpty()}?:all else all
        return if(lightsOnly)forGroup && all.size>=2 else lamps.isNotEmpty()
    }
    private fun switch(next:Page,enter:Boolean=false){
        cancelGesture()
        lastValue=null
        opening=enter
        if(next==Page.MEMBERS)lightsOnly=false
        mode=next;page=0;controls.clear();pressed=null;dragging=false
        created=panel.clock();animating=true;feedback="";feedbackEnd=0
        if(next==Page.EFFECTS){
            previewStart=created
            if(playingHere)hub?.playing?.let{effectChoice=it}
        }
        if(!sync())close()
    }
    fun back(){
        when{
            mode!=Page.MEMBERS && mode!=Page.ACTIONS -> switch(Page.ACTIONS)
            lightsOnly -> {lightsOnly=false;switch(Page.ACTIONS)}
            member!=null -> {member=null;switch(Page.MEMBERS)}
            else -> close()
        }
    }
    fun down(p:Pt){
        if(!sync()){close();return}
        first=p
        settlingTap=opening && panel.clock()-created<100_000_000L && center.distance(p)<211
        if(settlingTap)return
        pressed=controls.lastOrNull{it.contains(p)}
        lastValue=null
        dragging=pressed==null && adjust(p,false)
        if(dragging)applyLight()
    }
    fun move(p:Pt){if(dragging && open && adjust(p,true))applyLight()}
    fun up(p:Pt){
        if(!sync()){close();return}
        if(settlingTap){settlingTap=false;return}
        if(dragging){adjust(p,true);applyLight();cancelGesture();return}
        val hit=pressed;pressed=null
        if(hit==null){close();return}
        if(hit.contains(p) && p.distance(first)<23.0 && controls.any{it.id==hit.id && it.contains(p)})hit.action()
    }
    private fun adjust(p:Pt,held:Boolean):Boolean{
        val delta=p-center
        val dist=delta.distance(Pt(0.0,0.0))
        when(mode){
            Page.COLOR -> {
                if(!held && dist>108.0)return false
                val s=min(1.0,dist/108)
                val hue=(atan2(delta.y,delta.x)*180/PI+360)%360
                colorPoint=dir(hue)*(108*s)
                rgb=hsvToRgb(hue,100*s,100.0)?:0xffffff
            }
            Page.BRIGHT,Page.WHITE_TEMP,Page.HEAT->{
                if(!held && dist !in 83.0..140.0)return false
                val a=(atan2(delta.y,delta.x)*180/PI-135+360)%360
                if(!held && a>289 && a<341)return false
                // Unwrap while held. Crossing the gap beyond 100 °C must
                // stay at the upper stop, even if the pointer crosses 0°.
                if(held && dist<48.0)return true
                dialAngle=when{
                    !held -> if(a>315)a-360 else a
                    // A fast move across the centre can skip more than half
                    // a turn. Both samples are still on the active arc.
                    a<=270 && dialAngle in 0.0..270.0 -> a
                    else -> a+360*round((dialAngle-a)/360.0)
                }
                index=(options.lastIndex*dialAngle.coerceIn(0.0,270.0)/270).roundToInt()
            }
            else -> return false
        }
        return true
    }
    private fun info(text:String){
        feedback=text;feedbackEnd=panel.clock()+1_750_000_000L;animating=true
    }
    private fun applyLight(){
        val goal=when(mode){
            Page.BRIGHT -> Target(brightness=options[index].toInt())
            Page.WHITE_TEMP -> Target(kelvin=options[index].toInt())
            Page.COLOR -> Target(rgb=rgb,preserveLevel=true)
            else -> return
        }
        if(goal==lastValue)return
        send(goal)
    }
    private fun send(goal:Target){
        if(!sync()){close();return}
        if(mode==Page.POWER && forGroup && confirmedSelection!=lamps.map{it.id}){
            switch(Page.ACTIONS);info("Состав изменился");return
        }
        val stop=goal.on==false && canStopKettle
        if(waiting && !lightDial && !stop){info("Ждём ответ устройства");return}
        if(!controllable && !stop){info("Обновите данные и проверьте доступ");return}
        if(panel.live){
            if(hub?.radialAllowed(activeIds,lightsOnly,adjust=goal.adjustment)!=true){info("Дождитесь ответа на команду");return}
            hub?.radialSend(activeIds,goal,lightsOnly,dragging && lightDial)
        }else{
            val d=device
            val result=simulate(selected,goal,System.currentTimeMillis())
            fake[owner]=result
            if(d.on!=result.power && result.power!=null)
                panel.change(panel.plan.copy(devices=panel.plan.devices.with(owner,d.copy(on=result.power))))
        }
        if(lightDial && goal.adjustment){lastValue=goal;return}
        switch(Page.ACTIONS)
        if(!panel.live || hub?.simulation==true)info("Применено в деморежиме")
    }
    private fun confirm(goal:Target,title:String,hint:String){
        confirmedSelection=lamps.map{it.id}
        target=goal;message=title;foot=hint;switch(Page.POWER)
    }
    private fun power(on:Boolean){
        val goal=Target(on=on)
        val kettle=!forGroup && selected.kind==Kind.KETTLE
        if(on && kettle)confirm(goal,"Включить чайник?","Проверьте уровень воды")
        else if(forGroup || selected.kind!=Kind.LIGHT)
            confirm(goal,if(on)"Включить?" else "Выключить?",if(partial)availability else if(lightsOnly)lampCount(lamps.size) else if(forGroup)memberCount(activeIds.size) else label)
        else send(goal)
    }
    private fun choose(page:Page,levels:List<Double>,initial:Double?){
        if(levels.isEmpty())return
        options=levels
        index=levels.indices.minByOrNull{abs(levels[it]-(initial?:levels[levels.size/2]))}?:0
        switch(page)
    }
    private fun pickColor(){
        rgb=selected.tone.rgb?:0xFF9858
        val hsv=rgbToHsv(rgb)
        colorPoint=dir(hsv.get("h").asDouble)*(1.08*hsv.get("s").asDouble)
        switch(Page.COLOR)
    }
    private fun actions():List<Petal>{
        val d=selected
        val petals=mutableListOf<Petal>()
        val enabled=waiting || controllable
        if(panel.live && !forGroup && d.hasRemote){
            if(enabled && d.remote.keys.isNotEmpty())
                petals+=Petal("remote","Пульт","remote",ICE,BLUE){switch(Page.REMOTE)}
            if(enabled)for(action in d.remote.speech){
                petals+=Petal("station:"+action.name,if(action==StationAction.COMMAND)"Команда" else "Озвучить",
                    "speaker",MINT,TEAL){hub?.stationCommand(d.id,action)}
            }
            if(d.isStation && hub?.writable==true && hub?.simulation==false && StationAction.COMMAND !in d.remote.speech)
                petals+=Petal("draft","Telegram","speaker",ICE,BLUE){hub?.stationDraft()}
            petals+=Petal("scenarios","Сценарии","devices",PEACH,COPPER){hub?.scenarioMenu()}
        }
        val on=if(forGroup)lamps.any{it.power==true} else d.power==true
        val powerAvailable=if(forGroup)groupPowerAllowed(lamps,!on) else
            d.canPower && d.power!=null && d.kind in listOf(Kind.LIGHT,Kind.KETTLE,Kind.SOCKET) &&
                !(d.kind==Kind.KETTLE && d.heatBlocked && !on)
        if((enabled || canStopKettle) && powerAvailable){
            petals+=Petal("power",if(on)"Выключить" else "Включить","power",if(on)TEAL else MINT,if(on)WHITE else TEAL){power(!on)}
            if(forGroup && lamps.any{it.power==true} && lamps.any{it.power==false} && groupPowerAllowed(lamps,true))
                petals+=Petal("allOn","Включить все","power"){power(true)}
        }
        if(forGroup && lamps.any{it.kind!=Kind.LIGHT} && lamps.any{it.kind==Kind.LIGHT}){
            val bulbs=lamps.filter{it.kind==Kind.LIGHT}
            petals+=Petal("lights","Свет","bulb",0xFFEAC1,0x985608){
                if(bulbs.size==1)member=bulbs.single().id else lightsOnly=true
                switch(Page.ACTIONS)
            }
        }
        if(enabled && lamps.all{it.kind==Kind.LIGHT}){
            val levels=commonBrightness(lamps)
            if(levels.isNotEmpty())petals+=Petal("brightness","Яркость","sun",0xFFEAC1,0x985608){
                choose(Page.BRIGHT,levels,d.dimmer?.level?.toDouble())
            }
            if(lamps.all{it.tone.colored})petals+=Petal("color","Цвет","palette",0xFFEBE8,0xB34539){pickColor()}
            commonWhites(lamps)?.let{range->
                petals+=Petal("white","Теплота","sensor",ICE,BLUE){
                    choose(Page.WHITE_TEMP,range.map{it.toDouble()},d.tone.kelvin?.toDouble()?:4500.0)
                }
            }
            if(lightPresets(lamps).isNotEmpty())petals+=Petal("presets","Пресеты","preset",0xEBE6FC,0x664A9D){switch(Page.PRESETS)}
        }
        if(panel.live && lamps.all{it.kind==Kind.LIGHT} && (playingHere || enabled && lamps.any{it.supportsEffect})){
            val active=hub?.playing?.takeIf{playingHere}
            petals+=Petal("effects",active?.shortTitle?:"Эффекты",active?.icon?:"effects",
                if(active!=null)TEAL else PEACH,if(active!=null)WHITE else COPPER){switch(Page.EFFECTS)}
        }
        if(d.kind==Kind.KETTLE && !forGroup){
            if(enabled && d.canPower && d.power!=null && !d.heatBlocked)d.heat?.let{heat->
                petals+=Petal("heat","Нагреть до…","heat",PEACH,COPPER){choose(Page.HEAT,heat.levels(),heat.setting)}
            }
            if(enabled)for(warm in d.warmChoices){
                val title=if(warm)"Удерживать" else "Снять удерж."
                petals+=Petal(if(warm)"warmOn" else "warmOff",title,"kettle",
                    if(warm)PEACH else TEAL,if(warm)COPPER else WHITE){
                    confirm(Target(keepWarm=warm),if(warm)"Включить удержание?" else "Снять удержание?",
                        if(warm)"Проверьте уровень воды" else "Нагрев управляется отдельно")
                }
            }
            val water=d.data.firstOrNull{it.type=="temperature"}?.value
            petals+=Petal("water",water?.let{"Вода "+it}?:"Вода","drop",ICE,BLUE){switch(Page.DETAILS)}
        }
        if(partial && enabled && petals.size>=2 && panel.live)
            petals+=Petal("update","Обновить","refresh"){hub?.radialRefresh(activeIds,lightsOnly);info("Обновление…")}
        if(!enabled || petals.size<2 && (forGroup || d.kind!=Kind.KETTLE)){
            if(forGroup || d.kind!=Kind.KETTLE)petals+=Petal("info","Показания","info",ICE,BLUE){switch(Page.DETAILS)}
            if(panel.live)petals+=Petal("update","Обновить","refresh"){hub?.radialRefresh(activeIds,lightsOnly);info("Запрошено обновление")}
        }
        return petals
    }
    private fun hit(id:String,pos:Pt,radius:Double,act:()->Unit){
        controls+=Touch(id,pos,radius,null,act)
    }
    private fun Paintboard.pill(id:String,text:String,x:Double,y:Double,w:Double,solid:Boolean=true,size:Double=16.0,act:()->Unit){
        val pos=center+Pt(x,y)
        val box=Box(pos.x-w/2,pos.y-22,w,44.0)
        val fill=if(solid)TEAL else 0xE6EEE9
        rect(box,22.0,if(pressed?.id==id)interpolate(fill,INK,.12) else fill)
        fitted(text,pos,w-18,size,if(solid)WHITE else INK,true,.5)
        controls+=Touch(id,pos,.0,box,act)
    }
    private fun Paintboard.navigation(){
        val pos=center+Pt(-149.0,-144.0)
        circle(pos,22.0,WHITE);icon("left",pos,24.0,TEAL)
        hit("back",pos,25.0){back()}
    }
    private fun Paintboard.caption(name:String,note:String){
        fitted(name,center+Pt(.0,154.0),234.0,19.5,INK,true,.5)
        fitted(note,center+Pt(.0,177.0),206.0,14.0,CAPTION,false,.5)
    }
    private fun Paintboard.drawCore(){
        val members=mode==Page.MEMBERS
        val groupControl=forGroup
        circle(center,46.0,if(waiting)FAINT else 0xCFE6DB)
        circle(center,42.5,if(waiting)GRAY else if(pressed?.id=="center")INK else TEAL)
        icon(when{members->"devices";groupControl->"group";else->selected.kind.icon},
            center-Pt(.0,8.0),if(groupControl)24.0 else 29.0,WHITE,1.8)
        val actionName=when{
            waiting && !groupControl->"Ждём…"
            members->"Команды"
            groupControl->"Состав"
            selected.kind==Kind.KETTLE->selected.data.firstOrNull{it.type=="temperature"}?.value?:"Вода"
            selected.kind==Kind.LIGHT && selected.power==true->selected.dimmer?.level?.let{"$it %"}?:"Вкл."
            else->selected.summary
        }
        fitted(actionName,center+Pt(.0,14.0),68.0,13.0,WHITE,true,.5)
        hit("center",center,43.0){
            if(groupControl)switch(if(members)Page.ACTIONS else Page.MEMBERS)
            else if(member!=null)back() else switch(Page.DETAILS)
        }
    }
    private fun Paintboard.ring(items:List<Petal>,members:Boolean){
        val n=items.size
        val radius=112.0
        arcBand(center,radius*scale,.0,360.0,1.8,0xDCE8E0)
        for((i,petal) in items.withIndex()){
            val angle=-90.0+360.0*i/n+if(n%2==0)180.0/n else 0.0
            val pos=center+dir(angle)*(radius*scale)
            val r=(if(pressed?.id==petal.id)23.5 else 27.5)*scale
            if(r<3.0)continue
            circle(pos+Pt(0.0,3.0),r+3,0x180C4735)
            val busy=!members && waiting && petal.id in listOf("power","allOn","heat","warmOn","warmOff","presets","effects") &&
                !(petal.id=="power" && canStopKettle)
            circle(pos,r+3.0,WHITE);circle(pos,r,if(busy)FAINT else petal.fill)
            if(petal.icon=="palette"){
                for(j in 0..5)circle(pos+dir(j*60.0)*(r*.31),r*.21,hsvToRgb(j*60.0,72.0,89.0)!!)
                circle(pos,r*.15,WHITE)
            }else icon(petal.icon,pos,r*1.03,if(busy)GRAY else petal.ink,1.8)
            if(petal.chip!=null && scale>.90){
                val dot=pos+Pt(18.0,-18.0)
                circle(dot,7.5,WHITE);circle(dot,5.5,petal.chip)
            }
            if(scale>.90){
                val width=when{n>=6->82.0;members->91.0;else->100.0}
                val tag=pos+Pt(.0,if(n>=7)35.0 else 40.0)
                fitted(petal.name,tag,width,14.2,INK,true,.5)
            }
            hit(petal.id,pos,32.0){
                if(busy)info("Ждём ответ устройства") else petal.action()
            }
        }
        if(scale>.38)drawCore()
    }
    private fun Paintboard.pager(total:Int,n:Int,which:Int,change:(Int)->Unit){
        if(total<=n)return
        val pages=(total+n-1)/n
        for(side in listOf(-1,1)){
            val c=center+Pt(side*124.0,142.0)
            circle(c,21.0,WHITE);icon(if(side<0)"left" else "right",c,21.0,TEAL)
            hit(if(side<0)"prev" else "next",c,23.0){change((which+side+pages)%pages)}
        }
    }
    private fun Paintboard.members(){
        val chunk=6
        val start=membersPage*chunk
        val items=lamps.drop(start).take(chunk).mapIndexed{i,thing->
            val actual=panel.plan.devices.firstOrNull{it.key==thing.id}?.title?:thing.name
            val text=if(lamps.count{it.name==thing.name}>1)(start+i+1).toString()+" · "+actual else actual
            val offline=thing.online!=true || hub?.updates?.state(thing.id)?.let{it!=ChangeState.READY}==true
            Petal("member:"+thing.id,text,thing.kind.icon,
                when{offline->LIGHT;thing.power==true->0xFFE5AB;else->MINT},
                when{offline->GRAY;thing.power==true->0x805000;else->TEAL},
                if(offline)GRAY else thing.tone.rgb){
                member=thing.id;switch(Page.ACTIONS)
            }
        }
        ring(items,true)
        val note=if(lamps.size>chunk)"Страница "+(membersPage+1)+" из "+((lamps.size+chunk-1)/chunk) else memberCount(lamps.size)
        if(scale>.90){
            caption(label,progress?:if(lamps.size<=chunk && lamps.all{it.kind==Kind.LIGHT})lampCount(lamps.size) else note)
            pager(lamps.size,chunk,membersPage){membersPage=it;switch(Page.MEMBERS)}
        }
    }
    private fun Paintboard.scalar(){
        val value=options[index]
        val unit=when(mode){Page.BRIGHT->"%";Page.HEAT->"°C";else->"К"}
        val title=when(mode){Page.BRIGHT->"Яркость";Page.HEAT->"Нагреть до";else->"Белый свет"}
        val frac=if(options.size>1)index.toDouble()/options.lastIndex else 1.0
        val start=when(mode){Page.BRIGHT->0xF9D990;Page.HEAT->0xF4985F;else->0xF29943}
        val stop=when(mode){Page.BRIGHT->0xEB990F;Page.HEAT->0xC23A29;else->0x5D9BDC}
        val r=112.0
        arcBand(center,r,135.0,270.0,19.0,0xE1E9E4)
        val sweep=if(mode==Page.WHITE_TEMP)1.0 else frac
        arcBand(center,r,135.0,270.0*sweep,19.0,start,interpolate(start,stop,sweep))
        val pointer=center+dir(135.0+270*frac)*r
        circle(pointer+Pt(.0,2.0),17.0,0x3300241D);circle(pointer,16.0,WHITE)
        circle(pointer,10.5,interpolate(start,stop,frac))
        icon(when(mode){Page.BRIGHT->"sun";Page.HEAT->"heat";else->"sensor"},center-Pt(.0,61.0),26.0,TEAL)
        text(title,center-Pt(.0,32.0),16.0,CAPTION,true,.5)
        fitted(decimal(value)+" "+unit,center+Pt(.0,2.0),175.0,31.0,INK,true,.5)
        for(side in listOf(-1,1)){
            val p=center+Pt(35.0*side,54.0)
            circle(p,22.0,MINT);icon(if(side<0)"minus" else "plus",p,20.0,TEAL)
            hit(if(side<0)"minus" else "plus",p,24.0){
                val next=(index+side).coerceIn(options.indices)
                if(next!=index){index=next;applyLight()}
            }
            val bound=if(side<0)options.first() else options.last()
            val end=center+Pt(92.0*side,112.0)
            text(decimal(bound),end,14.0,CAPTION,false,.5)
            hit(if(side<0)"min" else "max",end,21.0){
                index=if(side<0)0 else options.lastIndex
                applyLight()
            }
        }
        fitted(label,center-Pt(.0,156.0),190.0,19.0,INK,true,.5)
        if(mode==Page.HEAT)pill("apply","Далее",.0,145.0,158.0){
            // Touch events can run before the next frame paints the new selection.
            val degrees=options[index]
            val goal=Target(heat=degrees)
            if(goal.boil && selected.power==true)info("Сначала выключите нагрев")
            else confirm(goal,if(goal.boil)"Вскипятить до 100 °C?" else "Нагреть до "+decimal(degrees)+" °C?",
                if(goal.boil)"Кнопка «Включить» · Проверьте воду" else "Проверьте уровень воды")
        }else lightStatus(.0)
    }
    private fun Paintboard.lightStatus(x:Double){
        val note=when{
            hub?.coolingDown==true -> "Пауза Яндекса"
            dragging -> "Настраиваю…"
            partial -> availability
            progress!=null -> progress.orEmpty()
            waiting -> "Настраиваю…"
            forGroup -> "На всех лампах"
            else -> "Сразу на лампе"
        }
        fitted(note,center+Pt(x,145.0),if(x==.0)216.0 else 126.0,14.0,GRAY,false,.5)
    }
    private fun Paintboard.colors(){
        fitted(label,center-Pt(.0,157.0),197.0,19.0,INK,true,.5)
        text("Оттенок и насыщенность",center-Pt(.0,132.0),14.5,CAPTION,false,.5)
        circle(center,113.0,WHITE);spectrum(center,108.0)
        val dot=center+colorPoint
        circle(dot,13.5,0x5A12312A);circle(dot,12.0,WHITE);circle(dot,8.5,rgb)
        val pos=center+Pt(-76.0,145.0)
        circle(pos-Pt(33.0,.0),11.5,rgb)
        text(hexColor(rgb),pos+Pt(18.0,.0),15.0,INK,true,.5)
        lightStatus(66.0)
    }
    private fun Paintboard.scenes(){
        val presets=lightPresets(lamps)
        val chunk=6
        if(page*chunk>=presets.size)page=0
        text("Пресеты",center-Pt(.0,164.0),21.0,INK,true,.5)
        fitted(label,center-Pt(.0,137.0),200.0,15.0,GRAY,false,.5)
        for((i,preset) in presets.drop(page*chunk).take(chunk).withIndex()){
            val pos=center+Pt(if(i%2==0)-73.0 else 73.0,(i/2)*77.0-75.0)
            val b=Box(pos.x-68,pos.y-34,136.0,68.0)
            val id="preset:"+(page*chunk+i)
            border(b,18.0,if(pressed?.id==id)MINT else WHITE)
            val swatch=pos-Pt(.0,10.0)
            circle(swatch,15.5,FAINT);circle(swatch,14.0,preset.color)
            if(preset.native)icon("preset",swatch,17.0,INK)
            fitted(preset.name,pos+Pt(.0,16.0),122.0,14.6,INK,true,.5)
            controls+=Touch(id,pos,0.0,b){send(preset.target)}
        }
        val count=(presets.size+chunk-1)/chunk
        text(if(count>1)"Страница "+(page+1)+" из "+count else "Выберите свет",center+Pt(.0,142.0),15.0,GRAY,false,.5)
        pager(presets.size,chunk,page){page=it}
    }
    private fun Paintboard.remote(){
        val device=selected
        val keys=device.remote.keys
        val chunk=6
        if(page*chunk>=keys.size)page=0
        fitted(label,center-Pt(.0,154.0),220.0,20.0,INK,true,.5)
        fitted(if(controllable)"Пульт" else "Обновите данные",center-Pt(.0,129.0),240.0,15.5,GRAY,false,.5)
        for((i,key) in keys.drop(page*chunk).take(chunk).withIndex()){
            val id="key:"+key.type+":"+key.instance+":"+key.value
            pill(id,key.label,if(i%2==0)-81.0 else 81.0,-65.0+62*(i/2),152.0,
                controllable && !key.confirm,15.0){
                if(controllable && selected.id==device.id)hub?.pressRemote(device.id,key)
                else info("Обновите данные и проверьте доступ")
            }
        }
        val pages=(keys.size+chunk-1)/chunk
        fitted(if(keys.isEmpty())"Нет доступных кнопок" else if(pages>1)"Страница "+(page+1)+" из "+pages
            else "Одно нажатие · одна команда",center+Pt(.0,121.0),264.0,15.0,GRAY,false,.5)
        pager(keys.size,chunk,page){page=it}
    }
    private fun Paintboard.effectLights(effect:LightEffect,samples:List<LightFrame>,running:Boolean){
        val single=samples.size==1
        val gap=if(running)62.0 else 52.0
        val base=if(single){if(running)37.0 else 22.0}else if(running)20.0 else 15.0
        val origin=center-Pt(.0,if(running)42.0 else 95.0)
        val garland=!single && (effect==LightEffect.NEW_YEAR || effect==LightEffect.CHASE)
        fun wire(x:Double)=origin+Pt(x,-base*1.35-x*x*.0007)
        if(garland){
            val half=gap*samples.size/2
            for(i in 0 until 16)line(wire(half*(i/8.0-1)),wire(half*((i+1)/8.0-1)),TEAL,2.0)
        }
        for((i,sample) in samples.withIndex()){
            val glow=sample.brightness/100.0
            val radius=base*(1+.32*glow)
            val x=(i-(samples.size-1)*.5)*gap
            val pos=if(garland)wire(x)+Pt(.0,base*1.65) else origin+Pt(x,.0)
            for(j in 4 downTo 1){
                circle(pos,radius+j*base*.11,interpolate(0xFCFCF9,sample.rgb,(5-j)*.065))
            }
            if(garland)rect(Box(pos.x-5,wire(x).y,10.0,base*.7),2.5,TEAL)
            circle(pos,radius,interpolate(0x152B35,sample.rgb,.4+glow*.6))
            if(single)icon(effect.icon,pos,base*1.35,WHITE,1.55)
            else circle(pos-Pt(radius*.33,radius*.38),radius*.16,0xCCFFFFFF.toInt())
        }
    }
    private fun Paintboard.effects(){
        val live=hub?:return
        val running=playingHere
        val effect=if(running)live.playing?:return else effectChoice
        val lampsOn=live.effectLamps(activeIds,lightsOnly).map{it.id}
        val targets=if(running)activeIds.mapNotNull{live.effectPreview(it)} else emptyList()
        val count=if(targets.isEmpty())max(1,lampsOn.size) else targets.size
        val shown=min(5,count)
        val seconds=(panel.clock()-previewStart)/1e9
        val samples=List(shown){i->
            val bulb=i*count/shown
            targets.getOrNull(bulb)?:effect.frame(seconds,bulb,lampCount=count)
        }
        fitted(effect.title,center-Pt(.0,159.0),212.0,19.5,INK,true,.5)
        fitted(label,center-Pt(.0,137.0),234.0,15.5,CAPTION,false,.5)
        effectLights(effect,samples,running)
        val level=samples.first().brightness
        val stateText=when{
            !running->"Пример · $level %"
            targets.isEmpty()->"Запуск…"
            else->"Идёт эффект · $level %"
        }
        fitted(stateText,center+Pt(.0,if(running)38.0 else -60.0),290.0,16.0,TEAL,true,.5)
        if(!running)for((i,choice) in LightEffect.entries.withIndex()){
            pill("effect:"+choice.name,choice.title,if(i%2==0)-83.0 else 83.0,-23.0+47*(i/2),158.0,choice==effect,14.2){
                effectChoice=choice
                previewStart=panel.clock()
            }
        }
        val hint=when{
            running->"При остановке свет сохранится"
            live.playing!=null->"Уже запущен на другом светильнике"
            !controllable || waiting->"Проверьте доступ и состояние"
            lampsOn.isEmpty()->"Включите цветные лампы"
            else->"Выбрано · "+lampCount(lampsOn.size)
        }
        fitted(hint,center+Pt(.0,if(running)69.0 else 107.0),316.0,15.5,CAPTION,false,.5)
        val y=if(running)113.0 else 142.0
        when{
            running->pill("stopEffect","Остановить",.0,y,197.0){if(playingHere)live.stopEffect()}
            live.playing!=null->pill("stopOther","Остановить там",.0,y,206.0,false){live.stopEffect()}
            lampsOn.isEmpty() || waiting || !controllable->pill("backEffect","Назад",.0,y,158.0,false){back()}
            else->pill("startEffect","Запустить",.0,y,197.0){
                if(!live.startEffect(activeIds,lightsOnly,lampsOn,effectChoice))info("Проверьте доступность ламп")
            }
        }
        fitted("Пока панель открыта",center+Pt(.0,if(running)157.0 else 177.0),163.0,14.0,GRAY,false,.5)
    }
    private fun Paintboard.details(){
        val d=selected
        val facts=mutableListOf<Pair<String,String>>()
        if(forGroup)lamps.forEach{item->facts+=item.name to item.summary}
        else {
            facts+="Устройство" to when{d.online==true->"В сети";d.online==false->"Вне сети";else->"Нет связи"}
            if(d.kind==Kind.KETTLE)facts+="Удержание" to when{
                !d.canKeepWarm->"Недоступно"
                d.keepWarm==true->"Включено"
                d.keepWarm==false->"Выключено"
                else->"Нет данных"
            }
            facts+=d.data.map{it.name to it.value}
            if(d.lastMotion>0)facts+="Движение" to whenText(d.lastMotion)
            if(d.readAt>0)facts+="Проверено" to whenText(d.readAt)
        }
        val chunk=5
        if(page*chunk>=facts.size)page=0
        fitted(label,center-Pt(.0,144.0),204.0,19.5,INK,true,.5)
        for((i,fact) in facts.drop(page*chunk).take(chunk).withIndex()){
            val y=center.y-89+i*43
            val w=if(i==0 || i==4)132.0 else 157.0
            fitted(fact.first,Pt(center.x-w,y),w-4,15.0,GRAY)
            fitted(fact.second,Pt(center.x+w,y),w-4,15.5,INK,true,1.0)
            if(i<4)line(Pt(center.x-133,y+21),Pt(center.x+133,y+21),FAINT,1.0)
        }
        if(panel.live)pill("refresh","Обновить",.0,142.0,133.0){
            hub?.radialRefresh(activeIds,lightsOnly);info("Обновление…")
        }else pill("backDetails","Назад",.0,142.0,130.0){back()}
        pager(facts.size,chunk,page){page=it}
    }
    private fun Paintboard.confirmPanel(){
        val kettle=!forGroup && selected.kind==Kind.KETTLE
        circle(center-Pt(.0,96.0),34.0,if(kettle)PEACH else MINT)
        icon(if(kettle)"kettle" else "power",center-Pt(.0,96.0),34.0,if(kettle)COPPER else TEAL)
        fitted(label,center-Pt(.0,39.0),285.0,17.0,GRAY,true,.5)
        fitted(message,center+Pt(.0,1.0),332.0,24.0,INK,true,.5)
        fitted(foot,center+Pt(.0,39.0),301.0,16.5,CAPTION,false,.5)
        pill("cancel","Отмена",-70.0,99.0,120.0,false){back()}
        val action=when{
            target?.keepWarm==true->"Включить"
            target?.keepWarm==false->"Выключить"
            target?.boil==true->"Вскипятить"
            kettle && target?.on!=false->"Нагреть"
            else->"Да"
        }
        pill("confirm",action,68.0,99.0,132.0){target?.let{send(it)}}
    }
    fun draw(g:Paintboard){
        if(!open)return
        if(!sync()){close();return}
        if(lightDial && !dragging && state==ChangeState.LATE)switch(Page.ACTIONS)
        controls.clear()
        val now=panel.clock()
        val t=((now-created)/(if(opening)205_000_000.0 else 120_000_000.0)).coerceIn(0.0,1.0)
        val f=1-(1-t).pow(3.0)
        scale=if(opening).13+.87*f else .94+.06*f
        animating=t<1.0 || now<feedbackEnd
        val origin=if(opening)anchor+(center-anchor)*f else center
        val finalCenter=center
        center=origin
        with(g){
            clip(panel.cam.map.pad(2.0))
            rect(panel.cam.map,26.0,0x6BDEE9E0)
            if(anchor.distance(origin)>175){
                line(anchor,origin,TEAL,2.0)
                circle(anchor,9.0,WHITE);circle(anchor,5.5,TEAL)
            }
            val r=199*scale
            for(i in 4 downTo 1)circle(origin+Pt(0.0,5.0),r+i*3.1,0x090D4035)
            circle(origin,r,BASE);circle(origin,r-1,0xFCFCF9)
            if(mode==Page.MEMBERS)members()
            else if(mode==Page.ACTIONS){
                ring(actions(),false)
                val note=when{
                    hub?.coolingDown==true -> "Пауза Яндекса"
                    progress!=null -> progress.orEmpty()
                    waiting -> "Ждём ответ устройства"
                    state==ChangeState.LATE -> hub?.updates?.heatWarning(selected.id)?:"Нет подтверждения"
                    panel.live && hub?.writable==false -> "Только просмотр"
                    !forGroup && selected.online==false -> "Вне сети"
                    playingHere -> hub?.playing?.title.orEmpty()
                    !controllable -> "Обновите данные"
                    partial->availability
                    lightsOnly->lampCount(lamps.size)
                    forGroup->hub?.groupSummary(group!!).orEmpty()
                    selected.kind==Kind.KETTLE && selected.keepWarm==true ->
                        selected.heat?.setting?.let{"Удержание · "+decimal(it)+" °C"}?:selected.warmStatus
                    selected.kind==Kind.KETTLE -> selected.heat?.setting?.let{"Задано "+decimal(it)+" °C"}?:selected.summary
                    selected.kind==Kind.LIGHT && selected.power==true -> selected.tone.scene?.let(::lightSceneName)
                        ?:selected.tone.kelvin?.let{"Белый · $it К"}?:if(selected.tone.rgb!=null)"Цветной свет" else "Включено"
                    else->selected.summary
                }
                if(scale>.90)caption(label,note)
            }else if(scale>.84)when(mode){
                Page.BRIGHT,Page.WHITE_TEMP,Page.HEAT->scalar()
                Page.COLOR->colors()
                Page.PRESETS->scenes()
                Page.EFFECTS->effects()
                Page.REMOTE->remote()
                Page.DETAILS->details()
                Page.POWER->confirmPanel()
                else->Unit
            }
            if(scale>.90 && (member!=null || lightsOnly || mode!=Page.ACTIONS && mode!=Page.MEMBERS))navigation()
            if(now<feedbackEnd){
                val y=if(center.y>panel.cam.map.cy)panel.cam.map.y+18 else panel.cam.map.b-62
                val area=Box(panel.cam.map.cx-155,y,310.0,43.0)
                rect(area,21.5,INK);fitted(feedback,area.center,288.0,16.0,WHITE,true,.5)
            }
            restore()
        }
        center=finalCenter
    }
}
