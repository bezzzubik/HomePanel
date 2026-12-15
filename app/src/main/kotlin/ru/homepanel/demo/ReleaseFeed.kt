package ru.homepanel.demo

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest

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
            return PanelRelease(code,name,bytes,hash)
        }
        val versionPattern=Regex("[0-9]{1,6}([.][0-9]{1,6}){2}")
    }
    init {
        require(code in 1..2100000000 && version.matches(versionPattern))
        require(bytes in 1..33554432 && sha256.matches(Regex("[0-9a-f]{64}")))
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
    private val client=ReleaseClient()
    private val hosts=setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","api.github.com")
    fun trusted(uri:URI) = uri.scheme=="https" && uri.host in hosts &&
        uri.userInfo==null && uri.port in listOf(-1,443) && uri.rawFragment==null &&
        (uri.rawAuthority==uri.host || uri.rawAuthority==uri.host+":443")

    fun latest()=client.latest()
    fun download(release:PanelRelease,into:File)=client.download(release,into)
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
                    if(len>release.bytes)throw UpdateFailure("Файл APK больше заявленного размера.")
                    md.update(buf,0,n)
                    out.write(buf,0,n)
                }
            }
            val digest=md.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
            if(len<release.bytes)throw EOFException()
            if(digest!=release.sha256)throw UpdateFailure("Не совпала контрольная сумма SHA-256 файла APK.")
            ok=true
        } finally { if(!ok)into.delete() }
    }
}
