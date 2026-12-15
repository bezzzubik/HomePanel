package ru.homepanel.demo

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ScheduledFuture
import javax.net.ssl.SSLException

// UI callbacks always run on the platform's main thread. The ticket invalidates every
// previous login, home selection and polling loop, even if an old HTTP call is still pending.
interface Platform:Actions {
    fun ui(task:()->Unit)
    fun redraw()
    fun client():String
    fun rememberClient(value:String)
    fun open(url:String):Boolean
    fun code(url:String,receive:(String)->Unit)
    fun session():Session?
    fun persist(value:Session?)
    fun readPlan(home:String):Plan?
    fun storePlan(home:String,plan:Plan)
    fun lastHome():String
    fun selectHome(id:String)
    fun promptId(value:String,done:(String)->Unit)
    fun pickLevel(choice:LevelChoice,done:(Double)->Unit){
        input(choice.title+" · "+choice.hint,decimal(choice.steps[choice.start])){
            val n=choice.parse(it)
            if(n!=null)done(n) else notice("Проверьте диапазон и шаг")
        }
    }
    fun pickColor(initial:Int,done:(Int)->Unit){
        input("Цвет · #RRGGBB",hexColor(initial)){raw->
            val n=parseHex(raw)
            if(n!=null)done(n) else notice("Введите цвет в формате #RRGGBB")
        }
    }
    fun pickLights(name:String,choices:List<LampOption>,done:(String,List<String>)->Unit)
}

class Hub(private val panel:Panel,private val host:Platform,private val api:Yandex=Yandex()) {
    private val worker=ScheduledThreadPoolExecutor(1){r->Thread(r,"HomePanel-IO").apply{isDaemon=true}}
    private var timer:ScheduledFuture<*>?=null
    @Volatile private var ticket=0L
    @Volatile private var closed=false
    @Volatile private var active=false
    var simulation=false
        private set
    private var session:Session?=null
    private var homes=emptyList<Home>()
    private var current:Home?=null
    private var pending=false
    val updates=DeviceUpdates{panel.clock()}
    private var blockedUntil=0L
    private var cursor=0
    private var nextInventory=0L
    private var lastPass=0L
    private var waiting:Login?=null
    val data=linkedMapOf<String,Thing>()
    val activeHome get()=current?.id.orEmpty()
    val writable get()=session?.write==true
    val title get()=current?.name?:"Мой дом"
    var status="Деморежим"
        private set
    var syncing=false
        private set
    private fun now()=System.currentTimeMillis()
    init {panel.cloud=this}
    private fun paint(){if(!closed)host.redraw()}
    private fun cancelWork(){
        ticket++;timer?.cancel(false);syncing=false;pending=false
        resetLights()
    }
    fun close(){closed=true;cancelWork();updates.clear();worker.shutdownNow();session=null;waiting=null}
    fun visible(isVisible:Boolean) {
        if(closed)return
        active=isVisible;timer?.cancel(false)
        if(!active){trackingSlider=false;if(lighting)cancelWork()}
        if(active && simulation){syncPractice();return}
        if(active && session!=null && !pending && !syncing)schedule(400)
    }
    fun start() {
        active=true
        val s=runCatching{host.session()}.getOrNull()?:return
        if(s.expired(now())){runCatching{host.persist(null)};host.notice("Войдите в Яндекс заново");return}
        session=s;refresh()
    }
    private fun schedule(delay:Long){
        timer?.cancel(false)
        if(!active || session==null || closed || simulation)return
        val t=ticket
        timer=worker.schedule({host.ui{
            if(t==ticket && active && !closed && !pending && !syncing){
                when{
                    blockedUntil>now()->schedule(blockedUntil-now()+200)
                    updates.nextRead()!=null->verifyChange(updates.nextRead()!!)
                    current==null || now()>=nextInventory->refresh()
                    else->next()
                }
            }
        }},delay.coerceAtLeast(150),TimeUnit.MILLISECONDS)
    }
    private fun <T> task(block:()->T,result:(T)->Unit,fail:(Throwable)->Unit){
        val t=ticket
        worker.execute{
            if(closed || ticket!=t)return@execute
            val response=runCatching(block)
            host.ui{if(!closed && ticket==t)response.fold(result,fail)}
        }
    }
    private fun error(e:Throwable):String=when(e){
        is Problem->e.reason
        is SSLException->"Не удалось проверить защищённое соединение"
        is java.net.SocketTimeoutException->"Яндекс не ответил вовремя"
        is java.io.IOException->"Нет связи с Яндексом"
        else->"Не удалось обработать ответ"
    }
    private fun failed(e:Throwable,notify:Boolean=false,onMap:Boolean=false){
        syncing=false;pending=false
        val msg=error(e)
        if(e is Problem && e.status==401){
            logout(!onMap)
            if(onMap){status=msg;paint()}else host.notice(msg)
            return
        }
        if(e is Problem && e.status==429)blockedUntil=now()+90_000
        status=msg
        if(notify)host.notice(msg)
        paint()
        if(session!=null)schedule(if(blockedUntil>now())90_000 else 30_000)
    }
    private fun logout(notify:Boolean=true) {
        cancelWork();updates.clear();current=null;data.clear();homes=emptyList();session=null;waiting=null
        if(!simulation)runCatching{host.persist(null)}.onFailure{if(notify)host.notice("Не удалось удалить доступ. Отзовите его в Яндекс ID.")}
        simulation=false;status="Деморежим";panel.display(null);paint()
    }
    fun menu(){
        if(simulation){
            host.menu("Тестовый дом","Все команды выполняются локально. Аккаунт Яндекса не подключён.",listOf("Группы устройств","Выйти из тестового дома")){
                if(it==0)groupsMenu() else logout()
            }
            return
        }
        val available=session!=null
        if(!available) {
            val options=mutableListOf("Подключить · только просмотр","Подключить с управлением","Регистрация приложения в Яндексе","Войти по OAuth-токену","Тестовый дом · без аккаунта")
            if(waiting!=null)options.add("Ввести полученный код")
            host.menu("Дом с Алисой","Для входа нужен Client ID приложения с доступом к API. Вводите пароль только на сайте Яндекса.",options){
                when(it){
                    0,1->begin(it==1)
                    2->if(!host.open("$AUTH/client/new/"))host.notice("Откройте oauth.yandex.ru/client/new/ в браузере")
                    3->tokenLogin()
                    4->openPractice()
                    else->waiting?.let{login->requestCode(login)}
                }
            }
            return
        }
        val mode=if(writable)"Просмотр и управление" else "Только просмотр"
        val options=mutableListOf("Обновить список и состояния","Выбрать дом",if(writable)"Войти только для просмотра" else "Разрешить управление","Отключить и вернуться в деморежим")
        host.menu("Яндекс · "+title,mode+"\n"+status+"\nОбновление на открытой панели",options){
            when(it){
                0->refresh(true)
                1->if(homes.isEmpty())refresh(true) else chooseHome()
                2->begin(!writable)
                3->host.confirm("Удалить токен с панели? Расстановка сохранится. Полностью отозвать доступ можно в Яндекс ID."){logout()}
            }
        }
    }
    private fun begin(write:Boolean){
        if(pending)return
        host.promptId(host.client()){raw->
            val client=raw.trim()
            if(!client.matches(Regex("[a-zA-Z0-9_-]{8,100}"))){host.notice("Проверьте Client ID приложения");return@promptId}
            host.rememberClient(client)
            val login=Login(client,write)
            waiting=login
            requestCode(login)
        }
    }
    private fun requestCode(login:Login) {
        host.code(login.url){raw->
            if(waiting!==login || closed || pending)return@code
            val code=try{confirmationCode(raw)}catch(e:Problem){host.notice(e.reason);return@code}
            cancelWork();pending=true;status="Вход в Яндекс…";paint()
            task({api.exchange(login,code)},{s->
                pending=false;waiting=null
                runCatching{host.persist(s)}.onFailure{
                    runCatching{host.persist(null)}
                    host.notice("Не удалось сохранить доступ. Вход действует до закрытия.")
                }
                updates.clear();current=null;data.clear();homes=emptyList();panel.display(null)
                session=s;blockedUntil=0;refresh(true)
            },{e->waiting=null;pending=false;status=error(e);host.notice(status);paint();schedule(5000)})
        }
    }
    fun openPractice() {
        if(pending || session!=null || closed)return
        cancelWork();waiting=null;blockedUntil=0
        val h=practiceHouse(now())
        simulation=true;session=Session("",true,0)
        current=h;homes=listOf(h);data.clear();h.devices.forEach{data[it.id]=it}
        val saved=host.readPlan(PRACTICE_HOME)
        val base=(saved?:panel.template).link(h.devices)
        val layout=if(saved!=null)base else base.grouped(null,"Люстра",h.devices.take(5).map{it.id})?:base
        panel.display(layout){host.storePlan(PRACTICE_HOME,it)}
        status="Учебные данные · без сети";paint()
    }
    private fun tokenLogin(){
        host.menu("Вход по OAuth-токену","Только для готового access_token. Код подтверждения вводится через обычное подключение.",
            listOf("Только просмотр","С управлением")){index->
            host.code(""){raw->
                if(session!=null || pending || closed)return@code
                val token=raw.trim()
                if(token.isBlank() || token.any{it.code !in 33..126} || token.contains("://") ||
                    token.startsWith("access_token=") || token.startsWith("#")){
                    host.notice("Вставьте только значение access_token");return@code
                }
                val s=Session(token,index==1,0)
                cancelWork();pending=true;waiting=null
                task({api.homes(s)},{list->
                    pending=false;session=s;blockedUntil=0
                    runCatching{host.persist(s)}.onFailure{host.notice("Вход действует до закрытия")}
                    inventory(list)
                },{failed(it,true)})
            }
        }
    }
    private fun inventory(list:List<Home>){
        syncing=false;homes=list
        val key=current?.id?:host.lastHome()
        val found=homes.firstOrNull{it.id==key}
        if(found!=null)attach(found)
        else if(list.size==1)attach(list.first())
        else {status="Выберите дом";chooseHome();paint()}
    }
    private fun syncPractice(){
        if(!simulation)return
        data.replaceAll{_,d->d.copy(readAt=now())}
        status="Учебные данные · без сети";paint()
    }
    fun refresh(manual:Boolean=false){
        if(simulation){syncPractice();return}
        val s=session?:return
        if(pending || closed)return
        if(blockedUntil>now()){if(manual)host.notice("Яндекс ограничил частоту. Повторим автоматически.");schedule(blockedUntil-now());return}
        cancelWork();syncing=true;status="Загрузка устройств…";paint()
        task({api.homes(s)},::inventory,{e->nextInventory=now()+30_000;failed(e,manual)})
    }
    private fun chooseHome() {
        host.menu("Выберите дом","На плане будет только выбранный дом",homes.map{it.name+"  ·  "+it.devices.size}){i->
            homes.getOrNull(i)?.let{attach(it)}
        }
    }
    private fun attach(h:Home) {
        if(closed || pending || session==null)return
        if(panel.interacting){
            val t=ticket
            worker.schedule({host.ui{if(t==ticket)attach(h)}},250,TimeUnit.MILLISECONDS)
            return
        }
        cancelWork()
        if(h.devices.size>1024){failed(Problem("Более 1024 устройств в одном доме"),true);return}
        val same=current?.id==h.id
        if(!same)updates.clear() else updates.forget(data.keys-h.devices.map{it.id}.toSet())
        val prev=if(same)data.toMap() else emptyMap()
        val base=if(same)panel.plan else host.readPlan(h.id)?:panel.template
        val layout=base.link(h.devices)
        current=h;host.selectHome(h.id)
        data.clear()
        for(d in h.devices) {
            val cached=prev[d.id]
            data[d.id]=if(cached==null)d else cached.copy(name=d.name,room=d.room)
        }
        if(!same || layout!=panel.plan){
            panel.display(layout){host.storePlan(h.id,it)}
            host.storePlan(h.id,layout)
        }
        nextInventory=now()+300_000;cursor=0
        if(data.isEmpty()){status="В этом доме нет устройств";schedule(60_000);paint()}
        else {status="Проверка состояний…";paint();next()}
    }
    private fun next(){
        val h=current;val s=session
        if(!active || pending || closed || s==null || syncing || simulation)return
        if(h==null || h.devices.isEmpty()){schedule(60_000);return}
        if(cursor>=h.devices.size)cursor=0
        val id=h.devices[cursor++].id
        val item=data[id]?:return
        syncing=true
        task({api.detail(s,item)},{fresh->
            data[id]=fresh;updates.observe(fresh);finishPass(h)
        },{e->
            data[id]=item.copy(error=error(e),online=null)
            if(e is Problem && e.status in listOf(401,429,403))failed(e)
            else if(e is java.io.IOException){data.replaceAll{_,d->d.copy(error=error(e),online=null)};cursor=0;failed(e)}
            else finishPass(h)
        })
    }
    // Retry reads of changed devices only. Never replay a power or heat request.
    private fun verifyChange(id:String){
        val s=session?:return
        val item=data[id]
        if(item==null){updates.forget(listOf(id));schedule(350);return}
        syncing=true
        task({api.detail(s,item)},{fresh->
            syncing=false
            data[id]=fresh;updates.observe(fresh)
            status=when {
                updates.nextRead()!=null -> "Проверяю состояние…"
                updates.state(id)==ChangeState.LATE -> updates.heatWarning(id)?:"Изменение не подтверждено"
                else -> "Обновлено "+whenText(now()).takeLast(8)
            }
            paint();schedule(if(updates.nextRead()!=null)360 else 1200)
        },{e->
            syncing=false
            if(e is Problem && e.status in listOf(401,403,429))failed(e,false,true)
            else {
                updates.observe(item.copy(online=null))
                status=error(e);paint();schedule(if(updates.nextRead()!=null)450 else 1200)
            }
        })
    }
    private fun finishPass(h:Home) {
        syncing=false
        if(cursor>=h.devices.size){
            val failed=data.values.count{it.error.isNotEmpty()}
            lastPass=now()
            status=when{
                failed==data.size->"Состояния недоступны"
                failed>0->"Нет данных · $failed"
                else->"Обновлено "+whenText(lastPass).takeLast(8)
            }
            cursor=0;schedule(30_000)
        }else {status="Обновление · $cursor из "+data.size;schedule(310)}
        paint()
    }
    private fun memberText(group:LampGroup)=if(group.ids.all{data[it]?.kind==Kind.LIGHT})
        lampCount(group.ids.size) else memberCount(group.ids.size)
    fun groupsMenu(){
        if(!panel.live)return
        val choices=panel.plan.groups
        host.menu("Группы устройств","Группа занимает одно место на плане. Состав сохраняется только на этой панели.",
            listOf("Создать группу")+choices.map{it.name+"  ·  "+memberText(it)}){i->
            if(i==0)editGroup(null) else choices.getOrNull(i-1)?.let{groupCard(it)}
        }
    }
    fun editGroup(previous:LampGroup?){
        val s=session?:return
        val home=current?.id?:return
        val plan=panel.plan
        if(previous!=null && previous !in plan.groups)return
        val used=plan.groups.filter{it!=previous}.flatMap{it.ids}.toSet()
        val choices=plan.devices.filter{it.key in data && it.key !in used}.map{d->
            val room=data[d.key]?.room.orEmpty().ifBlank{panel.roomText(d)}
            LampOption(d.key,d.title+"  ·  "+room,previous?.ids?.contains(d.key)==true)
        }
        if(choices.size<2){host.notice("Нужно хотя бы два свободных устройства. Каждое устройство может входить в одну группу.");return}
        host.pickLights(previous?.name?:"Новая группа",choices){name,ids->
            if(session!==s || current?.id!=home || !panel.live)return@pickLights
            val layout=panel.plan.grouped(previous,name,ids)
            if(layout==null){host.notice("Проверьте название и выберите хотя бы два свободных устройства");return@pickLights}
            val group=layout.groups.first{it.ids.toSet()==ids.toSet()}
            panel.device=layout.devices.indexOfFirst{it.key==group.anchor}
            panel.change(layout);paint()
            host.notice(group.name+" · "+memberText(group))
        }
    }
    fun groupSummary(g:LampGroup):String {
        val members=g.ids.mapNotNull{data[it]}
        val online=members.filter{it.online==true && it.error.isEmpty() && (simulation || it.fresh(now()))}
        if(online.size<g.ids.size || online.any{it.power==null})
            return online.size.toString()+"/"+g.ids.size+" в сети"
        val on=online.count{it.power==true}
        return if(on==0)"Выкл." else "$on из "+g.ids.size
    }
    fun groupCard(g:LampGroup){
        if(g !in panel.plan.groups)return
        syncPractice()
        val members=g.ids.mapNotNull{data[it]}
        if(members.size!=g.ids.size)return
        val text=buildString{
            append(memberText(g)+"  ·  "+groupSummary(g))
            if(!writable)append("\nТолько просмотр")
            if(simulation)append("\nТестовый дом · без сети")
            for(d in members)append("\n"+localName(d)+"  ·  "+stateOf(d))
            if(members.any{it.online!=true || !it.fresh(now())})append("\nОбновите состояния всех устройств для общей команды.")
            else if(members.all{it.kind==Kind.LIGHT}){
                if(commonBrightness(members).isEmpty())append("\nНет общей регулировки яркости.")
                if(commonWhites(members)==null && members.any{!it.tone.colored})
                    append("\nНастройка света доступна отдельно для совместимых ламп.")
            }else if(!canGroupPower(members,true))append("\nУправляйте устройствами по отдельности.")
        }
        card(g.name,text,members,g)
    }
    private fun localName(d:Thing)=panel.plan.devices.firstOrNull{it.key==d.id}?.title?:d.name
    private fun stateOf(d:Thing)=when{
        d.error.isNotBlank()->d.error
        !d.fresh(now())->"Обновите данные"
        else->d.summary
    }
    fun detail(key:String){
        syncPractice()
        val d=data[key]?:return
        val text=buildString{
            append(d.room.ifBlank{"Без комнаты"}+" · "+when{
                d.error.isNotBlank()->d.error
                d.online==false->"Вне сети"
                d.online==true->"В сети"
                else->"Статус неизвестен"
            })
            if(simulation)append("\nТестовый дом · без сети")
            if(d.readAt>0)append("\nПроверено "+whenText(d.readAt))
            if(!d.fresh(now()))append("\nДанные требуют обновления")
            if(d.lastMotion>0)append("\nПоследнее замеченное движение  "+whenText(d.lastMotion))
            for(v in d.data) {
                append("\n"+v.name+"  ·  "+v.value)
                if(v.time>0)append("   ("+whenText(v.time)+")")
            }
            if(d.data.isEmpty())append("\nПоказания пока недоступны")
            if(d.kind==Kind.KETTLE){
                if(d.data.none{it.type=="temperature"})append("\nЧайник не передал температуру воды.")
                if(d.heat==null)append("\nНет доступного диапазона нагрева в °C.")
                else if(d.heatBlocked)append("\nПроверьте уровень воды и блокировку чайника.")
            }
            if(d.kind==Kind.LIGHT){
                if(d.dimmer==null)append("\nЯркость недоступна.")
                if(d.tone.whites==null && !d.tone.colored)append("\nНастройка цвета не передана устройством.")
            }
            if(!writable)append("\nТолько просмотр")
        }
        card(localName(d),text,listOf(d),null)
    }
    private fun card(name:String,body:String,items:List<Thing>,group:LampGroup?){
        val s=session?:return
        val home=current?.id?:return
        val d=items.first()
        val options=mutableListOf<String>()
        val run=mutableListOf<()->Unit>()
        fun option(title:String,action:()->Unit){options+=title;run+=action}
        fun valid()=s===session && current?.id==home && !closed && (group==null || group in panel.plan.groups) && items.all{it.id in data}
        fun apply(target:Target,question:String){
            if(!valid())return
            if(target.adjustment){
                request(items.map{it.id},group,target,onMap=true,drag=trackingSlider)
                return
            }
            val note=if(group==null)"" else " · "+memberText(group)
            val warning=if(d.kind==Kind.KETTLE && target.on!=false)"\nПроверьте, что в чайнике достаточно воды." else ""
            host.confirm(question+" для «"+name+"»"+note+" в доме «"+title+"»?"+warning){
                if(valid())request(items.map{it.id},group,target)
            }
        }
        fun level(choice:LevelChoice,select:(Double)->Unit){
            host.pickLevel(choice){value->
                if(choice.steps.none{it==value})host.notice("Проверьте диапазон и шаг")
                else if(valid())select(value)
            }
        }
        option(if(group==null)"Обновить устройство" else "Обновить группу"){
            request(items.map{it.id},group,null)
        }
        val enabled=s.write && !pending && blockedUntil<=now() && items.all{it.fresh(now()) && it.online==true}
        if(enabled && group==null && d.canPower && d.power!=null && d.kind in listOf(Kind.LIGHT,Kind.SOCKET,Kind.KETTLE)){
            val goal=d.power!=true
            if(!goal || !d.heatBlocked){
                val label=if(goal)"Включить" else "Выключить"
                option(label){apply(Target(on=goal),label+" питание")}
            }
        }
        if(enabled && group!=null){
            if(canGroupPower(items,true))option("Включить все"){apply(Target(on=true),"Включить питание")}
            if(canGroupPower(items,false))option("Выключить все"){apply(Target(on=false),"Выключить питание")}
        }
        if(enabled && group==null && d.kind==Kind.KETTLE && d.canPower && d.power!=null && !d.heatBlocked)d.heat?.let{heat->
            option("Нагреть до…"){
                level(LevelChoice("Температура воды","°C",heat.levels(),heat.setting)){
                    apply(Target(heat=it),"Начать нагрев до "+decimal(it)+" °C")
                }
            }
        }
        if(enabled && items.all{it.kind==Kind.LIGHT}){
            val brightness=commonBrightness(items)
            if(brightness.isNotEmpty())option("Задать яркость"){
                level(LevelChoice("Яркость","%",brightness,d.dimmer?.level?.toDouble(),live=true)){
                    apply(Target(brightness=it.toInt()),"Установить яркость "+decimal(it)+" %")
                }
            }
            commonWhites(items)?.let{range->
                option("Белый свет · теплее или холоднее"){
                    level(LevelChoice("Температура белого света","К",range.map{it.toDouble()},d.tone.kelvin?.toDouble()?:4500.0,live=true)){
                        apply(Target(kelvin=it.toInt()),"Установить белый свет "+it.toInt()+" К")
                    }
                }
            }
            if(items.all{it.tone.colored})option("Цвет света"){
                host.pickColor(d.tone.rgb?:0xFFB559){rgb->apply(Target(rgb=rgb,preserveLevel=true),"Установить цвет "+hexColor(rgb))}
            }
        }
        if(group!=null){
            option("Управлять по отдельности"){
                host.menu(name,"Выберите устройство",items.map{localName(it)+" · "+stateOf(it)}){i->
                    if(valid())detail(items[i].id)
                }
            }
            option("Изменить название и состав"){editGroup(group)}
            option("Разгруппировать"){
                host.confirm("Разобрать группу «"+name+"»? Все устройства останутся в доме."){
                    if(valid()){panel.change(panel.plan.ungroup(group));paint()}
                }
            }
        }
        if(enabled && items.all{it.kind==Kind.LIGHT}){
            val presets=lightPresets(items)
            if(presets.isNotEmpty())option("Пресеты света"){
                host.menu("Пресеты света",name,presets.map{it.name}){i->
                    val preset=presets[i]
                    apply(preset.target,"Применить «"+preset.name+"»")
                }
            }
        }
        host.menu(name,body,options){i->if(valid())run.getOrNull(i)?.invoke()}
    }
    // The map and the detail card share dispatch and validation. A radial
    // action already has its confirmation on the map, so callbacks stay inline.
    private fun matchingGroup(ids:List<String>):LampGroup? {
        val wanted=ids.toSet()
        if(wanted.size!=ids.size)return null
        return panel.plan.groups.firstOrNull{g->g.ids.size==ids.size && g.ids.all{it in wanted}}
    }
    private fun selectionValid(ids:List<String>,group:LampGroup?):Boolean {
        if(closed || !panel.live || current==null || ids.isEmpty())return false
        if(!active && !simulation)return false
        if(group==null && ids.size!=1 || group!=null && matchingGroup(ids)!=group)return false
        return ids.all{key->data[key]?.let{it.id==key && it.home==activeHome}==true}
    }
    // Resolve a lamp-only action from the complete saved group at dispatch time.
    // The caller cannot supply an arbitrary subset or omit an unavailable bulb.
    private fun selectedItems(ids:List<String>,lightsOnly:Boolean):List<Thing> {
        val members=ids.map{data[it]?:return emptyList()}
        return if(lightsOnly)members.filter{it.kind==Kind.LIGHT} else members
    }
    fun radialAllowed(ids:List<String>,lightsOnly:Boolean=false,display:Boolean=false):Boolean {
        val s=session?:return false
        val time=now()
        if(!s.write || (!display && pending && !lighting) || blockedUntil>time || s.expired(time))return false
        if(!selectionValid(ids,if(ids.size>1)matchingGroup(ids) else null))return false
        val items=selectedItems(ids,lightsOnly)
        return items.isNotEmpty() && items.all{it.online==true && it.error.isEmpty() && (simulation || it.fresh(time))}
    }
    fun radialSend(ids:List<String>,target:Target,lightsOnly:Boolean=false,drag:Boolean=false){
        val selection=ids.toList()
        request(selection,if(selection.size>1)matchingGroup(selection) else null,target,onMap=true,lightsOnly=lightsOnly,drag=drag)
    }
    fun radialRefresh(ids:List<String>,lightsOnly:Boolean=false){
        val selection=ids.toList()
        request(selection,if(selection.size>1)matchingGroup(selection) else null,null,onMap=true,lightsOnly=lightsOnly)
    }
    // A single serialized writer per panel. The newest sample supersedes
    // earlier unsent samples for the same lamps and control.
    private data class LightWrite(val ids:List<String>,val group:LampGroup?,val only:Boolean,
        val items:List<Thing>,val goal:Target)
    private val lightQueue=mutableListOf<LightWrite>()
    private val previews=mutableMapOf<String,Thing>()
    private var lighting=false
    private var posting=false
    private var holding=false
    private var nextPost=System.nanoTime()
    private var lightTimer:ScheduledFuture<*>?=null
    private var lightTick=0L

    private fun resetLights(){
        lightTimer?.cancel(false);lightTick++
        lightQueue.clear();previews.clear()
        posting=false;holding=false;lighting=false;updates.release()
    }
    private fun queueLight(ids:List<String>,group:LampGroup?,only:Boolean,items:List<Thing>,goal:Target,drag:Boolean){
        if(!lighting){
            cancelWork()
            lighting=true;pending=true
        }
        val receivers=items.map{previews[it.id]?:it}
        val write=LightWrite(ids.toList(),group,only,receivers,goal)
        lightQueue.removeAll{it.ids==ids && it.only==only && (it.goal.brightness==null)==(goal.brightness==null)}
        lightQueue+=write
        receivers.forEach{previews[it.id]=it.withLightEdit(goal)}
        holding=drag
        updates.expect(items,goal,drag)
        status="Настраиваю свет…"
        pumpLights()
        paint()
    }
    private var trackingSlider=false
    fun startLightGesture(){trackingSlider=true}
    fun endLightGesture(){
        trackingSlider=false
        if(!holding)return
        holding=false;updates.release()
        pumpLights();paint()
    }
    private fun later(ms:Long,block:()->Unit){
        val tick=++lightTick
        lightTimer=worker.schedule({host.ui{
            if(tick==lightTick && lighting && !closed)block()
        }},ms,TimeUnit.MILLISECONDS)
    }
    private fun pumpLights(){
        if(!lighting || posting)return
        lightTimer?.cancel(false);lightTick++
        if(lightQueue.isEmpty()){
            if(!holding)later(360){
                resetLights();pending=false
                status="Проверяю состояние…";paint()
                val id=updates.nextRead()
                if(id!=null && active)verifyChange(id) else schedule(1200)
            }
            return
        }
        val wait=nextPost-System.nanoTime()
        if(wait>0){later(wait/1_000_000L+1){pumpLights()};return}
        val op=lightQueue.removeAt(0)
        val s=session
        if(s==null || !selectionValid(op.ids,op.group) ||
            selectedItems(op.ids,op.only).map{it.id}!=op.items.map{it.id}){
            resetLights();pending=false;status="Состав группы изменился";paint();schedule(400);return
        }
        posting=true
        nextPost=System.nanoTime()+320_000_000L
        task({api.lights(s,op.items,op.goal)},{accepted->
            posting=false
            if(accepted.size!=op.items.size){
                status="Проверьте · "+op.items.filter{it.id !in accepted}.joinToString(", ",limit=2){localName(it)}
                paint()
            }
            pumpLights()
        },{e->
            resetLights()
            failed(e,false,true)
            if(e !is Problem || e.status !in listOf(401,403,429))schedule(450)
        })
    }

    private fun request(ids:List<String>,group:LampGroup?,target:Target?,onMap:Boolean=false,lightsOnly:Boolean=false,drag:Boolean=false){
        val s=session?:return
        fun feedback(message:String){
            if(onMap){status=message;paint()}else host.notice(message)
        }
        if(!selectionValid(ids,group)){feedback("Выберите устройство или группу заново");return}
        if((pending && !(lighting && target?.adjustment==true)) || blockedUntil>now()){feedback("Подождите завершения запроса");return}
        if(s.expired(now())){feedback("Войдите в Яндекс заново");return}
        if(simulation)syncPractice()
        val items=selectedItems(ids,lightsOnly)
        if(items.isEmpty() || lightsOnly && (group==null || items.size<2)){
            feedback("Выберите светильники заново");return
        }
        if(target!=null){
            if(!s.write){feedback("Разрешён только просмотр");return}
            if(group!=null){
                val ok=when {
                    target.heat!=null -> false
                    target.on!=null -> canGroupPower(items,target.on==true)
                    else -> items.all{it.kind==Kind.LIGHT}
                }
                if(!ok){feedback("Управляйте устройствами по отдельности");return}
            }
            try{items.forEach{target.checkFor(it,now())}}catch(e:Problem){feedback(e.reason);return}
        }
        if(simulation){
            for(item in items)data[item.id]=simulate(item,target,now())
            if(!onMap){if(group==null)detail(ids.first()) else groupCard(group)}
            paint();return
        }
        if(target!=null && target.adjustment){
            queueLight(ids,group,lightsOnly,items,target,drag)
            return
        }
        cancelWork();pending=true
        if(target==null)updates.forget(items.map{it.id}) else updates.expect(items,target)
        status=if(target==null)"Проверка…" else "Выполняю команду…";paint()
        val generation=ticket
        task({
            val accepted=when {
                target==null -> items.map{it.id}.toSet()
                group!=null && target.on!=null -> api.groupPower(s,items,target)
                group!=null -> api.lights(s,items,target)
                else -> {api.command(s,items.first(),target){ticket==generation && !closed && active};ids.toSet()}
            }
            val fresh=items.mapIndexed{i,d->
                if(i>0)Thread.sleep(310)
                if(generation!=ticket || closed)throw InterruptedException()
                try{api.detail(s,d)}catch(e:Exception){
                    if(group==null || e is Problem && e.status in listOf(401,403,429))throw e
                    d.copy(error=error(e),online=null)
                }
            }
            accepted to fresh
        },{(accepted,fresh)->
            pending=false
            fresh.forEach{data[it.id]=it;updates.observe(it)}
            status="Обновлено "+whenText(now()).takeLast(8)
            if(group!=null && target!=null){
                val denied=items.filter{it.id !in accepted}
                val unverified=fresh.filter{it.id in accepted && !target.observed(it)}
                status="Подтверждено · "+accepted.size+" из "+items.size
                if(denied.isNotEmpty() || unverified.isNotEmpty()){
                    if(onMap){
                        val missing=denied+unverified
                        status="Проверьте · "+missing.joinToString(", ",limit=2,truncated="…"){localName(it)}
                    }else if(active){
                        val report=buildString{
                            append(status)
                            if(denied.isNotEmpty())append("\nНет подтверждения команды\n"+denied.joinToString("\n"){localName(it)})
                            if(unverified.isNotEmpty())append("\nНовое состояние ещё не получено\n"+unverified.joinToString("\n"){localName(it)})
                        }
                        host.menu("Результат · "+group.name,report,emptyList()){}
                    }
                }else if(!onMap)host.notice(status)
            }else if(target==null){
                if(onMap){
                    val errors=fresh.count{it.error.isNotEmpty()}
                    if(errors>0)status="Без данных · $errors из "+fresh.size
                }else if(active){
                    if(group==null)detail(ids.first()) else groupCard(group)
                }
            }else if(!target.observed(fresh.first()))
                feedback(if(onMap)"Ожидаем новое состояние" else "Команда принята. Новое состояние ещё не получено.")
            paint();schedule(if(updates.nextRead()!=null)360 else 1200)
        },{e->
            if(target==null)items.forEach{data[it.id]=it.copy(error=error(e),online=null)}
            failed(e,!onMap,onMap)
            if(target!=null && (e !is Problem || e.status !in listOf(401,403,429)))schedule(400)
        })
    }
}
