package ru.homepanel.demo

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

// Only counts and elapsed times are retained. The transport runs outside
// the lock so a slow read never delays a command or a diagnostic snapshot.
class NetworkTraffic(private val millis:()->Long={System.nanoTime()/1_000_000L}){
    private class Samples {
        var count=0L
        var last=0L
        var total=0L
        fun add(ms:Long){count++;last=ms;total+=ms}
        fun describe()=if(count==0L)"нет запросов" else "$count · $last мс, в среднем "+total/count+" мс"
    }
    private var reads=Samples()
    private var writes=Samples()
    private var failures=0
    private var limits=0
    private var inFlight=0
    private var peak=0
    private var level=0
    private var successes=0
    private var resumeAt:Long?=null

    val cooldown:Long @Synchronized get()=resumeAt?.let{(it-millis()).coerceAtLeast(0L)}?:0L
    val readLimit:Int @Synchronized get()=3-level
    val writeGap:Long @Synchronized get()=150L shl level

    @Synchronized fun reset(){
        reads=Samples();writes=Samples()
        failures=0;limits=0;peak=inFlight
        // Resetting counters or switching accounts must not bypass a server pause.
    }
    @Synchronized fun summary():String=buildString{
        append("За сеанс · число запросов и время последнего ответа\n")
        append("Команды · "+writes.describe()+"\n")
        append("Чтение · "+reads.describe()+"\n")
        append("Ошибок · $failures, из них HTTP 429 · $limits\n")
        append("Одновременно читали · до $peak, сейчас разрешено до $readLimit\n")
        append("Интервал команд света · $writeGap мс")
        val left=cooldown
        if(left>0)append("\nПауза Яндекса · ещё "+(left+999)/1000+" с")
    }
    fun measure(write:Boolean,send:()->Response):Response{
        synchronized(this){
            if(cooldown>0)throw Problem("Яндекс ограничил частоту запросов",429)
            if(!write){inFlight++;peak=maxOf(peak,inFlight)}
        }
        val start=millis()
        var response:Response?=null
        try{
            return send().also{response=it}
        }finally{
            synchronized(this){
                val end=millis()
                if(!write)inFlight--
                (if(write)writes else reads).add((end-start).coerceAtLeast(0L))
                val code=response?.code?:0
                if(code !in 200..299)failures++
                if(code==429){
                    limits++
                    if(cooldown==0L)level=minOf(2,level+1)
                    successes=0
                    val delay=retryDelay(response?.retryAfter,System.currentTimeMillis())
                    resumeAt=end+maxOf(cooldown,delay)
                }else if(code in 200..299 && cooldown==0L && level>0){
                    if(++successes>=12){level--;successes=0}
                }
            }
        }
    }
}

// GitHub updates have their own policy. These delays are for the smart-home API.
fun retryDelay(header:String?,now:Long):Long{
    val raw=header?.trim()?:return 90_000L
    raw.toLongOrNull()?.let{if(it>=0)return it.coerceIn(1L,86_400L)*1000}
    val date=runCatching{
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z",Locale.US).apply{
            isLenient=false
            timeZone=TimeZone.getTimeZone("GMT")
        }.parse(raw)
    }.getOrNull()
    return date?.let{(it.time-now).coerceIn(1000L,86_400_000L)}?:90_000L
}
