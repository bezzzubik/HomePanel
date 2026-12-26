@file:Suppress("DEPRECATION","OVERRIDE_DEPRECATION")
package ru.homepanel.demo

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputFilter
import android.util.Base64
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.EditText
import android.widget.Toast
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.view.WindowManager
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.min

class MainActivity: Activity(), Platform {
    private val options by lazy { PanelSettings(this) }
    override fun settings() = options.show()
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        options.importFile(requestCode,resultCode,data)
    }
    private lateinit var screen:HomeView
    private lateinit var hub:Hub
    private val store by lazy { getSharedPreferences("HomePanel",Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs=getSharedPreferences("HomePanel",Context.MODE_PRIVATE)
        options.initLayout()
        val key=options.profilePrefix+"plan"
        val raw=prefs.getString(key,null)
        val loaded=raw?.let { runCatching { Storage.decode(Base64.decode(it,Base64.DEFAULT)) }.getOrNull() }
        val panel=Panel(loaded?:Plan(),this){plan->
            val data=Base64.encodeToString(Storage.encode(plan),Base64.NO_WRAP)
            prefs.edit().putString(key,data).apply()
        }
        screen=HomeView(this,panel)
        setContentView(screen)
        hub=Hub(panel,this)
        hub.start()
        if(raw!=null && loaded==null) notice("Не удалось прочитать сохранённый план")
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus) window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    private fun defaultHome():Boolean {
        val home=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(home,android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName==packageName
    }
    override fun onResume(){super.onResume();screen.keepScreenOn=defaultHome();options.onResume()}
    override fun onPause(){options.onPause();super.onPause()}
    override fun onBackPressed(){if(screen.panel.back())screen.invalidate() else if(!defaultHome())super.onBackPressed()}
    override fun onStart(){super.onStart();hub.visible(true)}
    override fun onStop(){hub.visible(false);super.onStop()}
    override fun onDestroy(){options.close();hub.close();super.onDestroy()}
    override fun redraw(){screen.invalidate()}
    override fun ui(task:()->Unit){runOnUiThread{if(!isFinishing && !isDestroyed)task()}}
    override fun client()=store.getString("client","").orEmpty()
    override fun rememberClient(value:String){store.edit().putString("client",value).apply()}
    override fun lastHome()=store.getString("home","").orEmpty()
    override fun selectHome(id:String){store.edit().putString("home",id).apply()}
    override fun readPlan(home:String):Plan?=store.getString(options.profilePrefix+"map."+digest(home),null)?.let{
        runCatching{Storage.decode(Base64.decode(it,Base64.DEFAULT))}.getOrNull()
    }
    override fun storePlan(home:String,plan:Plan){
        store.edit().putString(options.profilePrefix+"map."+digest(home),Base64.encodeToString(Storage.encode(plan),Base64.NO_WRAP)).apply()
    }
    override fun readSnapshot(key:String)=store.getString(options.profilePrefix+"snapshot."+key,null)?.let{
        runCatching{Base64.decode(it,Base64.DEFAULT)}.getOrElse{ByteArray(0)}
    }
    override fun writeSnapshot(key:String,bytes:ByteArray)=
        store.edit().putString(options.profilePrefix+"snapshot."+key,Base64.encodeToString(bytes,Base64.NO_WRAP)).commit()
    private fun key():SecretKey {
        val name="HomePanel.Yandex.2"
        val vault=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (vault.getKey(name,null) as? SecretKey)?.let{return it}
        val gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        val spec=KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build()
        gen.init(spec)
        return gen.generateKey()
    }
    override fun session():Session? {
        val text=store.getString("session",null)?:return null
        val data=Base64.decode(text,Base64.NO_WRAP)
        val seal=Cipher.getInstance("AES/GCM/NoPadding")
        seal.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,data.copyOfRange(0,12)))
        return java.io.DataInputStream(seal.doFinal(data,12,data.size-12).inputStream()).use{
            Session(it.readUTF(),it.readBoolean(),it.readLong())
        }
    }
    override fun persist(value:Session?) {
        if(value==null){check(store.edit().remove("session").commit());return}
        val buf=java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(buf).use{it.writeUTF(value.token);it.writeBoolean(value.write);it.writeLong(value.expires)}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        check(cipher.iv.size==12)
        val text=Base64.encodeToString(cipher.iv+cipher.doFinal(buf.toByteArray()),Base64.NO_WRAP)
        check(store.edit().putString("session",text).commit())
    }
    override fun open(url:String)=runCatching {
        require(url.startsWith("$AUTH/"))
        startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    }.getOrDefault(false)
    private fun column()=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL
        val pad=(resources.displayMetrics.density*18).toInt();setPadding(pad,pad/2,pad,pad/2)
    }
    private fun label(message:String)=TextView(this).apply{text=message;textSize=16f;setTextColor(0xff304547.toInt());setPadding(6,10,6,18)}
    private fun button(title:String,act:()->Unit)=Button(this).apply{
        text=title;setAllCaps(false);setTextColor(0xff176552.toInt());setOnClickListener{act()}
    }
    override fun menu(title:String,body:String,options:List<String>,done:(Int)->Unit){
        val column=column()
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply{addView(column)})
            .setNegativeButton("Закрыть",null).create()
        column.addView(label(body))
        options.forEachIndexed{i,name->column.addView(button(name){dialog.dismiss();done(i);redraw()})}
        dialog.show()
    }
    override fun promptId(value:String,done:(String)->Unit) {
        val field=EditText(this).apply{hint="Client ID";setSingleLine(true);setText(value);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS}
        AlertDialog.Builder(this).setTitle("Приложение Яндекс OAuth")
            .setMessage("Введите Client ID своего приложения для доступа к API. Секретный ключ не требуется.")
            .setView(field).setPositiveButton("Далее"){_,_->done(field.text.toString())}
            .setNegativeButton("Отмена",null).show()
    }
    override fun code(url:String,receive:(String)->Unit){
        val token=url.isEmpty()
        val container=column()
        val field=EditText(this).apply{
            hint=if(token)"OAuth-токен" else "Код подтверждения"
            isSaveEnabled=false;setSingleLine(true)
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        if(token){
            container.addView(label("Вставьте значение access_token без префикса Bearer. Не вводите пароль или Client secret."))
        }else{
            container.addView(label("Разрешите доступ в браузере. Вставьте код Яндекса целиком, сохранив регистр букв и символы."))
            container.addView(button("Открыть Яндекс в браузере"){if(!open(url))notice("Скопируйте ссылку и откройте на другом устройстве")})
            container.addView(button("Скопировать ссылку для входа"){
                val cb=getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cb.setPrimaryClip(android.content.ClipData.newPlainText("Яндекс OAuth",url))
                notice("Откройте ссылку в своём браузере")
            })
        }
        container.addView(field)
        val d=AlertDialog.Builder(this).setTitle("Вход в Яндекс").setView(ScrollView(this).apply{addView(container)})
            .setPositiveButton("Войти",null).setNegativeButton("Отмена",null).create()
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.setOnDismissListener{field.text.clear()}
        d.show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val value=field.text.toString().trim()
            if(value.isEmpty())field.error="Заполните поле" else {d.dismiss();receive(value)}
        }
    }
    private fun watchText(field:EditText,change:()->Unit){
        field.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
            override fun afterTextChanged(s:android.text.Editable?)=change()
        })
    }
    private fun formDialog(title:String,content:View,live:Boolean=false,onClose:()->Unit={},action:()->Boolean){
        val builder=AlertDialog.Builder(this).setTitle(title)
            .setView(ScrollView(this).apply{addView(content)})
        if(!live)builder.setNegativeButton("Отмена",null)
        val dialog=builder.setPositiveButton(if(live)"Готово" else "Далее",null).create()
        dialog.setOnDismissListener{onClose()}
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(action()){dialog.dismiss();redraw()}
        }
    }
    override fun pickLevel(choice:LevelChoice,done:(Double)->Unit){
        val layout=column()
        val input=EditText(this).apply{
            keyListener=android.text.method.DigitsKeyListener.getInstance("0123456789.,")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            setSingleLine(true);setText(decimal(choice.steps[choice.start]));selectAll()
        }
        val seek=android.widget.SeekBar(this).apply{max=choice.steps.lastIndex;progress=choice.start}
        var sent:Double?=null
        fun change(value:Double){if(sent!=value){sent=value;done(value)}}
        val typed=Runnable{choice.parse(input.text.toString())?.let{change(it)}}
        if(choice.live)watchText(input){input.removeCallbacks(typed);input.postDelayed(typed,350)}
        fun setValue(index:Int){
            val pos=index.coerceIn(choice.steps.indices)
            seek.progress=pos;input.setText(decimal(choice.steps[pos]));input.setSelection(input.length())
            if(choice.live){input.removeCallbacks(typed);change(choice.steps[pos])}
        }
        seek.setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(view:android.widget.SeekBar,p:Int,user:Boolean){if(user)setValue(p)}
            override fun onStartTrackingTouch(view:android.widget.SeekBar){if(choice.live)hub.startLightGesture()}
            override fun onStopTrackingTouch(view:android.widget.SeekBar){if(choice.live)hub.endLightGesture()}
        })
        layout.addView(label(choice.hint))
        layout.addView(input);layout.addView(seek)
        val quick=when(choice.unit){
            "К"->listOf(2700,3400,4500,5600,6500)
            "°C"->listOf(40,60,80,90,100)
            else->listOf(10,25,50,75,100)
        }
        val row=LinearLayout(this)
        for(n in quick){
            val pos=choice.steps.indexOf(n.toDouble())
            if(pos>=0)row.addView(button(n.toString()){setValue(pos)},LinearLayout.LayoutParams(0,-2,1f))
        }
        layout.addView(row)
        formDialog(choice.title,layout,choice.live,{
            input.removeCallbacks(typed)
            if(choice.live)hub.endLightGesture()
        }){
            val v=choice.parse(input.text.toString())
            if(v==null){input.error="Проверьте диапазон и шаг";false}else{
                if(!choice.live || sent!=null || v!=choice.steps[choice.start])change(v)
                true
            }
        }
    }
    override fun pickColor(initial:Int,done:(Int)->Unit){
        val layout=column()
        val field=EditText(this).apply{setSingleLine(true);hint="#RRGGBB";setText(hexColor(initial));selectAll()}
        var sent:Int?=null
        watchText(field){
            val color=parseHex(field.text.toString())
            if(color!=null && sent!=color){sent=color;done(color)}
        }
        layout.addView(label("Выберите оттенок или введите цвет в формате #RRGGBB."))
        val size=(resources.displayMetrics.density*48).toInt()
        for(colors in swatches.chunked(4)){
            val row=LinearLayout(this)
            for(c in colors){
                val chip=button(""){field.setText(hexColor(c))}
                chip.contentDescription=hexColor(c)
                chip.background=android.graphics.drawable.GradientDrawable().apply{
                    setColor(0xff000000.toInt() or c);cornerRadius=size*.23f;setStroke(2,0xffd5dcd6.toInt())
                }
                row.addView(chip,LinearLayout.LayoutParams(0,size,1f).apply{setMargins(6,6,6,6)})
            }
            layout.addView(row)
        }
        layout.addView(field)
        formDialog("Цвет света",layout,live=true){
            val color=parseHex(field.text.toString())
            if(color==null){field.error="Пример #FF8855";false}else true
        }
    }
    override fun pickLights(name:String,choices:List<LampOption>,done:(String,List<String>)->Unit){
        val layout=column()
        val field=EditText(this).apply{setSingleLine(true);setText(name);hint="Название группы";filters=arrayOf(InputFilter.LengthFilter(32))}
        layout.addView(field)
        val count=label("")
        layout.addView(count)
        val lights=choices.map{item->
            android.widget.CheckBox(this).apply{
                text=item.title;textSize=16f;isChecked=item.selected
                layout.addView(this)
            }
        }
        fun refresh(){count.text="Выбрано "+lights.count{it.isChecked}+" из "+lights.size+" · нужно минимум два устройства"}
        lights.forEach{it.setOnCheckedChangeListener{_,_->refresh()}};refresh()
        formDialog("Группа устройств",layout){
            val ids=choices.indices.filter{lights[it].isChecked}.map{choices[it].id}
            if(field.text.isBlank() || ids.size<2){notice("Укажите название и выберите хотя бы два устройства");false}
            else {done(field.text.toString(),ids);true}
        }
    }
    override fun notice(message:String){Toast.makeText(this,message,Toast.LENGTH_SHORT).show()}
    override fun openStationDraft(text:String):Boolean{
        val uri=Uri.parse(stationDraftUri(text))
        // Never put a private command in a web URL or pass it to other handlers.
        return listOf("org.telegram.messenger","org.telegram.messenger.web").any{app->
            runCatching{startActivity(Intent(Intent.ACTION_VIEW,uri).setPackage(app))}.isSuccess
        }
    }
    override fun stationText(title:String,done:(String)->Unit){
        val field=EditText(this).apply{
            isSaveEnabled=false
            setSingleLine(true)
            hint="Введите фразу для Станции"
            filters=arrayOf(InputFilter.LengthFilter(250))
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(field)
            .setPositiveButton("Далее"){_,_->done(field.text.toString())}
            .setNegativeButton("Отмена",null).create()
        dialog.setOnDismissListener{field.text.clear()}
        dialog.show()
    }
    override fun input(title:String,current:String,done:(String)->Unit) {
        val field=EditText(this)
        field.setSingleLine(true);field.setText(current);field.selectAll()
        field.filters=arrayOf(InputFilter.LengthFilter(32))
        AlertDialog.Builder(this).setTitle(title).setView(field)
            .setPositiveButton("Сохранить"){_,_->done(field.text.toString());screen.invalidate()}
            .setNegativeButton("Отмена",null).show()
    }
    override fun confirm(message:String,ok:()->Unit) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("Да"){_,_->ok();screen.invalidate()}
            .setNegativeButton("Отмена",null).show()
    }
}

private class HomeView(context:Context,val panel:Panel):View(context) {
    private val art=AndroidBoard()
    private val scale get()=min(width/1280.0,height/800.0).coerceAtLeast(.01)
    private val dx get()=(width-1280*scale)*.5
    private val dy get()=(height-800*scale)*.5
    private fun pos(x:Float,y:Float)=Pt((x-dx)/scale,(y-dy)/scale)
    private var pinch=false
    private val detector=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean {
            panel.zoom(pos(d.focusX,d.focusY),d.scaleFactor.toDouble())
            invalidate();return true
        }
    }).apply { isQuickScaleEnabled=false }

    override fun onDraw(canvas:Canvas){
        canvas.drawColor(PAPER or 0xff000000.toInt())
        canvas.save()
        canvas.translate(dx.toFloat(),dy.toFloat())
        canvas.scale(scale.toFloat(),scale.toFloat())
        art.target=canvas
        panel.draw(art)
        canvas.restore()
        if(panel.needsFrame)postInvalidateOnAnimation()
        else panel.repaintAfter?.let{postInvalidateDelayed(it)}
    }
    override fun performClick():Boolean {super.performClick();return true}
    override fun onGenericMotionEvent(e:MotionEvent):Boolean{
        if(e.actionMasked==MotionEvent.ACTION_SCROLL && panel.viewport.contains(pos(e.x,e.y))){
            panel.wheel(-e.getAxisValue(MotionEvent.AXIS_VSCROLL).toDouble());invalidate();return true
        }
        return super.onGenericMotionEvent(e)
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        val point=pos(event.x,event.y)
        if(event.actionMasked==MotionEvent.ACTION_DOWN)pinch=false
        if(event.pointerCount>1 && !pinch){panel.cancel();pinch=true}
        detector.onTouchEvent(event)
        if(!pinch)when(event.actionMasked){
            MotionEvent.ACTION_DOWN->panel.press(point)
            MotionEvent.ACTION_MOVE->panel.move(point)
            MotionEvent.ACTION_UP->{panel.release(point);performClick()}
            MotionEvent.ACTION_CANCEL->panel.cancel()
        }
        invalidate()
        return true
    }
}

private class AndroidBoard:Paintboard{
    lateinit var target: Canvas
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply {strokeCap=Paint.Cap.ROUND}
    private val normal=Typeface.create("sans-serif",Typeface.NORMAL)
    private val weight=Typeface.create("sans-serif",Typeface.BOLD)
    private fun color(rgb:Int){brush.color=if(rgb ushr 24==0)rgb or 0xff000000.toInt() else rgb}
    private val hue=android.graphics.SweepGradient(0f,0f,intArrayOf(
        0xffff0000.toInt(),0xffffff00.toInt(),0xff00ff00.toInt(),0xff00ffff.toInt(),
        0xff0000ff.toInt(),0xffff00ff.toInt(),0xffff0000.toInt()),null)
    private val fade=android.graphics.RadialGradient(0f,0f,1f,0xffffffff.toInt(),0x00ffffff,android.graphics.Shader.TileMode.CLAMP)
    override fun spectrum(center:Pt,radius:Double){
        target.save();target.translate(center.x.toFloat(),center.y.toFloat())
        target.scale(radius.toFloat(),radius.toFloat())
        brush.alpha=255;brush.shader=hue;target.drawCircle(0f,0f,1f,brush)
        brush.shader=fade;target.drawCircle(0f,0f,1f,brush)
        brush.shader=null;target.restore()
    }
    private fun font(size:Double,bold:Boolean){
        brush.typeface=if(bold)weight else normal
        brush.textSize=size.toFloat()
    }
    override fun clip(rect:Box){
        target.save();target.clipRect(rect.x.toFloat(),rect.y.toFloat(),rect.r.toFloat(),rect.b.toFloat())
    }
    override fun restore(){target.restore()}
    override fun rect(rect:Box,radius:Double,fill:Int){
        color(fill)
        target.drawRoundRect(rect.x.toFloat(),rect.y.toFloat(),rect.r.toFloat(),rect.b.toFloat(),radius.toFloat(),radius.toFloat(),brush)
    }
    override fun dots(points:FloatArray,radius:Double,fill:Int){
        color(fill);brush.strokeWidth=(2*radius).toFloat()
        target.drawPoints(points,brush)
    }
    override fun circle(p:Pt,radius:Double,fill:Int){
        color(fill);target.drawCircle(p.x.toFloat(),p.y.toFloat(),radius.toFloat(),brush)
    }
    override fun line(a:Pt,b:Pt,color:Int,thick:Double){
        color(color);brush.strokeWidth=thick.toFloat()
        target.drawLine(a.x.toFloat(),a.y.toFloat(),b.x.toFloat(),b.y.toFloat(),brush)
    }
    override fun width(s:String,size:Double,bold:Boolean):Double{
        font(size,bold);return brush.measureText(s).toDouble()
    }
    override fun text(s:String,p:Pt,size:Double,color:Int,bold:Boolean,align:Double){
        font(size,bold);color(color)
        val left=p.x-align*brush.measureText(s)
        val baseline=p.y-(brush.ascent()+brush.descent())*.5
        target.drawText(s,left.toFloat(),baseline.toFloat(),brush)
    }
}
