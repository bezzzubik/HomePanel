package ru.homepanel.demo

import kotlin.math.*

const val PAPER = 0xF5F6F2
const val WHITE = 0xFFFFFF
const val INK = 0x1D3433
const val GREEN = 0x176552
const val MINT = 0xE2F2EB
const val LIGHT = 0xF0F3EF
const val GRAY = 0x637572
const val FAINT = 0xDDE5DF
const val GOLD = 0xFFD37C
const val RED = 0xA13D32

interface Paintboard {
    fun clip(rect:Box)
    fun dots(points:FloatArray,radius:Double,fill:Int){
        for(i in points.indices step 2)circle(Pt(points[i].toDouble(),points[i+1].toDouble()),radius,fill)
    }
    fun spectrum(center:Pt,radius:Double)
    fun restore()
    fun rect(rect:Box,radius:Double,fill:Int)
    fun line(a:Pt,b:Pt,color:Int,thick:Double)
    fun circle(p:Pt,radius:Double,fill:Int)
    fun text(s:String,p:Pt,size:Double,color:Int=INK,bold:Boolean=false,align:Double=0.0)
    fun width(s:String,size:Double,bold:Boolean=false):Double
}

fun Paintboard.fitted(s:String,p:Pt,maxWidth:Double,size:Double,color:Int=INK,bold:Boolean=false,align:Double=0.0) {
    var label=s
    if(width(label,size,bold)>maxWidth){
        while(label.isNotEmpty() && width("$label…",size,bold)>maxWidth) label=label.dropLast(1)
        label+="…"
    }
    text(label,p,size,color,bold,align)
}
fun Paintboard.border(box:Box,r:Double,fill:Int,edge:Int=FAINT,stroke:Double=1.0) {
    rect(box,r,edge); rect(box.pad(stroke),max(0.0,r-stroke),fill)
}

// All icons share a 24-unit view box and render identically on Android and the desktop.
fun Paintboard.icon(id:String,c:Pt,size:Double,col:Int=INK,weight:Double=1.9) {
    val k=size/24
    fun p(x:Int,y:Int)=Pt(c.x+(x-12)*k,c.y+(y-12)*k)
    fun path(vararg coords:Int){
        for(i in 2 until coords.size step 2)
            line(p(coords[i-2],coords[i-1]),p(coords[i],coords[i+1]),col,weight*k)
    }
    fun arc(x:Int,y:Int,r:Int,from:Int=0,to:Int=360) {
        fun q(deg:Int):Pt { val a=Math.toRadians(deg.toDouble());return p(x,y)+Pt(cos(a),sin(a))*(r*k) }
        var a=q(from)
        for(i in (from+12)..(to+11) step 12) { val b=q(min(to,i));line(a,b,col,weight*k);a=b }
    }
    when(id) {
        "eye","eyeOff" -> {
            path(2,12,5,8,9,6,15,6,19,8,22,12,19,16,15,18,9,18,5,16,2,12)
            arc(12,12,3);if(id=="eyeOff")path(3,3,21,21)
        }
        "group" -> {arc(7,7,3);arc(17,7,3);arc(7,17,3);arc(17,17,3)}
        "sun" -> {
            arc(12,12,5)
            for(i in 0..7){val a=i*PI/4;val u=Pt(cos(a),sin(a));line(c+u*(8*k),c+u*(10.3*k),col,weight*k)}
        }
        "preset" -> {path(9,3,11,9,17,11,11,13,9,20,7,13,1,11,7,9,9,3)
            path(18,2,18,8);path(15,5,21,5);path(18,15,18,21);path(15,18,21,18)}
        "info" -> {arc(12,12,9);path(12,11,12,17);circle(p(12,7),k*1.2,col)}
        "heat" -> {for(x in listOf(6,12,18))path(x,20,x-2,16,x,12,x+1,8,x,4)}
        "fire" -> {
            path(11,2,15,6,16,10,18,8,20,13,20,16,18,20,15,22,9,22,6,20,4,16,4,13,6,9,7,13,10,9,11,5,11,2)
            path(9,21,8,18,9,15,12,12,13,15,16,18,15,21)
        }
        "tree" -> {
            path(12,2,6,9,9,9,4,14,8,14,3,19,21,19,16,14,20,14,15,9,18,9,12,2)
            path(12,19,12,22)
        }
        "aurora" -> for(y in listOf(7,12,17))path(2,y+2,6,y-2,9,y-2,15,y+2,18,y+2,22,y-2)
        "snow" -> for(i in 0..5){
            val angle=i*PI/3
            val u=Pt(cos(angle),sin(angle))*k
            val v=Pt(-u.y,u.x)
            line(c,c+u*10.0,col,weight*k)
            for(side in listOf(-1.0,1.0))line(c+u*5.0,c+u*8.0+v*(side*3),col,weight*k)
        }
        "effects" -> {
            path(2,5,7,8,12,9,17,8,22,5)
            for(x in listOf(4,12,20)){
                val y=if(x==12)16 else 13
                path(x,y-6,x,y-3);arc(x,y,3)
            }
        }
        "drop" -> {path(12,2,18,11,19,15,18,18,15,21,9,21,6,18,5,15,6,11,12,2);path(9,14,10,17,12,18)}
        "home" -> path(2,10,12,2,22,10,22,21,15,21,15,15,14,13,12,12,10,13,9,15,9,21,2,21,2,10)
        "bulb" -> {arc(12,9,7,140,400);path(7,14,9,17,15,17,17,14);path(10,21,14,21)}
        "plug" -> {arc(12,12,9);path(9,11,9,13);path(15,11,15,13)}
        "remote" -> {
            path(8,2,16,2,18,4,18,20,16,22,8,22,6,20,6,4,8,2)
            arc(12,9,3)
            for(x in listOf(10,14))for(y in listOf(15,18))circle(p(x,y),k,col)
        }
        "speaker" -> {
            path(5,5,7,3,17,3,19,5,19,19,17,21,7,21,5,19,5,5)
            path(6,7,18,7);arc(12,14,4);circle(p(12,14),k,col)
        }
        "kettle" -> {path(7,6,16,6,18,18,17,20,5,20,4,18,6,12,2,8,7,9,7,6)
            path(16,7,20,7,22,10,21,15,18,16);path(9,3,14,3);path(12,11,12,15)}
        "motion" -> {circle(p(12,12),2.3*k,col);for(r in listOf(6,10)){arc(12,12,r,-53,53);arc(12,12,r,127,233)}}
        "plan" -> {path(3,3,21,3,21,21,3,21,3,3);path(10,3,10,14);path(10,10,15,10);path(19,10,21,10);path(10,19,10,21)}
        "devices" -> {path(5,3,5,7);path(5,13,5,21);path(12,3,12,13);path(12,19,12,21)
            path(19,3,19,6);path(19,12,19,21);arc(5,10,2);arc(12,16,2);arc(19,9,2)}
        "door" -> {path(4,21,4,4,19,4,19,21);path(4,4,14,2,14,19,4,21);path(11,11,11,12)}
        "plus" -> {path(5,12,19,12);path(12,5,12,19)}
        "minus" -> path(5,12,19,12)
        "undo" -> {path(8,4,3,9,8,14);path(3,9,15,9,19,10,21,14,20,18,17,20,12,20)}
        "redo" -> {path(16,4,21,9,16,14);path(21,9,9,9,5,10,3,14,4,18,7,20,12,20)}
        "fit" -> {path(3,9,3,3,9,3);path(15,3,21,3,21,9);path(21,15,21,21,15,21);path(9,21,3,21,3,15)}
        "edit" -> {path(3,21,4,15,17,2,22,7,9,20,3,21);path(14,5,19,10)}
        "trash" -> {path(3,6,21,6);path(6,6,7,21,17,21,18,6);path(9,5,9,3,15,3,15,5);path(10,10,10,17);path(14,10,14,17)}
        "close" -> {path(6,6,18,18);path(6,18,18,6)}
        "up" -> path(6,15,12,9,18,15)
        "down" -> path(6,9,12,15,18,9)
        "right" -> path(9,6,15,12,9,18)
        "left" -> path(15,6,9,12,15,18)
        "check" -> path(3,12,9,18,21,5)
        "move" -> {path(3,12,21,12);path(12,3,12,21);path(6,9,3,12,6,15);path(18,9,21,12,18,15)
            path(9,6,12,3,15,6);path(9,18,12,21,15,18)}
        "power" -> {path(12,2,12,11);arc(12,13,8,-54,234)}
        "sensor" -> {path(9,15,9,5,10,3,14,3,15,5,15,15);arc(12,17,4,-42,222);path(12,10,12,17)}
        "refresh" -> {arc(12,12,8,-70,210);path(16,3,20,7,21,2)}
        "cloud" -> {path(6,19,4,19,2,17,2,13,4,11,6,11,7,7,10,5,14,5,17,8,18,11,20,11,22,13,22,17,20,19,6,19)}
    }
}

fun Paintboard.deviceBadge(d:Device,p:Pt,r:Double,selected:Boolean=false,onMap:Boolean=false,waiting:Boolean=false) {
    val tone=when {
        waiting -> 0xDCE2E0 to GRAY
        !d.online -> LIGHT to GRAY
        d.kind==Kind.MOTION && d.on -> 0xB9F0DD to GREEN
        d.kind==Kind.MOTION || d.kind==Kind.SENSOR -> 0xD5EBFF to 0x295E87
        d.on -> GOLD to 0x674100
        else -> (if(onMap) WHITE else LIGHT) to INK
    }
    if(onMap) {
        circle(p+Pt(0.0,2.4),r+2,0xC8D1C9)
        circle(p,r+2,WHITE)
    }
    if(selected){circle(p,r+5,GREEN);circle(p,r+2,WHITE)}
    circle(p,r,tone.first); icon(d.kind.icon,p,r*1.12,tone.second)
    if(!d.online && !waiting) {
        val corner=p+Pt(r*.74,-r*.73)
        circle(corner,r*.33,WHITE);circle(corner,r*.26,GRAY)
        line(corner-Pt(r*.11,0.0),corner+Pt(r*.11,0.0),WHITE,1.5)
    }
}

class Camera {
    var editingRooms=false
    var zoom=1.0
        private set
    var pan=Pt(0.0,0.0)
    val map=Box(24.0,100.0,770.0,676.0)
    private var frame=Plan().bounds
    val scale get()=min((map.w-120)/frame.w,(map.h-98)/frame.h)*zoom
    private val center get()=map.center+Pt(4.0,14.0)
    fun align(plan:Plan){frame=plan.bounds}
    fun screen(p:Pt)=center+pan+(p-frame.center)*scale
    fun world(p:Pt)=frame.center+(p-center-pan)*(1/scale)
    fun screen(b:Box):Box {val a=screen(Pt(b.x,b.y));return Box(a.x,a.y,b.w*scale,b.h*scale)}
    fun reset(){pan=Pt(0.0,0.0);zoom=1.0}
    fun shift(move:Pt) {
        val x=map.w*.42*zoom; val y=map.h*.42*zoom
        pan=Pt(move.x.coerceIn(-x,x),move.y.coerceIn(-y,y))
    }
    fun magnify(p:Pt,factor:Double) {
        val prev=zoom; zoom=(zoom*factor).coerceIn(if(editingRooms).45 else 1.0,3.8)
        if(zoom==1.0) reset() else shift(p-center-(p-center-pan)*(zoom/prev))
    }
}
