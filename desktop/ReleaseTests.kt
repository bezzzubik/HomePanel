package ru.homepanel.demo

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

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
    fun fingerprints(name:String)=File(main,"res/raw/$name.pem").inputStream().use { input ->
        CertificateFactory.getInstance("X.509").generateCertificates(input).map {
            val cert=it as X509Certificate
            check(cert.basicConstraints>=0 && cert.issuerX500Principal==cert.subjectX500Principal)
            cert.verify(cert.publicKey)
            cert.checkValidity()
            MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString(""){ byte->"%02x".format(byte.toInt() and 255) }
        }
    }
    verify("official self-signed ISRG Root X1",fingerprints("isrg_root_x1")==listOf(
        "96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6"))
    verify("official self-signed Sectigo server roots E46 and R46",fingerprints("sectigo_server_roots")==listOf(
        "c90f26f0fb1b4018b22227519b5ca2b53e2ca5b3be5cf18efe1bef47380c5383",
        "7bb647a62aeeac88bf257aa522d01ffea395e0ab45c73f93f65654ec38f25a06"))
    val xml=DocumentBuilderFactory.newInstance().apply{
        setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
    }.newDocumentBuilder()
    fun read(file:String)=xml.parse(File(main,file)).documentElement
    val manifest=read("AndroidManifest.xml")
    verify("trust policy linked from app manifest",manifest.getElementsByTagName("application")
        .item(0).attributes.getNamedItem("android:networkSecurityConfig").nodeValue=="@xml/network_security_config")
    fun Element.elements(tag:String):List<Element>{
        val nodes=getElementsByTagName(tag)
        return (0 until nodes.length).map{nodes.item(it) as Element}
    }
    fun Element.sources()=elements("certificates").map{it.getAttribute("src")}
    for(qualifier in listOf("xml","xml-v25")){
        val policy=read("res/$qualifier/network_security_config.xml")
        val base=policy.elements("base-config").single()
        val configs=policy.elements("domain-config")
        verify("system trust and HTTPS by default ($qualifier)",
            base.sources()==listOf("system") && (configs+base).all{it.getAttribute("cleartextTrafficPermitted")=="false"} &&
            policy.sources().size==1+configs.sumOf{it.sources().size})
        val rules=configs.associate{config->
            check(config.parentNode==policy)
            config.elements("domain").map{
                check(it.getAttribute("includeSubdomains")=="false")
                it.textContent
            }.toSet() to config.sources()
        }
        if(qualifier=="xml")verify("API 24 scopes extra roots to exact GitHub hosts",
            configs.size==2 && rules==mapOf(
                setOf("api.github.com","github.com") to listOf("system","@raw/sectigo_server_roots"),
                setOf("release-assets.githubusercontent.com","objects.githubusercontent.com") to listOf("system","@raw/isrg_root_x1")))
        else verify("API 25+ trusts system roots exclusively",configs.isEmpty() && policy.sources()==listOf("system"))
    }
}
