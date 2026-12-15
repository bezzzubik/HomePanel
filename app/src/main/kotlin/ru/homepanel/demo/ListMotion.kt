package ru.homepanel.demo

import kotlin.math.*

// Displacements are expressed in the same logical pixels as the plan.
// Finger movement is applied immediately. Release velocity decays with time.
class ListMotion {
    var offset=0.0
        private set
    private var speed=0.0
    private var sample=0L
    private var tick=0L
    private var finger=0.0
    private var origin=0.0
    private var start=0.0
    private var thumb=false
    private var limit=0.0
    private var height=0.0
    val moving get()=abs(speed)>16.0
    val canScroll get()=limit>0
    val knob get()=max(36.0,height*height/(height+limit).coerceAtLeast(1.0))
    val knobPos get()=if(limit>0)offset*(height-knob)/limit else .0
    private fun set(value:Double){offset=value.coerceIn(0.0,limit)}
    fun size(content:Double,viewport:Double) {
        height=viewport;limit=max(0.0,content-height)
        set(offset);if(limit==0.0)stop()
    }
    fun reset(){stop();offset=0.0}
    fun stop(){speed=0.0;tick=0}
    fun reveal(top:Double,step:Double) {
        stop()
        if(top<offset)set(top) else if(top+step>offset+height)set(top+step-height)
    }
    fun wheel(dy:Double){stop();set(offset+dy)}
    fun begin(y:Double,track:Boolean,now:Long){
        stop();thumb=track && canScroll
        if(thumb && y !in knobPos..(knobPos+knob))set((y-knob/2)*limit/(height-knob))
        sample=now;origin=offset;finger=y;start=y
    }
    fun drag(y:Double,now:Long) {
        if(thumb){
            if(canScroll)set(origin+(y-start)*limit/(height-knob))
            return
        }
        val dt=((now-sample)*1e-9).coerceIn(.006,.12)
        val dy=finger-y
        if(dy==.0)return
        val v=(dy/dt).coerceIn(-2600.0,2600.0)
        speed=if(speed*v<=0)v else speed*.35+v*.65
        set(origin+start-y);sample=now;finger=y
    }
    fun release(now:Long) {
        if(thumb || now-sample>95_000_000L || !canScroll)stop()
        else {tick=now;speed*=.83}
        thumb=false
    }
    fun frame(now:Long) {
        if(tick==0L || !moving)return
        val dt=((now-tick)*1e-9).coerceIn(0.0,.12)
        val f=exp(-7.8*dt)
        set(offset+speed*(1-f)/7.8)
        tick=now;speed*=f
        if(!moving || offset<=0 || offset>=limit)stop()
    }
    val animating get()=tick!=0L && moving
}
