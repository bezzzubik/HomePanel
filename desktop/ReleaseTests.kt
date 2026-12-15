package ru.homepanel.demo

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.xml.parsers.DocumentBuilderFactory

fun releaseTests(dir:File,verify:(String,Boolean)->Unit) {
    verifyAndroidTrust(dir,verify)
    val hash="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    val sample="""{"packageName":"ru.homepanel.demo","versionName":"1.0.0","versionCode":11,"bytes":3,"sha256":"$hash"}"""
    val release=PanelRelease.parse(sample)
    verify("release address",release.code==11 && release.apkUrl.endsWith("/v1.0.0/HomePanel.apk"))
    fun invalid(s:String)=runCatching{PanelRelease.parse(s)}.isFailure
    verify("wrong package",invalid(sample.replace("ru.homepanel.demo","org.example.other")))
    verify("invalid tag",invalid(sample.replace("1.0.0","../../file")))
    verify("invalid hash",invalid(sample.replace(hash,"none")))
    verify("oversize",invalid(sample.replace(":3,",":33554433,")))
    verify("redirect policy",ReleaseFeed.trusted(URI(release.apkUrl)) &&
        !ReleaseFeed.trusted(URI("https://github.com.example.org/test")) &&
        !ReleaseFeed.trusted(URI("http://github.com")) && !ReleaseFeed.trusted(URI("https://github.com:8080")))
    val file=File(dir,"integrity-test.bin")
    ReleaseFeed.copyVerified("abc".byteInputStream(),file,release)
    verify("valid payload",file.readText()=="abc")
    for(text in listOf("ab","abcd","bad")) {
        verify("invalid payload removed "+text.length,runCatching {
            ReleaseFeed.copyVerified(text.byteInputStream(),file,release)
        }.isFailure && !file.exists())
    }
    verify("bounded metadata",runCatching{readSmall("abcd".byteInputStream(),3)}.isFailure)
}

private fun verifyAndroidTrust(dir:File,verify:(String,Boolean)->Unit) {
    val main=File(dir.canonicalFile.parentFile.parentFile,"app/src/main")
    val cert=File(main,"res/raw/isrg_root_x1.pem").inputStream().use {
        CertificateFactory.getInstance("X.509").generateCertificates(it).single() as X509Certificate
    }
    val fingerprint=MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        .joinToString(""){ "%02x".format(it.toInt() and 255) }
    cert.verify(cert.publicKey)
    verify("official self-signed ISRG Root X1",cert.basicConstraints>=0 &&
        fingerprint=="96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6")
    val xml=DocumentBuilderFactory.newInstance().apply{
        setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
    }.newDocumentBuilder()
    fun read(file:String)=xml.parse(File(main,file)).documentElement
    val manifest=read("AndroidManifest.xml")
    verify("trust policy linked from app manifest",manifest.getElementsByTagName("application")
        .item(0).attributes.getNamedItem("android:networkSecurityConfig").nodeValue=="@xml/network_security_config")
    for(qualifier in listOf("xml","xml-v25")){
        val policy=read("res/$qualifier/network_security_config.xml")
        val base=policy.getElementsByTagName("base-config").item(0)
        val roots=policy.getElementsByTagName("certificates")
        val domains=policy.getElementsByTagName("domain")
        val names=(0 until domains.length).map{
            val d=domains.item(it)
            check(d.attributes.getNamedItem("includeSubdomains").nodeValue=="false")
            d.textContent
        }
        val sources=(0 until roots.length).map{roots.item(it).attributes.getNamedItem("src").nodeValue}
        verify("system trust and HTTPS by default ($qualifier)",
            base.attributes.getNamedItem("cleartextTrafficPermitted").nodeValue=="false" &&
            roots.item(0).parentNode.parentNode==base && sources.first()=="system")
        if(qualifier=="xml")verify("API 24 trusts X1 only on release file hosts",
            names==listOf("release-assets.githubusercontent.com","objects.githubusercontent.com") &&
            sources==listOf("system","system","@raw/isrg_root_x1") &&
            roots.item(2).parentNode.parentNode==domains.item(0).parentNode)
        else verify("API 25+ trusts system roots exclusively",names.isEmpty() && sources==listOf("system"))
    }
}
