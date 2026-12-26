package ru.homepanel.demo

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO

private val remoteJson="""{"id":"tv","type":"devices.types.media_device.tv","state":"online","name":"Экран",
    "capabilities":[{"type":"devices.capabilities.on_off","retrievable":false,"parameters":{"split":false}},
      {"type":"devices.capabilities.range","parameters":{"instance":"volume","random_access":false}},
      {"type":"devices.capabilities.range","parameters":{"instance":"channel","random_access":false}},
      {"type":"devices.capabilities.toggle","parameters":{"instance":"mute"}},
      {"type":"devices.capabilities.toggle","parameters":{"instance":"pause"}},
      {"type":"devices.capabilities.mode","parameters":{"instance":"input_source","modes":[{"value":"hdmi1"}]}},
      {"type":"devices.capabilities.toggle","parameters":{"instance":"controls_locked"}},
      {"type":"devices.capabilities.custom.button","parameters":{"instance":"4","name":"Вверх"}}]}"""
private val stationJson="""{"id":"speaker","type":"devices.types.smart_speaker","state":"online","name":"Колонка",
    "capabilities":[{"type":"devices.capabilities.range","parameters":{"instance":"volume","range":{"precision":2}}},
    {"type":"devices.capabilities.quasar.server_action","parameters":{"instance":"text_action"}},
    {"type":"devices.capabilities.quasar","parameters":{"instance":"tts"}}]}"""
private val noCommands="""{"id":"basic","name":"Мини","type":"devices.types.smart_speaker","state":"online","capabilities":[]}"""
private const val catalog="""[{"id":"music-1","name":"Музыка","is_active":true},
    {"id":"old","name":"Отключён","is_active":false},{"id":"missing","name":"Нет флага"},
    {"id":"wrong","name":"Ошибка","is_active":"true"},{"id":"../foo","name":"Путь","is_active":true},
    {"id":"other","name":"Другая квартира","is_active":true,"household_id":"elsewhere"},
    {"id":"dup","name":"Дубль","is_active":true},{"id":"dup","name":"Дубль 2","is_active":true}]"""

private class RemoteApi:Wire{
    val posts=CopyOnWriteArrayList<Pair<String,String>>()
    var verdict="DONE"
    var scenarioStatus="ok"
    var responseId:String?=null
    fun action():JsonObject=JsonParser.parseString(posts.last().second).asJsonObject
        .getAsJsonArray("devices").single().asJsonObject.getAsJsonArray("actions").single().asJsonObject
    fun state()=action().getAsJsonObject("state")
    override fun send(url:String,token:String?,body:String?):Response{
        check(token=="test")
        val response=when(url){
            "$API/user/info"->"""{"status":"ok","households":[{"id":"flat","name":"Дом"}],
                "devices":[$remoteJson,$stationJson,$noCommands],"scenarios":$catalog}"""
            "$API/devices/actions"->{
                posts.add(url to checkNotNull(body))
                val device=JsonParser.parseString(body).asJsonObject.getAsJsonArray("devices").single().asJsonObject
                val id=responseId?:device["id"].asString
                val type=action()["type"].asString
                val instance=state()["instance"].asString
                """{"status":"ok","devices":[{"id":"$id","capabilities":[{"type":"$type",
                    "state":{"instance":"$instance","action_result":{"status":"$verdict"}}}]}]}"""
            }
            "$API/scenarios/music-1/actions"->{
                posts.add(url to checkNotNull(body))
                """{"status":"$scenarioStatus"}"""
            }
            else->{
                check(body==null && url.startsWith("$API/devices/"))
                val info=when(url.substringAfterLast('/')){
                    "speaker"->stationJson
                    "tv"->remoteJson
                    "basic"->noCommands
                    else->error("unexpected device")
                }
                info.replaceFirst("{","""{"status":"ok",""")
            }
        }
        return Response(200,response)
    }
}

fun remoteTests(folder:File,verify:(String,Boolean)->Unit){
    val draft=stationDraftUri("Включи рок &domain=wrong + 2")
    verify("draft has a fixed destination and one encoded text parameter",
        draft.startsWith("tg://resolve?domain=alice_speaker_bot&text=") && draft.count{it=='&'}==1 &&
        java.net.URLDecoder.decode(draft.substringAfter("&text="),"UTF-8")=="Включи рок &domain=wrong + 2")
    val wire=RemoteApi()
    val api=Yandex(wire)
    val write=Session("test",true,0)
    val read=Session("test",false,0)
    val home=api.homes(write).single()
    val (tv,speaker,mini)=home.devices.map{api.detail(write,it)}
    val music=home.scenarios.single()
    verify("only active, unique scenarios from this home or account",music.name=="Музыка")
    verify("TV and speaker capabilities survive inventory and detail reads",
        tv.kind==Kind.REMOTE && tv.remote.keys.size==11 && speaker.kind==Kind.STATION &&
        speaker.remote.speech.size==2 && mini.isStation && mini.remote.speech.isEmpty())
    val vol=tv.remote.keys.single{it.label=="Громкость −"}
    api.press(write,tv,vol)
    verify("remote sends exactly one relative step",wire.posts.size==1 &&
        wire.state()["relative"].asBoolean && wire.state()["value"].asInt == -1)
    api.press(write,speaker,speaker.remote.keys.single{it.label=="Громкость +"})
    verify("speaker honors supplied step",wire.state()["value"].asInt==2)
    api.press(write,tv,tv.remote.keys.single{it.label=="Канал +"})
    verify("IR channel is relative",wire.state()["instance"].asString=="channel" && wire.state()["relative"].asBoolean)
    api.press(write,tv,tv.remote.keys.single{it.label=="Пауза"})
    verify("pause is an absolute toggle",wire.state()["value"].asBoolean && !wire.state().has("relative"))
    api.press(write,tv,tv.remote.keys.single{it.label=="Вверх"})
    verify("learned button uses exact instance",wire.state()["instance"].asString=="4" &&
        wire.action()["type"].asString=="devices.capabilities.custom.button" && wire.state()["value"].asBoolean)
    api.press(write,tv,tv.remote.keys.single{it.label=="Вход HDMI1"})
    verify("source identifier unchanged",wire.state()["value"].asString=="hdmi1")
    val phrase="Включи «Зиму»"
    api.station(write,speaker,StationAction.COMMAND,phrase)
    verify("station text is a string",wire.state()["instance"].asString=="text_action" &&
        wire.state()["value"].asString==phrase)
    api.station(write,speaker,StationAction.SPEAK,phrase)
    verify("TTS is independent of text commands",wire.state()["instance"].asString=="tts" &&
        wire.state().getAsJsonObject("value")["text"].asString==phrase)
    api.runScenario(write,home,music)
    verify("scenario POST uses just the scenario id",wire.posts.last()==Pair("$API/scenarios/music-1/actions",""))
    fun blocked(action:()->Unit)=runCatching(action).exceptionOrNull() is Problem
    val before=wire.posts.size
    verify("unsupported, stale and read-only actions never reach the network",
        blocked{api.press(read,tv,vol)} && blocked{api.press(write,tv.copy(online=false),vol)} &&
        blocked{api.press(write,tv.copy(readAt=0),vol)} && blocked{api.press(write,tv,vol.copy(instance="locked"))} &&
        blocked{api.station(write,mini,StationAction.COMMAND,phrase)} &&
        blocked{api.station(read,speaker,StationAction.COMMAND,phrase)} &&
        blocked{api.station(write,speaker,StationAction.SPEAK," ")} &&
        blocked{api.station(write,speaker,StationAction.COMMAND,"я".repeat(251))} &&
        blocked{api.runScenario(read,home,music)} && blocked{api.runScenario(write,home,music.copy(id="../bad"))} &&
        blocked{api.runScenario(write,home.copy(scenarios=emptyList()),music)} && wire.posts.size==before)
    wire.verdict="ERROR"
    verify("no retry on missing acknowledgement",blocked{api.press(write,tv,vol)} && wire.posts.size==before+1)
    wire.verdict="DONE";wire.responseId="other"
    verify("another speaker cannot confirm our request",blocked{api.station(write,speaker,StationAction.COMMAND,phrase)})
    wire.scenarioStatus="error"
    verify("HTTP 200 with a scenario error is not success",blocked{api.runScenario(write,home,music)})
    remoteUi(folder,verify)
}

private fun remoteUi(folder:File,verify:(String,Boolean)->Unit){
    val host=TestPlatform()
    val panel=Panel(Plan(),host){}
    val hub=Hub(panel,host,Yandex(Wire{_,_,_->error("Unexpected network in local simulation")}))
    var time=0L
    panel.clock={time}
    val menu=panel.radial
    fun draw(){time+=300_000_000L;panel.render()}
    fun press(id:String){
        val spot=menu.spot(id)?:error("Missing $id in "+menu.ids)
        panel.press(spot);panel.release(spot);draw()
    }
    fun open(key:String){menu.close();panel.pickOnMap(panel.plan.devices.indexOfFirst{it.key==key});draw()}
    try{
        hub.openPractice();draw()
        host.choices.add(3);hub.menu()
        val learned=host.options.indexOfFirst{it.startsWith("Гирлянда · ИК")}
        verify("IR-only virtual device appears next to TV and Station",learned>=0 &&
            host.options.any{it.startsWith("Пульт ТВ")} && host.options.any{it.startsWith("Станция")})
        host.choices.addAll(listOf(3,learned,1));hub.menu()
        verify("named learned buttons accessible without a map icon",host.options==listOf("Питание","Сменить режим"))
        open("test-remote");press("remote")
        verify("six remote buttons and paging",menu.ids.count{it.startsWith("key:")}==6 && "next" in menu.ids)
        check(ImageIO.write(panel.render(),"png",File(folder,"remote.png")))
        press(menu.ids.first{it.contains("custom.button")})
        verify("IR asks about the specific button",host.confirmation.contains("Меню") && host.confirmation.contains("Пульт ТВ"))
        press("next")
        verify("remaining keys can be reached",menu.ids.count{it.startsWith("key:")}==4)
        press("back")
        open("test-station")
        verify("speaker has remote, speech and scenarios",menu.ids.containsAll(listOf("remote","station:COMMAND","station:SPEAK","scenarios")))
        host.inputValue="Включи музыку"
        press("station:COMMAND")
        verify("station confirms text on the selected speaker",host.inputValue in host.confirmation && "Станция" in host.confirmation)
        host.choices.add(0);press("scenarios")
        verify("scenario opens a separate confirmation","Праздничная музыка" in host.confirmation)
        hub.stationDraft()
        verify("test home never opens Telegram",host.draft==null)
    }finally{hub.close()}

    val liveHost=TestPlatform().apply{access=Session("test",true,0)}
    val livePanel=Panel(Plan(),liveHost){}
    val wire=RemoteApi()
    val live=Hub(livePanel,liveHost,Yandex(wire))
    try{
        live.start()
        liveHost.waitFor{live.data.size==3 && !live.syncing}
        liveHost.approve=false;liveHost.choices.add(0);live.scenarioMenu()
        live.stationCommand("speaker",StationAction.COMMAND)
        live.stationDraft()
        verify("cancel prevents both scenario and text requests",wire.posts.isEmpty() && liveHost.draft==null)
        liveHost.approve=true;liveHost.inputValue="Включи джаз"
        live.stationDraft()
        verify("Telegram draft only after confirmation, without an API command",
            liveHost.draft=="Включи джаз" && wire.posts.isEmpty() && "@alice_speaker_bot" in liveHost.confirmation)
        liveHost.approve=true;liveHost.choices.add(0);live.scenarioMenu()
        liveHost.waitFor{live.status=="Яндекс принял команду"}
        verify("account shortcut executes a scenario once",wire.posts.size==1)
        val button=live.data.getValue("tv").remote.keys.first{it.relative}
        live.pressRemote("tv",button)
        live.pressRemote("tv",button)
        liveHost.waitFor{live.status=="Яндекс принял команду"}
        verify("pending command suppresses double taps",wire.posts.size==2)
    }finally{live.close()}
}
