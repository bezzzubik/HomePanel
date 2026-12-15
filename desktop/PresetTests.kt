package ru.homepanel.demo

import com.google.gson.JsonParser

fun presetTests(verify:(String,Boolean)->Unit){
    val now=System.currentTimeMillis()
    val demo=practiceHouse(now)
    val bulbs=demo.devices.filter{it.kind==Kind.LIGHT}
    val lamp=bulbs.first()
    val pot=demo.devices.first{it.kind==Kind.KETTLE}
    fun fixture(model:String="",whites:IntRange?=null,ids:Set<String> = emptySet())=
        lamp.copy(tone=LightTone(model,whites,scenes=ids))
    val rgb=fixture("rgb")
    val hsv=fixture("hsv")
    val names=setOf("Дневной","Лунный","Закатный","Тёплый","Чтение")
    val palette=lightPresets(listOf(rgb,hsv))
    verify("local RGB and HSV presets",palette.map{it.name}.containsAll(names) && palette.all{
        !it.native && it.target.rgb!=null && it.target.brightness==null && it.target.on==null
    })
    val warm=palette.first{it.name=="Закатный"}.target
    val fading=hsv.copy(tone=LightTone("hsv",hsvLevel=33))
    val hsvWire=warm.action(fading).getAsJsonObject("state").getAsJsonObject("value")
    verify("HSV shade preserves existing value",hsvWire.get("v").asInt==33 && warm.instance(rgb)=="rgb")
    val seen=hsvToRgb(hsvWire.get("h").asDouble,hsvWire.get("s").asDouble,33.0)
    verify("HSV shade correctly confirmed",warm.observed(fading.copy(tone=fading.tone.copy(rgb=seen))))
    val white=fixture(whites=2700..6500)
    val common=lightPresets(listOf(white,fixture("rgb",3000..6000)))
    verify("white-only group common range",common.map{it.name}.containsAll(names) && common.all{
        it.target.kelvin?.let{k->k in 3000..6000}==true
    } && common.map{it.target}.distinct().size==common.size)
    val fixed=lightPresets(listOf(fixture(whites=4500..4500)))
    verify("fixed whites do not duplicate presets",fixed.size==1 && fixed.first().target.kelvin==4500)
    verify("no invented preset capability",lightPresets(listOf(rgb,white)).isEmpty() &&
        lightPresets(listOf(fixture())).isEmpty() && lightPresets(listOf(rgb,pot)).isEmpty())
    val choices=lightPresets(bulbs)
    verify("one native reading preset replaces local fallback",choices.single{it.name=="Чтение"}.target.scene=="reading")
    val scene=choices.first{it.name=="Океан"}.target
    val shown=simulate(lamp,scene,now)
    verify("demo native scene shown",scene.observed(shown) && shown.data.any{it.name=="Режим света" && it.value=="Океан"})
    verify("demo white selection clears scene",!scene.observed(simulate(shown,Target(kelvin=4000),now)))
    var posts=0
    var requested=""
    val api=Yandex(Wire{url,token,body->
        check(token=="fake")
        if(url=="$API/devices/actions"){
            posts++;requested=body!!
            Response(200,"""{"status":"ok","devices":[{"id":"a","capabilities":[{"type":"devices.capabilities.color_setting",
                "state":{"instance":"scene","action_result":{"status":"DONE"}}}]}]}""")
        }else{
            val id=url.substringAfterLast("/")
            val available=if(id=="a")"""{"id":"ocean"},{"id":"reading"},{"id":"ocean"},{"id":42},{"id":"bad id"}"""
                else """{"id":"party"},{"id":"reading"}"""
            Response(200,"""{"status":"ok","id":"$id","state":"online","capabilities":[
                {"type":"devices.capabilities.color_setting","parameters":{"color_scene":{"scenes":[$available]}},
                 "state":{"instance":"scene","value":"reading"}}]}""")
        }
    })
    val session=Session("fake",true,0L)
    val a=api.detail(session,lamp.copy(id="a"))
    val b=api.detail(session,lamp.copy(id="b"))
    verify("parse scenes and current mode",a.tone.scenes==setOf("ocean","reading") &&
        a.tone.scene=="reading" && a.data.single{it.type=="scene"}.value=="Чтение")
    val group=lightPresets(listOf(a,b))
    verify("native scenes use full intersection",group.single().native && group.single().target.scene=="reading")
    verify("no unsupported scene sent",runCatching{api.lights(session,listOf(a,b),scene)}.isFailure &&
        runCatching{api.command(session,a,Target(rgb=12,scene="ocean"))}.isFailure && posts==0)
    api.command(session,a,scene)
    val action=JsonParser.parseString(requested).asJsonObject.getAsJsonArray("devices").single().asJsonObject
        .getAsJsonArray("actions").single().asJsonObject
    val state=action.getAsJsonObject("state")
    verify("scene id string on color_setting wire",posts==1 && action.get("type").asString=="devices.capabilities.color_setting" &&
        state.get("instance").asString=="scene" && state.get("value").asString=="ocean" && !state.has("relative"))
}
