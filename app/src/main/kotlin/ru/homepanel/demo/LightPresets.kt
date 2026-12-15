package ru.homepanel.demo

data class LightPreset(val name:String,val color:Int,val target:Target,val native:Boolean)

private val identifier=Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}")
fun validSceneId(id:String)=identifier.matches(id)

// Visual hints for modes provided by the lamp. The API only receives the id.
private val scenes=mapOf(
    "alarm" to ("Тревога" to 0xEB474D), "alice" to ("Алиса" to 0x8B6DF7),
    "candle" to ("Свеча" to 0xFFAA46), "dinner" to ("Ужин" to 0xF5C081),
    "fantasy" to ("Фантазия" to 0xAA7DFF), "garland" to ("Гирлянда" to 0x47CC94),
    "jungle" to ("Джунгли" to 0x49AD67), "movie" to ("Кино" to 0x7388C4),
    "neon" to ("Неон" to 0xED54DC), "night" to ("Ночь" to 0x6566AB),
    "ocean" to ("Океан" to 0x26B3D4), "party" to ("Вечеринка" to 0xEF6BA1),
    "reading" to ("Чтение" to 0xFFEACD), "rest" to ("Отдых" to 0x83CAB1),
    "romance" to ("Романтика" to 0xEA7891), "siren" to ("Сирена" to 0xE8554B),
    "daylight" to ("Дневной" to 0xFFF9F1), "moonlight" to ("Лунный" to 0xABC8FF),
    "sunset" to ("Закатный" to 0xFF794B), "sunrise" to ("Рассвет" to 0xFFB098)
)
fun lightSceneName(id:String)=scenes[id]?.first?:id.replace('_',' ').replaceFirstChar{it.uppercase()}

// Static shades, not animations. Fallback on a white-only lamp is the nearest
// supported white temperature. Never change power or issue a second command.
private data class Shade(val name:String,val rgb:Int,val kelvin:Int,val preferColor:Boolean)
private val shades=listOf(
    Shade("Дневной",0xFFF9F1,5600,false),
    Shade("Лунный",0xABC8FF,6500,true),
    Shade("Закатный",0xFF794B,2700,true),
    Shade("Тёплый",0xFFCB92,3400,false),
    Shade("Чтение",0xFFEACD,4500,false),
    Shade("Свеча",0xFFAA46,1500,true)
)

fun lightPresets(lamps:List<Thing>):List<LightPreset>{
    if(lamps.isEmpty() || lamps.any{it.kind!=Kind.LIGHT || it.home!=lamps[0].home})return emptyList()
    val commonIds=lamps.first().tone.scenes.filter{id->
        validSceneId(id) && lamps.all{id in it.tone.scenes}
    }
    val modes=commonIds.map{id->
        LightPreset(lightSceneName(id),scenes[id]?.second?:0x709F99,Target(scene=id),true)
    }.toMutableList()
    val whites=commonWhites(lamps)
    val color=lamps.all{it.tone.colored}
    val result=mutableListOf<LightPreset>()
    for(shade in shades){
        val mode=modes.firstOrNull{it.name==shade.name}
        if(mode!=null){result+=mode;modes.remove(mode);continue}
        val target=when{
            color && (shade.preferColor || whites==null || shade.kelvin !in whites)->
                Target(rgb=shade.rgb,preserveLevel=true)
            whites!=null->{
                val k=shade.kelvin.coerceIn(whites)
                // Narrow or fixed-temperature lamps must not get several names
                // for the same setting. Pick the most faithful of those shades.
                val best=shades.filter{it.kelvin.coerceIn(whites)==k}
                    .minByOrNull{kotlin.math.abs(it.kelvin-k)}
                if(best!=shade)continue
                Target(kelvin=k)
            }
            else->continue
        }
        result+=LightPreset(shade.name,shade.rgb,target,false)
    }
    return result+modes
}
