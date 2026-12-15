package ru.homepanel.demo

import java.io.File
import java.net.URI

fun releaseTests(dir:File,verify:(String,Boolean)->Unit) {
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
