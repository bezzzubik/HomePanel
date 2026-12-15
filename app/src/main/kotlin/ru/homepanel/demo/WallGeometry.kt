package ru.homepanel.demo

import kotlin.math.*

// Axis numbers identify walls in a template. Two ends of a T-junction
// can change order without moving the walls on the other side of the joint.
class WallGeometry(spec:LayoutSpec) {
    private val clearance=Array(12){IntArray(12)}
    private val edges=Array(12){mutableListOf<Pair<Int,Int>>()}
    private val lines=spec.lines

    init {
        fun span(a:Int,b:Int) {
            val base=if(a<6)0 else 1
            val minimum=spec.spacing.subList(a-base,b-base).maxOrNull()!!
            clearance[a][b]=max(clearance[a][b],minimum)
        }
        for((x,y,r,b) in spec.areas) {
            span(x,r);span(y+6,b+6)
            edges[x]+=y to b;edges[r]+=y to b
            edges[y+6]+=x to r;edges[b+6]+=x to r
        }
        // Every opening needs real wall on both sides, even on a split edge.
        for((axis,a,b) in lines.take(5)){
            val base=if(axis<6)6 else 0
            span(base+a,base+b)
        }
        for(i in 0..11)for(j in i+1 until (if(i<6)6 else 12)){
            if(edges[i].any{(a,b)->edges[j].any{(p,q)->max(a,p)<min(b,q)}})span(i,j)
        }
    }

    fun range(axes:List<Int>,i:Int):IntRange {
        var lo=-180
        var hi=if(i<6)1100 else 1150
        for(j in axes.indices){
            if(clearance[j][i]>0)lo=max(lo,axes[j]+clearance[j][i])
            if(clearance[i][j]>0)hi=min(hi,axes[j]-clearance[i][j])
        }
        return lo..hi
    }
    fun valid(axes:List<Int>)=axes.size==12 && axes.all{it in -180..1150} &&
        axes.indices.all{axes[it] in range(axes,it)}

    fun walls(plan:Plan):List<Segment> {
        val result=mutableListOf<Segment>()
        val extensions=mutableListOf<Segment>()
        for((i,line) in lines.withIndex()){
            val (axis,a,b)=line
            val base=if(axis<6)6 else 0
            fun point(k:Int)=if(axis<6)plan.point(axis,k) else plan.point(k,axis-6)
            val boundary=edges[axis].filter{(from,to)->from>=a && to<=b}
            // Include the longer of both adjacent room edges after crossing.
            val ends=listOf(a,b)+boundary.flatMap{listOf(it.first,it.second)}
            val lo=ends.minByOrNull{plan.axes[it+base]}!!
            val hi=ends.maxByOrNull{plan.axes[it+base]}!!
            fun segment(l:Int,r:Int)=Segment(point(l),point(r),axis)
            if(i<5){
                result+=segment(a,b)
                // Never shift an existing door by extending its host segment.
                if(plan.axes[lo+base]<plan.axes[a+base])extensions+=segment(lo,a)
                if(plan.axes[hi+base]>plan.axes[b+base])extensions+=segment(b,hi)
            }else if(plan.axes[lo+base]!=plan.axes[hi+base])result+=segment(lo,hi)
        }
        return result+extensions
    }
}
