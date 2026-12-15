package ru.homepanel.demo

import java.io.File
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities
import javax.imageio.ImageIO
import kotlin.random.Random

private class TestActions:Actions{
    var accept=true
    var notices=0
    override fun input(title:String,current:String,done:(String)->Unit){done("Новое имя")}
    override fun confirm(message:String,ok:()->Unit){if(accept)ok()}
    override fun notice(message:String){notices++}
}

fun main(args:Array<String>){
    val folder=File(args[0])
    val prompts=TestActions()
    var saved=ByteArray(0)
    val demo=Plan()
    val ui=Panel(demo,prompts){saved=Storage.encode(it)}
    var tests=0
    fun verify(name:String,condition:Boolean){check(condition){name};println("PASS $name");tests++}
    fun tap(x:Double,y:Double) {ui.render();val p=Pt(x,y);ui.press(p);ui.release(p)}
    fun drag(a:Pt,b:Pt) {ui.render();ui.press(a);ui.move(b);ui.release(b)}
    fun device(i:Int)=ui.cam.screen(ui.plan.where(ui.plan.devices[i]))
    fun snap(name:String){check(ImageIO.write(ui.render(),"png",File(folder,"$name.png")))}
    snap("overview")
    verify("template round trip",LayoutSpec.parse(com.google.gson.Gson().toJson(LayoutSpec.demo))==LayoutSpec.demo)
    verify("invalid template rejected",runCatching{LayoutSpec.parse("{}")}.isFailure)
    verify("rooms do not overlap",demo.zones.indices.all{i->demo.zones.take(i).none{it.overlaps(demo.zones[i])}})
    verify("initial plan",demo.valid() && demo.zones.size==6 && demo.rooms.size==5)
    val entry=demo.walls[0].opening(demo.doors[0])
    verify("entry at top of hall",entry.a.y==demo.bounds.y && entry.a.x>demo.zones[2].x && entry.b.x<demo.zones[2].r)
    val a=device(0)
    var moment=1_000_000_000L
    ui.clock={moment}
    tap(a.x,a.y)
    verify("overview opens controls",ui.radial.open && ui.plan.devices[0].on)
    moment+=300_000_000;ui.render()
    val power=ui.radial.spot("power")!!
    tap(power.x,power.y)
    verify("overview tap",!ui.plan.devices[0].on)
    tap(732.0,655.0)
    tap(1206.0,590.0)
    moment+=300_000_000;ui.render()
    verify("unavailable device",ui.radial.owner==5 && !ui.plan.devices[5].on && "power" !in ui.radial.ids)
    tap(732.0,655.0)
    tap(1090.0,719.0)
    verify("all lights off",ui.plan.devices.none{it.kind==Kind.LIGHT && it.on})
    ui.undo();ui.undo()
    tap(593.0,50.0)
    verify("devices tab",ui.mode==Mode.DEVICES)
    val target=ui.cam.screen(demo.zones[5].center)
    drag(device(0),target)
    verify("move to hall",ui.plan.devices.first().zone==5 && device(0).distance(target)<1.0)
    val moved=ui.plan
    verify("persistence",Storage.decode(saved)==moved)
    verify("damaged file rejected",Storage.decode(saved.copyOf(saved.size-2))==null)
    drag(device(0),Pt(700.0,675.0))
    verify("outside drop cancelled",ui.plan==moved)
    drag(device(0),device(2))
    verify("collision refused",ui.plan==moved)
    tap(686.0,725.0)
    verify("undo drag",ui.plan==demo)
    tap(744.0,725.0)
    verify("redo drag",ui.plan==moved)
    ui.undo()
    snap("devices")
    tap(1199.0,146.0);tap(1117.0,361.0);tap(1032.0,714.0)
    verify("add socket",ui.plan.devices.size==7 && ui.plan.devices.last().kind==Kind.SOCKET)
    tap(910.0,648.0)
    verify("rename device",ui.plan.devices.last().name=="Новое имя")
    prompts.accept=false;tap(1199.0,650.0)
    verify("cancel deletion",ui.plan.devices.size==7)
    prompts.accept=true;tap(1199.0,650.0)
    verify("delete device",ui.plan==demo)
    tap(797.0,46.0)
    verify("floor tab",ui.mode==Mode.PLAN)
    snap("floor")
    val wall=ui.cam.screen(demo.walls[7].along(.5))
    drag(wall,wall+Pt(0.0,34.0))
    val q=ui.plan
    verify("move shared wall",q.axes[8]>demo.axes[8] && q.zones[0].b==q.zones[1].y && q.zones[1].b==demo.zones[1].b)
    verify("relative device anchors",q.devices==demo.devices && q.where(q.devices.first()).y>demo.where(demo.devices.first()).y)
    tap(1026.0,222.0)
    verify("openings tab",ui.tool==Tool.DOOR)
    val handle=ui.cam.screen(entry.along(.5))
    drag(handle,handle+Pt(15.0,0.0))
    verify("slide front door",ui.plan.doors.first().offset>.5)
    tap(1195.0,534.0)
    verify("adjust opening width",ui.plan.doors.first().width==87)
    tap(1040.0,598.0)
    verify("close opening",!ui.plan.doors.first().visible)
    tap(1050.0,472.0)
    verify("restore opening",ui.plan.doors.first().visible)
    tap(1180.0,224.0)
    val room=ui.cam.screen(q.zones[1].center)
    tap(room.x,room.y);tap(1030.0,470.0)
    verify("rename bedroom",ui.plan.rooms[1]=="Новое имя")
    verify("plan round trip",Storage.decode(saved)==ui.plan)
    tap(1030.0,662.0)
    verify("restore original plan",ui.plan==demo)
    val focus=Pt(371.0,252.0);val coord=ui.cam.world(focus)
    ui.zoom(focus,1.8)
    verify("zoom under pointer",ui.cam.screen(coord).distance(focus)<.01)
    tap(70.0,244.0)
    verify("fit viewport",ui.cam.zoom==1.0)
    ui.select(Mode.DEVICES)
    val temp=device(2)
    ui.press(temp);ui.move(target);ui.cancel()
    verify("cancel gesture",ui.plan==demo)
    val random=Random(1702)
    var sample=demo
    repeat(1500){n->
        sample=sample.wall(random.nextInt(12),random.nextDouble(-500.0,1300.0))
        val i=random.nextInt(5)
        sample=sample.slide(i,Pt(random.nextDouble(1300.0),random.nextDouble(1300.0)))
        check(sample.valid() && sample.zones.all{it.w>0 && it.h>0})
        check(sample.devices.all{sample.zoneAt(sample.where(it))==it.zone})
        for((j,d) in sample.doors.withIndex()){
            val s=sample.walls[j];val door=s.opening(d)
            check(s.fraction(door.a)>0 && s.fraction(door.b)<1)
        }
        if(n%150==0)Panel(sample,prompts){}.render()
    }
    verify("1500 geometry mutations",sample.valid())
    val empty=demo.copy(devices=emptyList())
    val small=Panel(empty,prompts){}
    small.select(Mode.DEVICES);small.render();small.addDevice();small.deleteDevice();small.render()
    verify("empty device list",small.plan==empty)
    val h=History(demo){}
    repeat(85){h.commit(h.plan.copy(rooms=h.plan.rooms.with(0,"Room "+it)))}
    repeat(70){h.undo()}
    verify("bounded undo",!h.undoable && h.redoable && h.plan.rooms[0]=="Room 20")
    // Exercise the real desktop view, its coordinate conversion and the on-disk save file.
    SwingUtilities.invokeAndWait {
        val temp=File(folder,"window-test.dat")
        val view=WindowPanel(temp)
        val canvas=BufferedImage(1120,700,BufferedImage.TYPE_INT_RGB)
        fun paint(window:WindowPanel) {
            window.setSize(1120,700)
            val g=canvas.createGraphics()
            window.paint(g)
            g.dispose()
        }
        fun send(kind:Int,x:Int,y:Int) {
            view.dispatchEvent(MouseEvent(view,kind,System.currentTimeMillis(),0,x*7/8,y*7/8,1,false,MouseEvent.BUTTON1))
            paint(view)
        }
        paint(view)
        send(MouseEvent.MOUSE_PRESSED,602,51);send(MouseEvent.MOUSE_RELEASED,602,51)
        val from=Camera().screen(demo.where(demo.devices.first()))
        val to=Camera().screen(demo.zones[5].center)
        send(MouseEvent.MOUSE_PRESSED,from.x.toInt(),from.y.toInt())
        send(MouseEvent.MOUSE_DRAGGED,to.x.toInt(),to.y.toInt())
        send(MouseEvent.MOUSE_RELEASED,to.x.toInt(),to.y.toInt())
        val stored=Storage.decode(temp.readBytes())!!
        verify("desktop drag and file save",stored.devices.first().zone==5)
        val window2=WindowPanel(temp)
        paint(window2)
        val comparison=Panel(stored,prompts){}.render()
        val at=Camera().screen(stored.where(stored.devices.first()))
        verify("desktop window reopen",canvas.getRGB(((at.x+14)*.875).toInt(),(at.y*.875).toInt())==
            comparison.getRGB(at.x.toInt()+14,at.y.toInt()))
    }
    wallTests(::verify)
    releaseTests(folder,::verify)
    updateTests(folder,::verify)
    integrationTests(folder,::verify)
    capabilityTests(::verify)
    groupTests(::verify)
    presetTests(::verify)
    interactionTests(folder,::verify)
    timingTests(::verify)
    if(System.getenv("GITHUB_EVENT_NAME")=="pull_request"){
        System.setProperty("https.protocols","TLSv1.2")
        val hosts=mutableListOf<String>()
        val online=ReleaseClient(open={u->
            hosts.add(u.host)
            u.toURL().openConnection() as javax.net.ssl.HttpsURLConnection
        })
        val live=online.latest()
        println("LIVE metadata hosts "+hosts.joinToString())
        verify("LIVE current published release metadata",live==PanelRelease(6,"0.4.2",1143311L,
            "a1e1e9078ba86929c185e351c49a02c3e1def833e5e58a35258d8b8067d1f2f5"))
        val out=File(folder,"release-check.tmp")
        try{
            hosts.clear()
            online.download(live,out)
            println("LIVE APK hosts "+hosts.joinToString())
            verify("LIVE public APK verified",out.length()==live.bytes)
        }finally{out.delete()}
        for(hostname in (hosts+"api.github.com").distinct()){
            val c=java.net.URI("https://"+hostname+"/").toURL().openConnection() as javax.net.ssl.HttpsURLConnection
            try {
                c.connectTimeout=10000
                c.readTimeout=10000
                c.requestMethod="HEAD"
                c.instanceFollowRedirects=false
                c.connect()
                val chain=c.serverCertificates.map{(it as java.security.cert.X509Certificate).issuerX500Principal.name}
                println("LIVE TLS 1.2 "+hostname+" issuers "+chain.joinToString(" > "))
            }finally{c.disconnect()}
        }
    }
    println("$tests checks passed")
}
