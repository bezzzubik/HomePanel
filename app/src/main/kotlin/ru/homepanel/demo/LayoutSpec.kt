package ru.homepanel.demo

import com.google.gson.Gson

// A plan stores edited positions. The template supplies the topology and factory defaults.
data class LayoutSpec(
    val schema:Int, val axes:List<Int>, val rooms:List<String>, val doors:List<Door>,
    val devices:List<Device>, val labels:List<String>, val spacing:List<Int>,
    val areas:List<List<Int>>, val lines:List<List<Int>>, val leftDoors:List<Int>
) {
    fun checkLayout():LayoutSpec {
        require(schema==1 && axes.size==12 && spacing.size==10 && labels.size==12)
        require(rooms.size==5 && doors.size==5 && devices.size<=100)
        require((rooms+labels).all { it.isNotBlank() && it.length<=48 && it.none(Char::isISOControl) })
        require(devices.all { it.name.isNotBlank() && it.name.length<=64 && it.kind in Kind.values() &&
            it.zone in 0..5 && it.u in 0.0..1.0 && it.v in 0.0..1.0 && it.key=="" && it.alias=="" && it.lastZone == -1 })
        require(doors.all {it.width in 35..105 && it.offset in 0.0..1.0 && it.side in 0..3})
        require(axes.all{it in -180..1150} && axes[5]<=1100 && spacing.all{it in 40..400})
        require(areas.size==6 && areas.all { it.size==4 && it.all{v->v in 0..5} && it[0]<it[2] && it[1]<it[3] })
        val boxes=areas.map{(x,y,r,b)->Box(x.toDouble(),y.toDouble(),(r-x).toDouble(),(b-y).toDouble())}
        require(boxes.indices.none{i -> boxes.take(i).any{it.overlaps(boxes[i])}})
        require(lines.size in 5..48 && lines.all { it.size==3 && it[0] in 0..11 && it[1] in 0..4 && it[2] in it[1]+1..5 })
        require(leftDoors.size<=5 && leftDoors.all { it in 1..4 })
        val geometry=WallGeometry(this)
        require(geometry.valid(axes))
        val rects=areas.map{(x,y,r,b)->Box(axes[x].toDouble(),axes[y+6].toDouble(),
            (axes[r]-axes[x]).toDouble(),(axes[b+6]-axes[y+6]).toDouble())}
        require(rects.indices.none{i->rects.take(i).any{it.overlaps(rects[i])}})
        return this
    }

    companion object {
        // A fictional two-wing studio. Axis indices describe a vertical or horizontal edge.
        val demo = LayoutSpec(
            1, listOf(0,100,360,600,860,970, 0,95,315,470,655,780),
            listOf("Кухня","Спальня","Холл","Студия","Мастерская"),
            listOf(Door(.5,82),Door(.62,72),Door(.46,76),Door(.45,65),Door(.36,70)),
            listOf(
                Device("Подвес",Kind.LIGHT,0,.39,.61,true),
                Device("Чайник",Kind.KETTLE,0,.78,.61),
                Device("Бра",Kind.LIGHT,1,.28,.62,true),
                Device("Датчик движения",Kind.MOTION,2,.51,.65),
                Device("Свет в студии",Kind.LIGHT,3,.43,.67),
                Device("Розетка",Kind.SOCKET,1,.73,.62,false,false)
            ),
            listOf("Мастерская · слева","Студия · слева","Холл · слева","Холл · справа",
                "Спальня · справа","Кухня · справа","Северный фасад","Студия · сверху",
                "Кухня / спальня","Студия / мастерская","Спальня · снизу","Южный фасад"),
            listOf(60,170,155,190,60, 70,140,85,110,80),
            listOf(listOf(3,0,5,2),listOf(3,2,4,4),listOf(2,0,3,2),
                listOf(1,1,2,3),listOf(0,3,2,5),listOf(2,2,3,5)),
            listOf(listOf(6,2,3),listOf(3,0,2),listOf(3,2,4),listOf(2,1,3),listOf(2,3,5),
                listOf(6,3,5),listOf(5,0,2),listOf(8,3,5),listOf(4,2,4),listOf(10,3,4),
                listOf(3,4,5),listOf(11,0,3),listOf(0,3,5),listOf(9,0,2),listOf(1,1,3),
                listOf(7,1,2),listOf(2,0,1)), listOf(3,4)
        ).checkLayout()

        var active:LayoutSpec = demo
            private set
        var geometry=WallGeometry(active)
            private set
        fun parse(json:String):LayoutSpec {
            require(json.length in 2..65536)
            return Gson().fromJson(json,LayoutSpec::class.java).checkLayout()
        }
        fun activate(profile:LayoutSpec) {
            active=profile.checkLayout()
            geometry=WallGeometry(active)
        }
    }
}
