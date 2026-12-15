package ru.homepanel.demo

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

data class PanelRelease(val code:Int, val version:String, val bytes:Long, val sha256:String) {
    val apkUrl get() = "$base/download/v$version/HomePanel.apk"
    companion object {
        const val base = "https://github.com/bezzzubik/HomePanel/releases"
        const val applicationId = "ru.homepanel.demo"
        fun parse(json:String):PanelRelease {
            val obj=JsonParser.parseString(json).asJsonObject
            require(obj.get("packageName").asString == applicationId)
            val code=obj.get("versionCode").asString.toInt()
            val name=obj.get("versionName").asString
            val bytes=obj.get("bytes").asString.toLong()
            val hash=obj.get("sha256").asString
            require(code in 1..2100000000 && name.matches(Regex("[0-9]{1,6}([.][0-9]{1,6}){2}")))
            require(bytes in 1..33554432 && hash.matches(Regex("[0-9a-f]{64}")))
            return PanelRelease(code,name,bytes,hash)
        }
    }
}

fun readSmall(input:InputStream,limit:Int):String {
    val out=ByteArrayOutputStream()
    val buf=ByteArray(4096)
    while(true) {
        val n=input.read(buf)
        if(n<0)break
        require(out.size()+n<=limit)
        out.write(buf,0,n)
    }
    return out.toString("UTF-8")
}

object ReleaseFeed {
    private val hosts=setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com")
    fun trusted(uri:URI) = uri.scheme=="https" && uri.host in hosts &&
        uri.userInfo==null && uri.port in listOf(-1,443)

    private fun <T> fetch(url:String, receive:(InputStream)->T):T {
        var uri=URI(url)
        repeat(5) {
            require(trusted(uri))
            val c=uri.toURL().openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects=false
                c.useCaches=false
                c.connectTimeout=10000
                c.readTimeout=20000
                c.setRequestProperty("User-Agent","HomePanel-Android")
                when(c.responseCode){
                    301,302,303,307,308 -> uri=uri.resolve(requireNotNull(c.getHeaderField("Location")))
                    200 -> return c.inputStream.use(receive)
                    404 -> throw java.io.FileNotFoundException()
                    else -> throw java.io.IOException()
                }
            } finally { c.disconnect() }
        }
        throw java.io.IOException()
    }

    fun latest()=fetch(PanelRelease.base+"/latest/download/update.json"){
        PanelRelease.parse(readSmall(it,16384))
    }
    fun download(release:PanelRelease, into:File) {
        fetch(release.apkUrl){ stream-> copyVerified(stream,into,release) }
    }
    fun copyVerified(input:InputStream,into:File,release:PanelRelease) {
        var ok=false
        try {
            val md=MessageDigest.getInstance("SHA-256")
            val buf=ByteArray(32768)
            var len=0L
            into.outputStream().use { out ->
                while(true) {
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    val n=input.read(buf)
                    if(n<0) break
                    len+=n
                    require(len<=release.bytes)
                    md.update(buf,0,n)
                    out.write(buf,0,n)
                }
            }
            val digest=md.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
            require(len==release.bytes && digest==release.sha256)
            ok=true
        } finally { if(!ok)into.delete() }
    }
}
