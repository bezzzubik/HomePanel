package ru.homepanel.demo

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.Certificate
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

private const val testSha="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
private const val testTag="v1.2.3"
private const val testApk="https://github.com/bezzzubik/HomePanel/releases/download/v1.2.3/HomePanel.apk"
private const val testManifest="""{"packageName":"ru.homepanel.demo","versionName":"1.2.3","versionCode":9,"bytes":3,"sha256":"$testSha"}"""
private const val testListing="""{"tag_name":"$testTag","draft":false,"prerelease":false,
    "assets":[{"name":"update.json"},{"name":"HomePanel.apk","size":3,"state":"uploaded",
    "browser_download_url":"$testApk","digest":"sha256:$testSha"}]}"""
private const val testVersion="""{"versionName":"1.2.3","versionCode":9}"""

private class Reply(uri:URI,val status:Int=200,val body:String="",val location:String?=null,
                    val delay:String?=null):HttpsURLConnection(uri.toURL()){
    var closed=false
    override fun getResponseCode()=status
    override fun getHeaderField(key:String?)=when(key){
        "Location"->location
        "Retry-After"->delay
        else->null
    }
    override fun getInputStream():InputStream=body.byteInputStream()
    override fun disconnect(){closed=true}
    override fun connect(){}
    override fun usingProxy()=false
    override fun getCipherSuite()="TLS"
    override fun getServerCertificates()=emptyArray<Certificate>()
    override fun getLocalCertificates()=emptyArray<Certificate>()
}

fun updateTests(folder:File,verify:(String,Boolean)->Unit){
    val seen=mutableListOf<URI>()
    val replies=mutableListOf<Reply>()
    val delays=mutableListOf<Long>()
    val expected=PanelRelease(9,"1.2.3",3,testSha)
    fun client(reply:(URI)->Reply):ReleaseClient{
        check(replies.all{it.closed})
        seen.clear();delays.clear();replies.clear()
        return ReleaseClient({url->seen.add(url);reply(url).also{replies.add(it)}},{delays.add(it)})
    }
    fun failure(block:()->Unit):String {
        try{block()}catch(e:UpdateFailure){return e.detail}
        error("Expected an update failure")
    }
    val release=client{Reply(it,body=if(seen.size==1)testListing else testVersion)}.latest()
    verify("check uses API only, version pinned to release tag",release==expected &&
        seen.map{it.toString()}==listOf("https://api.github.com/repos/bezzzubik/HomePanel/releases/latest",
            "https://api.github.com/repos/bezzzubik/HomePanel/contents/version.json?ref=v1.2.3") &&
        replies.last().getRequestProperty("Accept")=="application/vnd.github.raw+json")
    verify("bounded HTTPS without credentials",replies.all{
        it.closed && !it.instanceFollowRedirects && it.getRequestProperty("Authorization")==null &&
        it.connectTimeout>0 && it.readTimeout>0 && !it.useCaches})
    val invalid=listOf(testListing.replace(testTag,"../../evil"),
        testListing.replace("\"draft\":false","\"draft\":true"),
        testListing.replace("\"prerelease\":false","\"prerelease\":true"),
        testListing.replace("https://github.com/","https://example.org/"),
        testListing.replace(testSha,"bad"),testListing.replace("uploaded","new"),
        testListing.replace("\"size\":3","\"size\":33554433"),"not json")
    for((i,body) in invalid.withIndex()){
        failure{client{Reply(it,body=body)}.latest()}
        verify("untrusted release metadata $i never falls back",seen.size==1 && delays.isEmpty())
    }
    failure{client{Reply(it,body=if(seen.size==1)testListing else testVersion.replace("1.2.3","1.2.4"))}.latest()}
    verify("reject mismatched tag and version",seen.size==2 && delays.isEmpty())
    val limited=client{
        if(seen.size==1)Reply(it,429,delay="60") else Reply(it,body=testManifest)
    }.latest()
    verify("API limit uses legacy feed without hammering GitHub",limited==expected && delays.isEmpty() &&
        seen.last().toString()=="https://github.com/bezzzubik/HomePanel/releases/latest/download/update.json")
    val cdn="https://release-assets.githubusercontent.com/file?sig=private"
    val fallback=client{
        when(seen.size){
            1->throw SSLHandshakeException("api")
            2->Reply(it,302,location=cdn)
            else->Reply(it,body=testManifest)
        }
    }.latest()
    verify("API TLS failure switches directly to an independent HTTPS check",
        fallback==expected && delays.isEmpty() && seen.size==3 && seen[0].host=="api.github.com" &&
        seen[1].toString()=="https://github.com/bezzzubik/HomePanel/releases/latest/download/update.json" &&
        seen[2].toString()==cdn && replies.all{it.getRequestProperty("Authorization")==null && !it.instanceFollowRedirects})
    fun taggedFallback(body:String)=client{
        when(seen.size){
            1->Reply(it,body=testListing)
            2->throw IOException(SSLHandshakeException("tag"))
            else->Reply(it,body=body)
        }
    }.latest()
    verify("TLS on version lookup keeps the known release tag",taggedFallback(testManifest)==expected &&
        delays.isEmpty() && seen.last().toString()==testApk.replace("HomePanel.apk","update.json"))
    for(body in listOf(testManifest.replace("1.2.3","1.2.4"),testManifest.replace("\"bytes\":3","\"bytes\":4"),
            testManifest.replace(testSha,"a".repeat(64)))){
        val detail=failure{taggedFallback(body)}
        verify("TLS fallback rejects a conflict with API metadata",seen.size==3 && "расходятся" in detail)
    }
    for(url in listOf("http://github.com/","https://api.github.com/","https://example.org/")){
        val detail=failure{client{
            if(seen.size==1)throw SSLHandshakeException("api")
            Reply(it,302,location=url)
        }.latest()}
        verify("TLS fallback rejects unsafe redirect to $url",seen.size==2 && "Небезопасное" in detail)
    }
    fun handshake(cause:Throwable)=SSLHandshakeException(cdn).apply{initCause(cause)}
    for((error,hint) in listOf(
        handshake(CertificateExpiredException(cdn)) to "дату и время",
        handshake(CertificateNotYetValidException(cdn)) to "дату и время",
        handshake(CertPathValidatorException(cdn,null,null,-1,CertPathValidatorException.BasicReason.EXPIRED)) to "дату и время",
        handshake(CertPathValidatorException(cdn)) to "цепочку сертификатов",
        SSLPeerUnverifiedException(cdn) to "подлинность",
        SSLProtocolException(cdn) to "протокола"
    )){
        val detail=failure{client{
            when(seen.size){
                1->throw error
                2->Reply(it,302,location=cdn)
                else->throw SSLHandshakeException(cdn)
            }
        }.latest()}
        verify("TLS diagnostic for $hint hides URLs and reports both hosts",seen.size==3 && delays.isEmpty() &&
            "api.github.com" in detail && "Резервная проверка" in detail && "release-assets.githubusercontent.com" in detail &&
            hint in detail && "sig=" !in detail && "private" !in detail)
    }
    val missingDigest=client{Reply(it,body=if(seen.size==1)
        testListing.replace("\"sha256:$testSha\"","null") else testManifest)}.latest()
    verify("missing API digest uses tagged manifest",missingDigest==expected &&
        seen.last().path.endsWith("/download/v1.2.3/update.json"))
    failure{client{
        when(seen.size){
            1->Reply(it,body=testListing)
            2->Reply(it,403)
            else->Reply(it,body=testManifest.replace(testSha,"a".repeat(64)))
        }
    }.latest()}
    verify("manifest cannot override a known API digest",seen.size==3 && seen.last().host=="github.com")
    val recovered=client{
        when(seen.size){
            1->throw SocketTimeoutException()
            2->Reply(it,503)
            3->Reply(it,body=testListing)
            else->Reply(it,body=testVersion)
        }
    }.latest()
    verify("transient API failures retry with bounded backoff",recovered==expected &&
        delays==listOf(1000L,2000L) && seen.take(3).distinct().size==1)
    val noDns=failure{client{throw UnknownHostException("not for display")}.latest()}
    verify("combined DNS diagnostic contains only host names",seen.size==6 && "DNS" in noDns &&
        "api.github.com" in noDns && "github.com" in noDns && "not for display" !in noDns)
    val dest=File(folder,"test-download.apk")
    val tls=failure{client{
        if(seen.size==1)Reply(it,302,location=cdn) else throw SSLHandshakeException(cdn)
    }.download(release,dest)}
    verify("TLS failure names CDN and never reveals signed URL",seen.size==2 && delays.isEmpty() &&
        "TLS" in tls && "release-assets.githubusercontent.com" in tls && "sig=" !in tls && "private" !in tls)
    for(url in listOf("https://example.org/","http://github.com/","https://github.com:444/",
            "https://user@github.com/","https://api.github.com/","https://github.com/x#fragment")){
        failure{client{Reply(it,302,location=url)}.download(release,dest)}
        verify("unsafe redirect rejected before connecting to $url",seen.size==1 && delays.isEmpty())
    }
    val loop=failure{client{Reply(it,307,location="/again")}.download(release,dest)}
    verify("redirect loop bounded",seen.size==5 && "перенаправлений" in loop)
    client{
        when(seen.size){
            1,3->Reply(it,302,location=cdn)
            2->Reply(it,body="a")
            else->Reply(it,body="abc")
        }
    }.download(release,dest)
    verify("truncated APK restarts at tag and replaces partial bytes",
        seen[0]==seen[2] && seen[0].toString()==testApk && delays==listOf(1000L) && dest.readText()=="abc")
    dest.delete()
    client{
        if(seen.size==1)throw java.net.ProtocolException("unexpected end of stream")
        Reply(it,body="abc")
    }.download(release,dest)
    verify("Android premature response close retries from scratch",
        seen.size==2 && delays==listOf(1000L) && dest.readText()=="abc")
    dest.delete()
    val mismatch=failure{client{Reply(it,body="xyz")}.download(release,dest)}
    verify("bad SHA never retries or retains file",!dest.exists() && "SHA-256" in mismatch && seen.size==1)
    val timeout=failure{client{throw SocketTimeoutException()}.download(release,dest)}
    verify("three attempts maximum per download",seen.size==3 && "время ожидания" in timeout && "3" in timeout)
    val denied=failure{client{Reply(it,403)}.download(release,dest)}
    verify("HTTP code shown without retry for denied file",seen.size==1 && "HTTP 403" in denied)
    val busy=failure{client{Reply(it,503,delay="300")}.download(release,dest)}
    verify("respects server retry delay",seen.size==1 && "HTTP 503" in busy && delays.isEmpty())
    check(replies.all{it.closed})
}
