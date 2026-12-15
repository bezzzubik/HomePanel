@file:Suppress("DEPRECATION")
package ru.homepanel.demo

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import java.io.File
import java.util.concurrent.Executors

// Only Android's installer receives a temporary read grant for this exact file.
class UpdateProvider:ContentProvider() {
    override fun onCreate()=true
    private fun file(uri:Uri):File {
        require(uri==apkUri)
        return File(requireNotNull(context).cacheDir, "HomePanel.apk")
    }
    override fun getType(uri:Uri)=mime
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        require(mode=="r")
        return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,args:Array<out String>?,sort:String?):Cursor {
        val f=file(uri)
        val cols=(projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)).toTypedArray()
        return MatrixCursor(cols).apply {
            val row=newRow()
            for(c in cols)when(c) {
                OpenableColumns.DISPLAY_NAME->row.add(f.name)
                OpenableColumns.SIZE->row.add(f.length())
                else->row.add(null)
            }
        }
    }
    override fun delete(u:Uri,s:String?,args:Array<out String>?)=0
    override fun insert(u:Uri,v:ContentValues?):Uri?=null
    override fun update(u:Uri,v:ContentValues?,s:String?,a:Array<out String>?)=0
    companion object {
        const val mime="application/vnd.android.package-archive"
        val apkUri:Uri=Uri.parse("content://ru.homepanel.demo.updates/HomePanel.apk")
    }
}

class PanelSettings(private val a:MainActivity) {
    private val prefs=a.getSharedPreferences("HomePanel",Context.MODE_PRIVATE)
    private val handler=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var visible=false
    private var busy=false
    private val every=6*60*60*1000L
    private val tick=Runnable { schedule() }
    private val installed by lazy { a.packageManager.getPackageInfo(a.packageName,PackageManager.GET_SIGNATURES) }
    private val automatic get()=prefs.getBoolean("checkUpdates",false)
    val profilePrefix get()=if(prefs.contains("personalLayout")) "" else "sample."
    fun initLayout() {
        val data=prefs.getString("personalLayout",null)
        val spec=if(data==null)LayoutSpec.demo else LayoutSpec.parse(data)
        LayoutSpec.activate(spec)
    }
    fun show() {
        val current=if(profilePrefix.isEmpty())"Личная" else "Демонстрационная"
        val options=mutableListOf("Проверить обновления",
            if(automatic)"Выключить проверку каждые 6 часов" else "Проверять каждые 6 часов",
            "Импортировать личный шаблон…","Выбрать домашний экран…")
        a.menu("Мой дом · "+installed.versionName,"Планировка · "+current+
            "\nПроверка обновлений обращается к GitHub. Данные дома остаются на устройстве.",options) { choice ->
            when(choice) {
                0 -> checkUpdate(true)
                1 -> { prefs.edit().putBoolean("checkUpdates",!automatic).apply(); schedule()
                    a.notice(if(automatic)"Автопроверка включена" else "Автопроверка выключена") }
                2 -> runCatching { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),IMPORT) }
                    .onFailure { a.notice("Не удалось открыть выбор файла") }
                3 -> runCatching { a.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                    .onFailure { a.notice("Выберите рабочий экран в настройках приложений") }
            }
        }
    }
    fun onResume(){visible=true;schedule()}
    fun onPause(){visible=false;handler.removeCallbacks(tick)}
    fun close(){onPause();worker.shutdownNow()}
    private fun schedule(){
        handler.removeCallbacks(tick)
        if(!visible || !automatic)return
        val delta=System.currentTimeMillis()-prefs.getLong("lastCheck",0L)
        if(delta !in 0L until every && !busy) checkUpdate(false)
        val wait=if(delta in 0L until every) every-delta else if(busy) 60000L else every
        handler.postDelayed(tick,wait)
    }
    private fun <T> task(manual:Boolean,job:()->T,errorTitle:String?=null,done:(T)->Unit) {
        if(busy){if(manual)a.notice("Дождитесь окончания операции");return}
        busy=true
        worker.execute{
            val result=runCatching(job)
            a.runOnUiThread{
                busy=false
                if(!visible || a.isFinishing || a.isDestroyed)return@runOnUiThread
                result.onSuccess(done).onFailure{
                    if(!manual)return@onFailure
                    if(errorTitle==null){
                        a.notice(when(it){
                            is java.io.FileNotFoundException -> "Выбранный файл не найден."
                            is java.io.IOException -> "Не удалось прочитать файл планировки. Проверьте доступ."
                            else -> "Проверка файла планировки не пройдена."
                        })
                    }else{
                        val message=when(it){
                            is UpdateFailure -> it.detail
                            is java.io.IOException -> "Не удалось сохранить файл. Проверьте свободное место."
                            is InterruptedException -> "Загрузка прервана."
                            else -> "Проверка данных обновления не пройдена."
                        }
                        AlertDialog.Builder(a).setTitle(errorTitle).setMessage(message)
                            .setPositiveButton("Понятно",null).show()
                    }
                }
            }
        }
    }
    fun importFile(request:Int,code:Int,intent:Intent?) {
        if(request!=IMPORT || code!=Activity.RESULT_OK)return
        val uri=intent?.data ?: return
        if(uri.scheme!="content"){a.notice("Выберите локальный файл JSON");return}
        // onActivityResult happens before onResume.
        handler.post {
            task(true,{
                val text=requireNotNull(a.contentResolver.openInputStream(uri)).use{readSmall(it,65536)}
                val layout=LayoutSpec.parse(text)
                val safe=com.google.gson.Gson().toJson(layout)
                val old=prefs.getString("personalLayout",null)
                require(old==null || old==safe)
                safe
            }){json->
                a.confirm("Открыть личный шаблон? Сохранённые личные комнаты и устройства получат приоритет. Демо останется отдельно."){
                    if(prefs.edit().putString("personalLayout",json).commit())a.recreate()
                    else a.notice("Не удалось сохранить шаблон")
                }
            }
        }
    }
    private fun checkUpdate(manual:Boolean) {
        if(busy){if(manual)a.notice("Идёт проверка");return}
        prefs.edit().putLong("lastCheck",System.currentTimeMillis()).apply()
        if(manual)a.notice("Проверяю GitHub Releases…")
        task(manual,{ReleaseFeed.latest()},"Не удалось проверить обновления") { r->
            if(r.code<=installed.versionCode) {if(manual)a.notice("Установлена актуальная версия")}
            else if(manual || (automatic && a.hasWindowFocus())) {
                AlertDialog.Builder(a).setTitle("Доступна версия "+r.version)
                    .setMessage("Скачать обновление HomePanel с GitHub? Установку нужно подтвердить в Android.")
                    .setNegativeButton("Позже",null)
                    .setPositiveButton("Скачать"){_,_->download(r)}.show()
            }
        }
    }
    private fun download(r:PanelRelease) {
        if(Build.VERSION.SDK_INT>=26 && !a.packageManager.canRequestPackageInstalls()){
            a.notice("Разрешите установку для HomePanel, затем повторите проверку")
            runCatching{a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+a.packageName)))}
            return
        }
        a.notice("Загружаю и проверяю обновление…")
        task(true,{
            val temp=File.createTempFile("update-",".apk",a.cacheDir)
            try {
                ReleaseFeed.download(r,temp)
                val p=a.packageManager.getPackageArchiveInfo(temp.path,PackageManager.GET_SIGNATURES)
                    ?:throw UpdateFailure("Android не смог прочитать загруженный APK.")
                if(p.packageName!=a.packageName || p.versionName!=r.version ||
                    p.versionCode!=r.code || p.versionCode<=installed.versionCode)
                    throw UpdateFailure("Имя пакета или версия APK не совпадает с данными обновления.")
                val before=installed.signatures?.singleOrNull()
                val after=p.signatures?.singleOrNull()
                if(before==null || before!=after)
                    throw UpdateFailure("Сертификат подписи APK отличается от установленного приложения.")
                if(!temp.renameTo(File(a.cacheDir,"HomePanel.apk")))
                    throw UpdateFailure("Не удалось сохранить проверенный APK. Проверьте свободное место.")
            } finally { temp.delete() }
        },"Не удалось подготовить обновление"){
            runCatching{a.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(UpdateProvider.apkUri,UpdateProvider.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}
                .onFailure{a.notice("Не удалось открыть установщик Android")}
        }
    }
    companion object { const val IMPORT=4305 }
}
