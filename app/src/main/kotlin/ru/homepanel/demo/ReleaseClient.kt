package ru.homepanel.demo

import com.google.gson.JsonParser
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertPathValidatorException.BasicReason
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

// Only these descriptions may reach the UI. Redirect URLs contain temporary
// credentials, so never display a URL, response body or exception message.
class UpdateFailure(val detail:String, val temporary:Boolean=false,
                    val allowManifest:Boolean=false):IOException(detail)

private const val apiBase="https://api.github.com/repos/bezzzubik/HomePanel"
private const val smallLimit=16384

// Android can wrap a TLS failure in an IOException. Inspect types only, never
// provider-specific error text. Only an API request can switch to the feed.
private fun tlsFailure(host:String,error:IOException):UpdateFailure? {
    val causes=generateSequence<Throwable>(error){it.cause}.take(8).toList()
    if(causes.none{it is SSLException})return null
    val reason=when{
        causes.any{it is CertificateExpiredException || it is CertificateNotYetValidException ||
            it is CertPathValidatorException && (it.reason==BasicReason.EXPIRED || it.reason==BasicReason.NOT_YET_VALID)} ->
            "Сертификат недействителен на текущую дату. Проверьте дату и время устройства."
        causes.any{it is SSLPeerUnverifiedException} ->
            "Не удалось подтвердить подлинность сервера. Попробуйте другую сеть."
        causes.any{it is CertificateException || it is CertPathValidatorException} ->
            "Android не смог проверить цепочку сертификатов. Попробуйте другую сеть."
        causes.any{it is SSLProtocolException} ->
            "Ошибка протокола TLS. Попробуйте другую сеть."
        causes.any{it is SSLHandshakeException} ->
            "Не удалось согласовать параметры защиты. Проверьте дату и время устройства и попробуйте другую сеть."
        else -> "Сбой защищённого соединения. Попробуйте другую сеть."
    }
    return UpdateFailure("$host · TLS. $reason",allowManifest=host=="api.github.com")
}

private data class PublishedApk(val tag:String,val bytes:Long,val hash:String?) {
    fun check(r:PanelRelease):PanelRelease {
        if(tag!="v"+r.version || bytes!=r.bytes || hash!=null && hash!=r.sha256)
            throw UpdateFailure("Данные выпуска и файла APK расходятся.")
        return r
    }
}

private fun listing(json:String):PublishedApk {
    val obj=JsonParser.parseString(json).asJsonObject
    val tag=obj.get("tag_name").asString
    require(tag.startsWith("v") && tag.substring(1).matches(PanelRelease.versionPattern))
    for(field in listOf("draft","prerelease")){
        val flag=obj.getAsJsonPrimitive(field)
        require(flag.isBoolean && !flag.asBoolean)
    }
    val apk=obj.getAsJsonArray("assets").map{it.asJsonObject}.singleOrNull{
        it.get("name").asString=="HomePanel.apk"
    }?:throw UpdateFailure("В релизе должен быть один файл HomePanel.apk.")
    require(apk.get("state").asString=="uploaded")
    require(apk.get("browser_download_url").asString==PanelRelease.base+"/download/$tag/HomePanel.apk")
    val bytes=apk.get("size").asString.toLong()
    require(bytes in 1..33554432)
    val digest=apk.get("digest")?.takeUnless{it.isJsonNull}?.asString
    if(digest!=null)require(digest.matches(Regex("sha256:[0-9a-f]{64}")))
    return PublishedApk(tag,bytes,digest?.substring(7))
}

// All I/O and backoff run on PanelSettings' single background worker.
class ReleaseClient(
    private val open:(URI)->HttpsURLConnection={it.toURL().openConnection() as HttpsURLConnection},
    private val pause:(Long)->Unit={Thread.sleep(it)}
) {
    fun latest():PanelRelease {
        // Both normal requests stay on api.github.com. Read the Android build
        // number at the release tag so an unpublished commit cannot leak in.
        val apk=try {
            fetch("$apiBase/releases/latest","application/vnd.github+json"){
                listing(readSmall(it,524288))
            }
        }catch(e:UpdateFailure){
            if(!e.allowManifest)throw e
            return manifest(null,e)
        }
        val hash=apk.hash?:return manifest(apk,null)
        val tag=apk.tag
        return try{
            fetch("$apiBase/contents/version.json?ref=$tag","application/vnd.github.raw+json"){
                val version=JsonParser.parseString(readSmall(it,smallLimit)).asJsonObject
                apk.check(PanelRelease(version.get("versionCode").asString.toInt(),
                    version.get("versionName").asString,apk.bytes,hash))
            }
        }catch(e:UpdateFailure){
            if(!e.allowManifest)throw e
            manifest(apk,e)
        }
    }

    private fun manifest(apk:PublishedApk?,first:UpdateFailure?):PanelRelease {
        val path=if(apk==null)"latest/download" else "download/"+apk.tag
        return try{
            fetch(PanelRelease.base+"/$path/update.json","application/octet-stream"){
                val release=PanelRelease.parse(readSmall(it,smallLimit))
                apk?.check(release)?:release
            }
        }catch(e:UpdateFailure){
            if(first==null)throw e
            throw UpdateFailure(first.detail+"\n\nРезервная проверка\n"+e.detail)
        }
    }

    fun download(release:PanelRelease,into:File){
        fetch(release.apkUrl,"application/octet-stream"){
            ReleaseFeed.copyVerified(it,into,release)
        }
    }

    private fun <T> fetch(url:String,accept:String,receive:(InputStream)->T):T {
        for(attempt in 1..3){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            try {
                return request(URI(url),accept,receive)
            }catch(e:UpdateFailure){
                if(!e.temporary)throw e
                if(attempt==3)throw UpdateFailure(e.detail+" Выполнено 3 попытки.",allowManifest=e.allowManifest)
                // Begin at the canonical URL again to obtain a fresh redirect.
                pause(1000L*attempt)
            }
        }
        error("Unreachable")
    }

    private fun <T> request(start:URI,accept:String,receive:(InputStream)->T):T {
        var uri=start
        repeat(5) {
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            if(!ReleaseFeed.trusted(uri) || (start.host=="api.github.com")!=(uri.host=="api.github.com"))
                throw UpdateFailure("Небезопасное перенаправление при обновлении. Запрос остановлен.")
            val host=uri.host
            try {
                val c=open(uri)
                try {
                    c.instanceFollowRedirects=false
                    c.useCaches=false
                    c.connectTimeout=10000
                    c.readTimeout=20000
                    c.setRequestProperty("User-Agent","HomePanel-Android")
                    c.setRequestProperty("Accept",accept)
                    when(val status=c.responseCode){
                        301,302,303,307,308 -> {
                            val location=c.getHeaderField("Location")
                                ?:throw UpdateFailure("Сервер $host не указал адрес перенаправления.")
                            uri=try{uri.resolve(location)}catch(_:IllegalArgumentException){
                                throw UpdateFailure("Сервер $host вернул неверное перенаправление.")
                            }
                        }
                        200 -> return c.inputStream.use(receive)
                        else -> {
                            val reason=when(status){
                                403 -> "Доступ ограничен."
                                404 -> "Выпуск или файл не найден."
                                429 -> "Лимит запросов исчерпан. Повторите позже."
                                in 500..599 -> "Сервис временно недоступен."
                                else -> "Неожиданный ответ сервера."
                            }
                            val transient=status in listOf(408,500,502,503,504)
                            val retry=transient && c.getHeaderField("Retry-After")==null
                            throw UpdateFailure("$host · HTTP $status. $reason",retry,
                                transient || status in listOf(403,404,429))
                        }
                    }
                }finally{c.disconnect()}
            }catch(e:UpdateFailure){throw e}
            catch(e:InterruptedException){throw e}
            catch(e:Exception){
                if(e is IOException)tlsFailure(host,e)?.let{throw it}
                throw when(e){
                    is UnknownHostException -> UpdateFailure("Не удалось найти $host (DNS).",true,true)
                    is SocketTimeoutException -> UpdateFailure("Превышено время ожидания ответа от $host.",true,true)
                    is SocketException -> UpdateFailure("Ошибка подключения к $host.",true,true)
                    // Android may signal an early end to a fixed-length response
                    // with ProtocolException instead of returning EOF.
                    is ProtocolException -> if(e.message?.contains("unexpected end of stream",true)==true)
                        UpdateFailure("Загрузка с $host прервалась раньше времени.",true,true)
                        else UpdateFailure("Некорректный ответ HTTP от $host.")
                    is EOFException -> UpdateFailure("Загрузка с $host прервалась раньше времени.",true,true)
                    is IOException -> UpdateFailure("Ошибка чтения или записи при загрузке с $host.")
                    else -> UpdateFailure("Некорректные данные обновления от $host.")
                }
            }
        }
        throw UpdateFailure("Слишком много перенаправлений при обновлении.")
    }
}
