package ru.homepanel.demo

fun trafficTests(verify:(String,Boolean)->Unit) {
    var now=100L
    val traffic=NetworkTraffic{now}
    val ok=Response(200,"{}")
    traffic.measure(true){now+=54;ok}
    traffic.measure(false){now+=82;ok}
    verify("local timing in milliseconds",traffic.summary().let{"54 мс" in it && "82 мс" in it})
    verify("bounded light write interval",traffic.writeGap==150L && traffic.readLimit==3)
    verify("Retry-After accepts seconds or GMT with conservative fallback",
        retryDelay("5",0)==5000L && retryDelay("Thu, 01 Jan 1970 00:01:00 GMT",10000L)==50000L &&
        retryDelay("invalid",0)==90000L && retryDelay(null,0)==90000L)
    traffic.measure(false){Response(429,"","4")}
    val blocked=runCatching{traffic.measure(true){error("should not send")}}.exceptionOrNull()
    verify("rate limit pauses both queues",blocked is Problem && blocked.status==429 &&
        traffic.readLimit==2 && traffic.writeGap==300L && traffic.cooldown==4000L)
    traffic.reset()
    now+=3999
    verify("reset cannot bypass server pause",traffic.cooldown==1L)
    now++
    traffic.measure(true){Response(429,"","1")}
    verify("adaptive pacing reduces bursts after repeated 429",traffic.readLimit==1 && traffic.writeGap==600L)
    now+=1000
    repeat(12){traffic.measure(false){ok}}
    verify("successful requests restore throughput gradually",traffic.readLimit==2 && traffic.writeGap==300L)
    repeat(12){traffic.measure(false){ok}}
    verify("baseline throughput restored",traffic.readLimit==3 && traffic.writeGap==150L)
    val bulbs=practiceHouse(1).devices.take(5)
    val ids=bulbs.map{it.id}
    val updates=DeviceUpdates{now*1_000_000L}
    updates.expect(bulbs,Target(on=false))
    now+=350
    bulbs.take(4).forEach{updates.observe(it.copy(power=false))}
    verify("readback only confirms observed devices",updates.progress(ids)=="Подтверждено 4 из 5" &&
        updates.dueIds()==listOf(ids.last()) && updates.state(ids)==ChangeState.WAITING)
    now+=2650
    verify("one late bulb leaves others usable after three seconds",updates.state(ids)==ChangeState.READY &&
        updates.state(ids.last())==ChangeState.LATE && updates.progress(ids)!=null)
    updates.observe(bulbs.last().copy(power=false))
    verify("late acknowledgement finishes group timing",updates.groupTiming()?.contains("3000 мс")==true &&
        updates.progress(ids)==null && updates.dueIds().isEmpty())
    updates.expect(bulbs,Target(brightness=50),true)
    now+=5000
    updates.release()
    now+=215
    bulbs.forEach{updates.observe(it.copy(dimmer=it.dimmer?.copy(level=50)))}
    verify("gesture timing starts when released",updates.groupTiming()?.contains("215 мс")==true)
    updates.clear()
    verify("clear drops group information",updates.groupTiming()==null)
}
