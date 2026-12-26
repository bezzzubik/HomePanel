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
    fun stationText(title:String,done:(String)->Unit){input(title,"",done)}
    fun openStationDraft(text:String):Boolean=false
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

class Hub(private val panel:Panel,private val host:Platform,api:Yandex=Yandex()) {
    private val traffic=NetworkTraffic()
    private val api=api.measured(traffic)
    // Reads can overlap. Only the single writer may issue actions, including
    // the kettle's ordered preflight and verification sequence.
    private val worker=ScheduledThreadPoolExecutor(1){r->Thread(r,"HomePanel-Commands").apply{isDaemon=true}}
    private val readers=ScheduledThreadPoolExecutor(3){r->Thread(r,"HomePanel-Read").apply{isDaemon=true}}
    private val checking=mutableSetOf<String>()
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
    private var cursor=0
    private var nextInventory=0L
    private var lastPass=0L
    private var waiting:Login?=null
    val data=linkedMapOf<String,Thing>()
    val activeHome get()=current?.id.orEmpty()
    val writable get()=session?.write==true
    val coolingDown get()=traffic.cooldown>0
    val title get()=current?.name?:"Мой дом"
    var status="Деморежим"
        private set
    var syncing=false
        private set
    private fun now()=System.currentTimeMillis()
    init {panel.cloud=this}
    private fun paint(){if(!closed)host.redraw()}
    private fun cancelWork(){
        ticket++;timer?.cancel(false);syncing=false;pending=false;checking.clear()
        resetLights()
    }
    fun close(){closed=true;stopEffect();cancelWork();updates.clear();worker.shutdownNow();readers.shutdownNow();session=null;waiting=null}
    fun visible(isVisible:Boolean) {
        if(closed)return
        active=isVisible;timer?.cancel(false)
        if(!active){stopEffect();trackingSlider=false;if(lighting || syncing)cancelWork()}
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
                    traffic.cooldown>0->schedule(traffic.cooldown+100)
                    updates.nextRead()!=null->verifyChanges()
                    current==null || now()>=nextInventory->refresh()
                    else->next()
                }
            }
        }},delay.coerceAtLeast(150),TimeUnit.MILLISECONDS)
    }
    private fun <T> task(block:()->T,result:(T)->Unit,fail:(Throwable)->Unit,
                         lane:ScheduledThreadPoolExecutor=worker){
        val t=ticket
        lane.execute{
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
        if(e is Problem && e.status in listOf(403,429))stopEffect()
        if(e is Problem && e.status==429)updates.reconcileAfterPause()
        status=msg
        if(notify)host.notice(msg)
        paint()
        if(session!=null)schedule(if(traffic.cooldown>0)traffic.cooldown+100 else 30_000)
    }
    private fun logout(notify:Boolean=true) {
        stopEffect();cancelWork();updates.clear();traffic.reset();current=null;data.clear();homes=emptyList();session=null;waiting=null
        if(!simulation)runCatching{host.persist(null)}.onFailure{if(notify)host.notice("Не удалось удалить доступ. Отзовите его в Яндекс ID.")}
        simulation=false;status="Деморежим";panel.display(null);paint()
    }
    fun menu(){
        if(simulation){
            host.menu("Тестовый дом","Все команды выполняются локально. Аккаунт Яндекса не подключён.",
                listOf("Группы устройств","Выйти из тестового дома","Сценарии Яндекса","Пульты и Станции")){
                when(it){0->groupsMenu();1->logout();2->scenarioMenu();3->remoteMenu()}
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
        val options=mutableListOf("Обновить список и состояния","Выбрать дом",if(writable)"Войти только для просмотра" else "Разрешить управление","Отключить и вернуться в деморежим","Диагностика сети","Сценарии Яндекса")
        options+="Пульты и Станции"
        if(writable)options+="Команда Станции через Telegram"
        host.menu("Яндекс · "+title,mode+"\n"+status+"\nОбновление на открытой панели",options){
            when(it){
                0->refresh(true)
                1->if(homes.isEmpty())refresh(true) else chooseHome()
                2->begin(!writable)
                3->host.confirm("Удалить токен с панели? Расстановка сохранится. Полностью отозвать доступ можно в Яндекс ID."){logout()}
                4->diagnostics()
                5->scenarioMenu()
                6->remoteMenu()
                7->stationDraft()
            }
        }
    }
    private fun diagnostics(){
        val recent=updates.groupTiming()?.let{"\n"+it}.orEmpty()
        host.menu("Диагностика сети",traffic.summary()+recent+
            "\n\nПоказатели хранятся в памяти панели. Счётчики относятся к запросам Яндекса.",
            listOf("Обновить показатели","Сбросить счётчики")){choice->
                if(choice==1)traffic.reset()
                diagnostics()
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
            stopEffect();cancelWork();pending=true;status="Вход в Яндекс…";paint()
            task({api.exchange(login,code)},{s->
                pending=false;waiting=null
                runCatching{host.persist(s)}.onFailure{
                    runCatching{host.persist(null)}
                    host.notice("Не удалось сохранить доступ. Вход действует до закрытия.")
                }
                updates.clear();current=null;data.clear();homes=emptyList();panel.display(null)
                session=s;refresh(true)
            },{e->waiting=null;pending=false;status=error(e);host.notice(status);paint();schedule(5000)})
        }
    }
    fun openPractice() {
        if(pending || session!=null || closed)return
        cancelWork();waiting=null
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
                    pending=false;session=s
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
        if(traffic.cooldown>0){if(manual)host.notice("Яндекс ограничил частоту. Повторим автоматически.");schedule(traffic.cooldown+100);return}
        cancelWork();syncing=true;status="Загрузка устройств…";paint()
        task({api.homes(s)},::inventory,{e->nextInventory=now()+30_000;failed(e,manual)},readers)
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
        if(!same){stopEffect();updates.clear()} else updates.forget(data.keys-h.devices.map{it.id}.toSet())
        val prev=if(same)data.toMap() else emptyMap()
        val base=if(same)panel.plan else host.readPlan(h.id)?:panel.template
        val layout=base.link(h.devices)
        current=h;host.selectHome(h.id)
        data.clear()
        for(d in h.devices) {
            val cached=prev[d.id]
            data[d.id]=if(cached==null || cached.type!=d.type || cached.remote!=d.remote)d
                else cached.copy(name=d.name,room=d.room)
        }
        if(!same || layout!=panel.plan){
            panel.display(layout){host.storePlan(h.id,it)}
            host.storePlan(h.id,layout)
        }
        nextInventory=now()+300_000;cursor=0
        if(data.isEmpty()){status="В этом доме нет устройств";schedule(60_000);paint()}
        else {status="Проверка состояний…";paint();next()}
    }
    // Schedule just the active slots. Refill each slot on its own response.
    // The generation check in task() drops replies from an earlier edit or home.
    private fun readBatch(s:Session,items:List<Thing>,reserve:Boolean=false,
                          done:(List<Thing>)->Unit){
        require(items.isNotEmpty())
        if(!active)return
        val generation=ticket
        var next=0
        var running=0
        var stopped=false
        var burst=0
        var window=System.nanoTime()
        var scheduled=false
        val ids=items.map{it.id}
        if(reserve)checking.addAll(ids)
        syncing=true
        fun pump(){
            if(stopped || generation!=ticket || closed || scheduled)return
            val limit=traffic.readLimit
            while(next<items.size && running<limit){
                // Even a very fast server must not turn a large group into
                // hundreds of requests per second. Allow three starts per 300 ms.
                if(burst>=limit){
                    val wait=window+traffic.writeGap*2_000_000L-System.nanoTime()
                    if(wait>0){
                        scheduled=true
                        worker.schedule({host.ui{scheduled=false;pump()}},wait,TimeUnit.NANOSECONDS)
                        return
                    }
                    window=System.nanoTime()
                    burst=0
                }
                val item=items[next++]
                running++;burst++
                task({
                    try{api.detail(s,item)}
                    catch(e:Exception){
                        if(e is InterruptedException || e is Problem && e.status in listOf(401,403,429))throw e
                        item.copy(error=error(e),online=null)
                    }
                },{fresh->
                    if(!stopped){
                        running--
                        checking.remove(item.id)
                        data[item.id]=fresh
                        updates.observe(fresh)
                        if(running==0 && next==items.size){
                            stopped=true;syncing=false
                            done(ids.map{data.getValue(it)})
                        }else{
                            updates.progress(ids)?.let{status=it}
                            pump()
                            paint()
                        }
                    }
                },{e->
                    if(!stopped){
                        stopped=true;checking.clear()
                        failed(e,false,true)
                    }
                },readers)
            }
        }
        pump()
    }
    private fun next(){
        val h=current;val s=session
        if(!active || pending || closed || s==null || syncing || simulation)return
        if(h==null || h.devices.isEmpty()){schedule(60_000);return}
        if(cursor>=h.devices.size)cursor=0
        val end=minOf(h.devices.size,cursor+traffic.readLimit)
        val items=h.devices.subList(cursor,end).map{data.getValue(it.id)}
        readBatch(s,items){
            cursor=end
            finishPass(h)
        }
    }
    // Only read unconfirmed devices. A write is never replayed.
    private fun verifyChanges(){
        val s=session?:return
        val ids=updates.dueIds()
        updates.forget(ids.filter{it !in data})
        val items=ids.mapNotNull{data[it]}
        if(items.isEmpty()){schedule(1200);return}
        status="Проверяю состояние…";paint()
        readBatch(s,items){fresh->
            val late=fresh.firstOrNull{updates.state(it.id)==ChangeState.LATE}
            status=when {
                updates.nextRead()!=null -> "Проверяю состояние…"
                late!=null -> updates.heatWarning(late.id)?:"Изменение не подтверждено"
                else -> "Обновлено "+whenText(now()).takeLast(8)
            }
            paint();schedule(if(updates.nextRead()!=null)360 else 1200)
        }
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
            cursor=0;schedule(if(updates.nextRead()!=null)400 else 30_000)
        }else {status="Обновление · $cursor из "+data.size;schedule(930)}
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
        val online=availableLamps(members).filter{it.online==true && it.error.isEmpty() && (simulation || it.fresh(now()))}
        if(online.size<g.ids.size || online.any{it.power==null})
            return "Доступно "+online.size+"/"+g.ids.size
        val on=online.count{it.power==true}
        return if(on==0)"Выкл." else "$on из "+g.ids.size
    }
    fun groupCard(g:LampGroup){
        if(g !in panel.plan.groups)return
        syncPractice()
        val members=g.ids.mapNotNull{data[it]}
        if(members.size!=g.ids.size)return
        val usable=availableLamps(members)
        val text=buildString{
            append(memberText(g)+"  ·  "+groupSummary(g))
            if(!writable)append("\nТолько просмотр")
            if(simulation)append("\nТестовый дом · без сети")
            for(d in members)append("\n"+localName(d)+"  ·  "+stateOf(d))
            if(usable.isEmpty() || usable.any{it.online!=true || !it.fresh(now())})
                append("\nОбновите состояния устройств для общей команды.")
            else if(usable.all{it.kind==Kind.LIGHT}){
                if(usable.size<members.size)append("\nКоманды получат только доступные лампы · "+usable.size+" из "+members.size)
                if(commonBrightness(usable).isEmpty())append("\nНет общей регулировки яркости.")
                if(commonWhites(usable)==null && usable.any{!it.tone.colored})
                    append("\nНастройка света доступна отдельно для совместимых ламп.")
            }else if(!canGroupPower(members,true))append("\nУправляйте устройствами по отдельности.")
        }
        card(g.name,text,members,g)
    }
    private fun localName(d:Thing)=panel.plan.devices.firstOrNull{it.key==d.id}?.title?:d.name
    private fun stateOf(d:Thing)=when{
        updates.state(d.id)==ChangeState.LATE->"Нет подтверждения"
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
                append("\n"+d.warmStatus)
                if(d.data.none{it.type=="temperature"})append("\nЧайник не передал температуру воды.")
                if(d.heat==null)append("\nНет доступного диапазона нагрева в °C.")
                else if(d.heatBlocked)append("\nПроверьте уровень воды и блокировку чайника.")
            }
            if(d.kind==Kind.LIGHT){
                if(d.online==true && d.fresh(now())){
                    val modes=d.tone.scenes.map(::lightSceneName)
                    append("\nРежимы от Яндекса · "+if(modes.isEmpty())"не переданы" else modes.joinToString())
                }
                if(d.dimmer==null)append("\nЯркость недоступна.")
                if(d.tone.whites==null && !d.tone.colored)append("\nНастройка цвета не передана устройством.")
            }
            if(d.hasRemote){
                if(d.remote.keys.isEmpty())append("\nЯндекс не передал кнопки пульта.")
                if(d.isStation && StationAction.COMMAND !in d.remote.speech)
                    append("\nДля команд Алисе используйте сценарий с действием на Станции.")
            }
            if(!writable)append("\nТолько просмотр")
        }
        card(localName(d),text,listOf(d),null)
    }
    private fun card(name:String,body:String,members:List<Thing>,group:LampGroup?){
        val s=session?:return
        val home=current?.id?:return
        val ids=members.map{it.id}
        val items=availableLamps(members)
        val partial=items.size<members.size
        val d=items.firstOrNull()?:members.first()
        val options=mutableListOf<String>()
        val run=mutableListOf<()->Unit>()
        fun option(title:String,action:()->Unit){options+=title;run+=action}
        fun valid()=s===session && current?.id==home && !closed && (group==null || group in panel.plan.groups) && ids.all{it in data}
        fun ready()=valid() && availableLamps(ids.map{data.getValue(it)}).map{it.id}==items.map{it.id}
        fun apply(target:Target,question:String){
            if(!ready()){host.notice("Доступность изменилась. Откройте карточку заново");return}
            if(target.adjustment){
                request(ids,group,target,onMap=true,drag=trackingSlider)
                return
            }
            val note=if(group==null)"" else if(partial)" · "+items.size+" из "+members.size else " · "+memberText(group)
            val warning=if(d.kind==Kind.KETTLE && target.on!=false && target.keepWarm!=false)"\nПроверьте, что в чайнике достаточно воды." else ""
            host.confirm(question+" для «"+name+"»"+note+" в доме «"+title+"»?"+warning){
                if(ready())request(ids,group,target) else host.notice("Доступность устройств изменилась")
            }
        }
        fun level(choice:LevelChoice,select:(Double)->Unit){
            host.pickLevel(choice){value->
                if(choice.steps.none{it==value})host.notice("Проверьте диапазон и шаг")
                else if(valid())select(value)
            }
        }
        option(if(group==null)"Обновить устройство" else "Обновить группу"){
            request(ids,group,null)
        }
        val enabled=s.write && !pending && traffic.cooldown==0L && items.isNotEmpty() && !checking(items) && items.all{it.fresh(now()) && it.online==true}
        if(group==null && d.hasRemote){
            if(enabled && d.remote.keys.isNotEmpty())option("Пульт"){
                host.menu(name,"Выберите кнопку",d.remote.keys.map{it.label}){i->
                    if(valid())pressRemote(d.id,d.remote.keys[i])
                }
            }
            if(enabled)for(action in d.remote.speech)option(action.title){stationCommand(d.id,action)}
            if(d.isStation && s.write && !simulation && StationAction.COMMAND !in d.remote.speech)
                option("Команда через Telegram"){stationDraft()}
            option("Сценарии Яндекса"){scenarioMenu()}
        }
        if(enabled && group==null && d.canPower && d.power!=null && d.kind in listOf(Kind.LIGHT,Kind.SOCKET,Kind.KETTLE)){
            val goal=d.power!=true
            if(!goal || !d.heatBlocked){
                val label=if(goal)"Включить" else "Выключить"
                option(label){apply(Target(on=goal),label+" питание")}
            }
        }
        if(enabled && group!=null){
            if(groupPowerAllowed(items,true))option(if(partial)"Включить доступные" else "Включить все"){apply(Target(on=true),"Включить питание")}
            if(groupPowerAllowed(items,false))option(if(partial)"Выключить доступные" else "Выключить все"){apply(Target(on=false),"Выключить питание")}
        }
        if(enabled && group==null && d.kind==Kind.KETTLE && d.canPower && d.power!=null && !d.heatBlocked)d.heat?.let{heat->
            option("Нагреть до…"){
                level(LevelChoice("Температура воды","°C",heat.levels(),heat.setting)){
                    val goal=Target(heat=it)
                    if(goal.boil && d.power==true)host.notice("Для кипячения сначала выключите нагрев")
                    else apply(goal,if(goal.boil)"Запустить кипячение до 100 °C кнопкой «Включить»"
                        else "Начать нагрев до "+decimal(it)+" °C")
                }
            }
        }
        if(enabled && group==null)for(warm in d.warmChoices){
            val title=if(warm)"Включить удержание температуры" else "Выключить удержание температуры"
            option(title){apply(Target(keepWarm=warm),title)}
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
                host.menu(name,"Выберите устройство",members.map{localName(it)+" · "+stateOf(it)}){i->
                    if(valid())detail(members[i].id)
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
                host.menu("Пресеты света",name,presets.map{it.name+if(it.native)" · режим лампы" else " · оттенок"}){i->
                    val preset=presets[i]
                    apply(preset.target,"Применить «"+preset.name+"»")
                }
            }
        }
        val available=effectLamps(ids,false).map{it.id}
        val running=playback
        if(running!=null && effectOn(ids)){
            option("Остановить · "+running.effect.title){if(playback===running)stopEffect()}
        }else if(running==null && enabled && available.isNotEmpty()){
            for(effect in LightEffect.entries){
                option(effect.title+" · "+lampCount(available.size)){
                    host.confirm("Запустить эффект «"+effect.title+"» для «"+name+"»?\n"+
                        "Участвуют включённые цветные лампы · "+available.size+". Эффект работает, пока панель открыта."){
                        if(!valid() || !startEffect(ids,false,available,effect))
                            host.notice(if(playing!=null)"Сначала остановите текущий эффект" else "Обновите данные и выберите лампы заново")
                    }
                }
            }
        }
        host.menu(name,body,options){i->if(valid())run.getOrNull(i)?.invoke()}
    }

    // Buttons and scenarios are one-shot operations. Never replay a press or
    // infer that the appliance reacted just because the IR hub accepted it.
    private fun sendOnce(s:Session,home:String,ready:()->Boolean,send:()->Unit){
        if(closed || !panel.live || (!active && !simulation) || s!==session || home!=activeHome)return
        if(!s.write){host.notice("Разрешён только просмотр");return}
        if(s.expired(now())){host.notice("Войдите в Яндекс заново");return}
        if(coolingDown){host.notice("Пауза Яндекса. Повторите позже");return}
        if(pending){host.notice("Дождитесь ответа на команду");return}
        if(simulation)syncPractice()
        if(!ready()){host.notice("Данные изменились. Обновите список устройств");return}
        if(simulation){host.notice("Тестовый дом · команда принята без сети");return}
        cancelWork();pending=true
        status="Отправляю команду…";paint()
        task({
            if(!active || closed)throw Problem("Отправка отменена")
            send()
        },{
            pending=false;status="Яндекс принял команду"
            if(active)host.notice(status)
            paint();schedule(500)
        },{failed(it,active)})
    }

    private fun remoteMenu(){
        val s=session?:return
        val home=current?:return
        val items=data.values.filter{it.hasRemote}.sortedBy{localName(it)}
        val names=items.map{d->
            val room=d.room.takeIf{it.isNotBlank()}?.let{" · "+it}.orEmpty()
            localName(d)+room+" · "+if(d.remote.keys.isNotEmpty())"кнопок "+d.remote.keys.size else stateOf(d)
        }
        val hint=if(items.isEmpty())"Яндекс не передал пульты или колонки. " else ""
        host.menu("Пульты и Станции",hint+"Выберите технику, которой управляет ИК-пульт. "+
            "Если обученная кнопка не видна, назначьте её сценарию в «Доме с Алисой».",
            names+listOf("Сценарии Яндекса","Обновить список")){i->
            if(session!==s || activeHome!=home.id || closed)return@menu
            when(i){
                items.size->scenarioMenu()
                items.size+1->refresh(true)
                else->items.getOrNull(i)?.let{detail(it.id)}
            }
        }
    }

    fun pressRemote(id:String,key:RemoteKey){
        val s=session?:return
        val d=data[id]?:return
        if(!d.hasRemote || key !in d.remote.keys)return
        fun press(){
            val fresh=data[id]?:return
            sendOnce(s,d.home,{key in fresh.remote.keys && fresh.type==d.type &&
                radialAllowed(listOf(id))},{api.press(s,fresh,key)})
        }
        if(key.confirm)host.confirm("«"+key.label+"» на устройстве «"+localName(d)+"»?",::press)
        else press()
    }

    fun stationCommand(id:String,action:StationAction){
        val s=session?:return
        val d=data[id]?:return
        if(!d.isStation || action !in d.remote.speech || !radialAllowed(listOf(id)))return
        host.stationText(action.title+" · "+localName(d)){raw->
            val text=raw.trim()
            try{action.action(text)}catch(e:Problem){host.notice(e.reason);return@stationText}
            host.confirm(action.title+" · "+localName(d)+"\n«"+text+"»\nОтправить?"){
                val fresh=data[id]?:return@confirm
                sendOnce(s,d.home,{fresh.isStation && action in fresh.remote.speech &&
                    radialAllowed(listOf(id))},{api.station(s,fresh,action,text)})
            }
        }
    }

    fun stationDraft(){
        val s=session?:return
        val home=activeHome
        fun valid()=active && !closed && !simulation && s===session && s.write && !s.expired(now()) && activeHome==home
        if(!valid())return
        host.stationText("Команда Станции через Telegram"){raw->
            if(!valid())return@stationText
            val phrase=raw.trim()
            try{stationDraftUri(phrase)}catch(e:Problem){host.notice(e.reason);return@stationText}
            host.confirm("Открыть черновик в Telegram для @alice_speaker_bot?\n«"+phrase+
                "»\nВыберите Станцию в боте и отправьте сообщение сами. Открытие Telegram остановит эффект освещения."){
                if(valid() && !host.openStationDraft(phrase))
                    host.notice("Telegram недоступен. Используйте «Сценарии Яндекса».")
            }
        }
    }

    fun scenarioMenu(){
        val s=session?:return
        val home=current?:return
        val list=home.scenarios
        val hint=buildString{
            if(!s.write)append("Только просмотр. Для запуска разрешите управление.\n")
            if(list.isEmpty())append("Нет активных сценариев. ")
            append("Сценарии аккаунта. Устройства и действия заданы в «Доме с Алисой». "+
                "Для команды выберите там Станцию и задайте фразу, затем обновите список в HomePanel.")
        }
        host.menu("Сценарии Яндекса",hint,list.map{it.name}){i->
            val item=list.getOrNull(i)?:return@menu
            if(session!==s || activeHome!=home.id || closed)return@menu
            if(!s.write){host.notice("Разрешён только просмотр");return@menu}
            if(list.count{it.name==item.name}>1){
                host.notice("У сценариев одинаковые имена. Переименуйте их в «Доме с Алисой»");return@menu
            }
            host.confirm("Запустить «"+item.name+"»?\nБудут выполнены все действия сценария на указанных в Яндексе устройствах."){
                sendOnce(s,home.id,{current?.scenarios?.singleOrNull{it.name==item.name}==item},
                    {api.runScenario(s,home,item)})
            }
        }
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
    // Resolve the complete saved group first. Only the panel may omit
    // unreachable lights, never an arbitrary subset provided by a caller.
    private fun selectedItems(ids:List<String>,lightsOnly:Boolean):List<Thing> {
        val members=ids.map{data[it]?:return emptyList()}
        return if(lightsOnly)members.filter{it.kind==Kind.LIGHT} else members
    }
    // Only lamp sets support partial operation. Power in mixed groups
    // must still pass canGroupPower() for every member, including sockets.
    fun availableLamps(items:List<Thing>):List<Thing>{
        if(items.size<2 || items.any{it.kind!=Kind.LIGHT})return items
        val time=now()
        return items.filter{it.online==true && it.error.isEmpty() && (simulation || it.fresh(time)) &&
            updates.state(it.id)!=ChangeState.LATE}
    }
    private fun checking(items:List<Thing>)=items.any{it.id in checking && updates.state(it.id)!=ChangeState.LATE}
    fun radialAllowed(ids:List<String>,lightsOnly:Boolean=false,display:Boolean=false,adjust:Boolean=false):Boolean {
        val s=session?:return false
        val time=now()
        if(!s.write || (!display && pending && !lighting) || traffic.cooldown>0 || s.expired(time))return false
        if(!selectionValid(ids,if(ids.size>1)matchingGroup(ids) else null))return false
        val all=selectedItems(ids,lightsOnly)
        if(lightsOnly && all.size<2)return false
        val items=availableLamps(all)
        return items.isNotEmpty() && (display || adjust || !checking(items)) &&
            items.all{it.online==true && it.error.isEmpty() && (simulation || it.fresh(time))}
    }
    fun radialSend(ids:List<String>,target:Target,lightsOnly:Boolean=false,drag:Boolean=false){
        val selection=ids.toList()
        request(selection,if(selection.size>1)matchingGroup(selection) else null,target,onMap=true,lightsOnly=lightsOnly,drag=drag)
    }
    fun radialRefresh(ids:List<String>,lightsOnly:Boolean=false){
        val selection=ids.toList()
        request(selection,if(selection.size>1)matchingGroup(selection) else null,null,onMap=true,lightsOnly=lightsOnly)
    }
    // The effect shares the command executor, but never holds pending or
    // cancels inventory reads. Schedule just one frame after each response.
    private class Playback(val effect:LightEffect,val session:Session,val ids:List<String>,
        val group:LampGroup?,val only:Boolean,lamps:List<Thing>,var lastTick:Long){
        val keys=lamps.map{it.id}
        val initial=lamps.map{LightFrame.from(it)}
        var seconds=0.0
        var timer:ScheduledFuture<*>?=null
        var frames=emptyList<LightFrame>()
    }
    @Volatile private var playback:Playback?=null
    val playing get()=playback?.effect
    fun effectOn(ids:List<String>)=playback?.keys?.any{it in ids}==true
    fun effectPreview(id:String):LightFrame?{
        val run=playback?:return null
        return run.frames.getOrNull(run.keys.indexOf(id))
    }
    fun effectLamps(ids:List<String>,lightsOnly:Boolean):List<Thing>{
        val lamps=selectedItems(ids,lightsOnly)
        if(lamps.any{it.kind!=Kind.LIGHT} || lightsOnly && lamps.size<2)return emptyList()
        val time=now()
        return lamps.filter{it.supportsEffect && it.power==true && it.online==true &&
            it.error.isEmpty() && (simulation || it.fresh(time)) && updates.state(it.id)==ChangeState.READY}
    }
    fun startEffect(ids:List<String>,lightsOnly:Boolean,expected:List<String>,effect:LightEffect):Boolean{
        val s=session?:return false
        if(playing!=null || pending || !radialAllowed(ids,lightsOnly))return false
        val lamps=effectLamps(ids,lightsOnly)
        if(lamps.isEmpty() || lamps.map{it.id}!=expected)return false
        val run=Playback(effect,s,ids.toList(),matchingGroup(ids),lightsOnly,lamps,panel.clock())
        playback=run
        scheduleFrame(run,if(simulation)100 else effect.intervalMs)
        paint()
        return true
    }
    fun stopEffect(reason:String?=null){
        val run=playback?:return
        playback=null
        run.timer?.cancel(false)
        if(!simulation && !closed && run.session===session){
            updates.recheck(run.keys)
            if(!pending && !syncing)schedule(400)
        }
        status=reason?:if(simulation)"Учебные данные · без сети" else "Эффект остановлен"
        paint()
        if(reason!=null && active && !closed)host.notice(reason)
    }
    private fun scheduleFrame(run:Playback,delay:Long){
        run.timer=worker.schedule({host.ui{
            if(playback===run)playFrame(run)
        }},delay,TimeUnit.MILLISECONDS)
    }
    private fun playFrame(run:Playback){
        val s=run.session
        if(s!==session || s.expired(now()) || !selectionValid(run.ids,run.group) || coolingDown){
            stopEffect("Эффект остановлен · проверьте доступ");return
        }
        if(pending){scheduleFrame(run,400);return}
        // Never add a newly reachable or newly switched-on lamp mid-effect.
        val lamps=effectLamps(run.ids,run.only).filter{it.id in run.keys}
        if(lamps.map{it.id}!=run.keys){
            stopEffect("Эффект остановлен · проверьте лампы");return
        }
        val tick=panel.clock()
        run.seconds+=run.effect.advanceSeconds(tick-run.lastTick)
        run.lastTick=tick
        val frames=run.initial.mapIndexed{i,start->run.effect.frame(run.seconds,i,start,run.keys.size)}
        if(simulation){
            lamps.forEachIndexed{i,d->data[d.id]=frames[i].simulateOn(d,now())}
            run.frames=frames
            scheduleFrame(run,100);paint();return
        }
        val interval=maxOf(run.effect.intervalMs,traffic.writeGap*3)
        if(run.frames==frames){scheduleFrame(run,interval);return}
        worker.execute{
            if(playback!==run || !active || closed)return@execute
            val result=runCatching{api.effect(s,lamps,frames)}
            host.ui{
                if(playback!==run)return@ui
                result.fold({accepted->
                    if(accepted.size!=lamps.size){
                        stopEffect("Эффект остановлен · нет подтверждения")
                    }else{
                        run.frames=frames
                        val elapsed=(panel.clock()-tick)/1_000_000L
                        scheduleFrame(run,(interval-elapsed).coerceAtLeast(150))
                        paint()
                    }
                },{e->
                    stopEffect("Эффект остановлен · "+error(e))
                    if(e is Problem && e.status==401)failed(e,false,true)
                })
            }
        }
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
            if(!holding)later(180){
                resetLights();pending=false
                if(updates.nextRead()!=null && active)verifyChanges() else schedule(1200)
            }
            return
        }
        val wait=nextPost-System.nanoTime()
        if(wait>0){later(wait/1_000_000L+1){pumpLights()};return}
        val op=lightQueue.removeAt(0)
        val s=session
        if(s==null || !selectionValid(op.ids,op.group) ||
            availableLamps(selectedItems(op.ids,op.only)).map{it.id}!=op.items.map{it.id}){
            resetLights();pending=false;status="Состав группы изменился";paint();schedule(400);return
        }
        posting=true
        nextPost=System.nanoTime()+traffic.writeGap*1_000_000L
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
        if(coolingDown){feedback("Пауза Яндекса. Опрос продолжится автоматически");return}
        if(pending && !(lighting && target?.adjustment==true)){feedback("Подождите завершения запроса");return}
        if(s.expired(now())){feedback("Войдите в Яндекс заново");return}
        if(simulation)syncPractice()
        val all=selectedItems(ids,lightsOnly)
        if(all.isEmpty() || lightsOnly && (group==null || all.size<2)){
            feedback("Выберите светильники заново");return
        }
        val items=if(target==null)all else availableLamps(all)
        if(items.isEmpty()){feedback("Нет доступных ламп. Обновите группу");return}
        if(target!=null && !target.adjustment && checking(items)){feedback("Подождите подтверждения");return}
        if(target!=null){
            if(!s.write){feedback("Разрешён только просмотр");return}
            if(group!=null){
                val ok=when {
                    target.heat!=null || target.keepWarm!=null -> false
                    target.on!=null -> groupPowerAllowed(items,target.on==true)
                    else -> items.all{it.kind==Kind.LIGHT}
                }
                if(!ok){feedback("Управляйте устройствами по отдельности");return}
            }
            try{items.forEach{target.checkFor(it,now())}}catch(e:Problem){feedback(e.reason);return}
            if(effectOn(items.map{it.id}))stopEffect()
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
        cancelWork()
        if(target==null)updates.forget(items.map{it.id}) else updates.expect(items,target)
        status=if(target==null)"Проверка…" else "Выполняю команду…";paint()
        fun readBack(accepted:Set<String>)=readBatch(s,items,reserve=true){fresh->
            status="Обновлено "+whenText(now()).takeLast(8)
            if(group!=null && target!=null){
                val denied=items.filter{it.id !in accepted}
                val unverified=fresh.filter{it.id in accepted && !target.observed(it)}
                status="Подтверждено "+(accepted.size-unverified.size)+" из "+all.size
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
        }
        if(target==null){readBack(emptySet());return}
        val generation=ticket
        pending=true
        task({
            when {
                group!=null && target.on!=null && items.size>1 -> api.groupPower(s,items,target)
                group!=null -> api.lights(s,items,target)
                else -> {api.command(s,items.first(),target){ticket==generation && !closed && active};ids.toSet()}
            }
        },{accepted->
            pending=false
            readBack(accepted)
        },{e->
            failed(e,!onMap,onMap)
            if(e !is Problem || e.status !in listOf(401,403,429))schedule(400)
        })
    }
}
