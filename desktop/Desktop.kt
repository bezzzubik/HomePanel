package ru.homepanel.demo

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.event.*
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.swing.*
import kotlin.math.*

class DesktopBoard(private val g:Graphics2D):Paintboard {
    private var oldClip:Shape?=null
    private companion object {
        val wheel by lazy{
            val img=BufferedImage(400,400,BufferedImage.TYPE_INT_ARGB)
            for(y in 0 until 400)for(x in 0 until 400){
                val dx=x-199.5;val dy=y-199.5;val r=hypot(dx,dy)/200.0
                if(r<=1.0)img.setRGB(x,y,Color.HSBtoRGB((atan2(dy,dx)/(2*PI)).toFloat(),r.toFloat(),1f))
            }
            img
        }
    }
    override fun spectrum(center:Pt,radius:Double){
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(wheel,(center.x-radius).roundToInt(),(center.y-radius).roundToInt(),
            (radius*2).roundToInt(),(radius*2).roundToInt(),null)
    }
    private fun ink(rgb:Int)=Color(rgb,rgb ushr 24!=0)
    private val regular=Font("Segoe UI",Font.PLAIN,16)
    private val boldFont=Font("Segoe UI",Font.BOLD,16)
    init {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }
    override fun clip(rect:Box){
        oldClip=g.clip;g.clip(Rectangle2D.Double(rect.x,rect.y,rect.w,rect.h))
    }
    override fun restore(){g.clip=oldClip}
    override fun rect(rect:Box,radius:Double,fill:Int){
        g.color=ink(fill);g.fill(RoundRectangle2D.Double(rect.x,rect.y,rect.w,rect.h,radius*2,radius*2))
    }
    override fun line(a:Pt,b:Pt,color:Int,thick:Double){
        g.color=ink(color);g.stroke=BasicStroke(thick.toFloat(),BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND)
        g.draw(Line2D.Double(a.x,a.y,b.x,b.y))
    }
    override fun circle(p:Pt,radius:Double,fill:Int){
        g.color=ink(fill);g.fill(Ellipse2D.Double(p.x-radius,p.y-radius,radius*2,radius*2))
    }
    override fun width(s:String,size:Double,bold:Boolean):Double{
        g.font=(if(bold)boldFont else regular).deriveFont(size.toFloat())
        return g.font.getStringBounds(s,g.fontRenderContext).width
    }
    override fun text(s:String,p:Pt,size:Double,color:Int,bold:Boolean,align:Double){
        val x=p.x-align*width(s,size,bold)
        val metrics=g.fontMetrics
        g.color=ink(color)
        g.drawString(s,x.toFloat(),(p.y+(metrics.ascent-metrics.descent)*.5).toFloat())
    }
}

fun Panel.render():BufferedImage {
    val image=BufferedImage(1280,800,BufferedImage.TYPE_INT_RGB)
    val g=image.createGraphics()
    draw(DesktopBoard(g));g.dispose()
    return image
}

class WindowPanel(private val file:File):JPanel(),Platform {
    private fun load()=if(file.exists()) Storage.decode(file.readBytes())?:Plan() else Plan()
    private val controller=Panel(load(),this){plan->
        runCatching {
            file.parentFile.mkdirs()
            val temp=File(file.parentFile,"preview.tmp")
            temp.writeBytes(Storage.encode(plan))
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {notice("Не удалось сохранить план. Откройте проект из доступной для записи папки.")}
    }
    private val hub=Hub(controller,this)
    fun visibleOnDesktop(visible:Boolean)=hub.visible(visible)
    private var clientText=""
    private var homeKey=""
    override fun ui(task:()->Unit){SwingUtilities.invokeLater{task()}}
    override fun redraw(){repaint()}
    override fun open(url:String)=runCatching {
        require(url.startsWith("$AUTH/"))
        java.awt.Desktop.getDesktop().browse(java.net.URI(url));true
    }.getOrDefault(false)
    override fun session():Session?=null
    override fun persist(value:Session?){ /* PC sessions are deliberately memory only. */ }
    override fun client()=clientText
    override fun rememberClient(value:String){clientText=value}
    override fun lastHome()=homeKey
    override fun selectHome(id:String){homeKey=id}
    private fun planFile(id:String)=File(file.parentFile,"home-"+digest(id)+".dat")
    override fun readPlan(home:String)=runCatching{Storage.decode(planFile(home).readBytes())}.getOrNull()
    override fun storePlan(home:String,plan:Plan){
        runCatching {
            val into=planFile(home)
            val temp=File(into.parentFile,into.name+".tmp")
            temp.writeBytes(Storage.encode(plan))
            Files.move(temp.toPath(),into.toPath(),StandardCopyOption.REPLACE_EXISTING)
        }.onFailure{notice("Не удалось сохранить расстановку")}
    }
    private fun snapshot(key:String)=File(file.parentFile,file.name+"."+digest(key)+".copy")
    override fun readSnapshot(key:String)=snapshot(key).takeIf{it.exists()}?.let{
        runCatching{require(it.length()<=2_000_000);it.readBytes()}.getOrElse{ByteArray(0)}
    }
    override fun writeSnapshot(key:String,bytes:ByteArray):Boolean {
        val dest=snapshot(key)
        dest.parentFile?.mkdirs()
        val tmp=Files.createTempFile(dest.absoluteFile.parentFile.toPath(),"layout-",".tmp")
        try {
            Files.write(tmp,bytes)
            Files.move(tmp,dest.toPath(),StandardCopyOption.REPLACE_EXISTING)
            return true
        }finally{Files.deleteIfExists(tmp)}
    }
    override fun promptId(value:String,done:(String)->Unit){
        input("Client ID Яндекс OAuth · вход до закрытия окна",value,done)
    }
    override fun code(url:String,receive:(String)->Unit){
        val token=url.isEmpty()
        val field=JPasswordField(34)
        val parts=if(token)mutableListOf<Any>("Вставьте значение access_token без префикса Bearer.",
            "Не вводите пароль или Client secret.")
        else mutableListOf<Any>("Разрешите доступ на сайте Яндекса.","Вставьте полный код с учётом регистра и символов.")
        if(!token && !open(url)){parts.add("Скопируйте ссылку в свой браузер");parts.add(JTextField(url,36).apply{isEditable=false})}
        parts.add(field)
        val result=JOptionPane.showOptionDialog(this,parts.toTypedArray(),"Вход в Яндекс",JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,null,arrayOf("Войти","Отмена"),"Войти")
        val chars=field.password
        try{if(result==0)receive(String(chars))}finally{chars.fill(' ');field.text=""}
    }
    private fun watchText(field:JTextField,change:()->Unit){
        field.document.addDocumentListener(object:javax.swing.event.DocumentListener{
            override fun insertUpdate(e:javax.swing.event.DocumentEvent)=change()
            override fun removeUpdate(e:javax.swing.event.DocumentEvent)=change()
            override fun changedUpdate(e:javax.swing.event.DocumentEvent)=change()
        })
    }
    private fun next(title:String,parts:Array<Any>,live:Boolean=false)=JOptionPane.showOptionDialog(
        this,parts,title,JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE,null,
        if(live)arrayOf("Готово") else arrayOf("Далее","Отмена"),if(live)"Готово" else "Далее")==0
    override fun pickLevel(choice:LevelChoice,done:(Double)->Unit){
        val field=JTextField(decimal(choice.steps[choice.start]),12)
        val bar=JSlider(0,choice.steps.lastIndex,choice.start).apply{preferredSize=Dimension(376,48)}
        var sent:Double?=null
        fun change(n:Double){if(sent!=n){sent=n;done(n)}}
        val typed=javax.swing.Timer(350){choice.parse(field.text)?.let{change(it)}}.apply{isRepeats=false}
        if(choice.live)watchText(field){typed.restart()}
        bar.addChangeListener{
            val value=choice.steps[bar.value]
            field.text=decimal(value)
            if(choice.live){
                typed.stop()
                if(bar.valueIsAdjusting)hub.startLightGesture()
                change(value)
                if(!bar.valueIsAdjusting)hub.endLightGesture()
            }
        }
        val row=JPanel()
        val presets=when(choice.unit){
            "К"->listOf(2700,3400,4500,5600,6500)
            "°C"->listOf(40,60,80,90,100)
            else->listOf(10,25,50,75,100)
        }
        for(n in presets){
            val pos=choice.steps.indexOf(n.toDouble())
            if(pos>=0)row.add(JButton(n.toString()).apply{addActionListener{bar.value=pos;field.text=n.toString()}})
        }
        try {
            while(next(choice.title,arrayOf(choice.hint,field,bar,row),choice.live)){
                val n=choice.parse(field.text)
                if(n!=null){
                    if(!choice.live || sent!=null || n!=choice.steps[choice.start])change(n)
                    return
                }
                field.selectAll()
                JOptionPane.showMessageDialog(this,"Проверьте диапазон и шаг")
            }
        }finally{typed.stop();if(choice.live)hub.endLightGesture()}
    }
    override fun pickColor(initial:Int,done:(Int)->Unit){
        val field=JTextField(hexColor(initial),12)
        var sent:Int?=null
        watchText(field){
            val color=parseHex(field.text)
            if(color!=null && color!=sent){sent=color;done(color)}
        }
        val grid=JPanel(java.awt.GridLayout(4,4,7,7))
        for(c in swatches){
            val chip=object:JButton(){
                override fun paintComponent(g:Graphics){
                    g.color=Color(c)
                    g.fillRoundRect(1,1,width-2,height-2,14,14)
                    g.color=if(isFocusOwner)Color.BLACK else Color(0xBCCDC3)
                    g.drawRoundRect(1,1,width-3,height-3,14,14)
                }
            }
            chip.toolTipText=hexColor(c);chip.preferredSize=Dimension(74,44)
            chip.addActionListener{field.text=hexColor(c)}
            grid.add(chip)
        }
        while(next("Цвет света",arrayOf("Выберите оттенок или введите цвет в формате #RRGGBB.",grid,field),live=true)){
            val value=parseHex(field.text)
            if(value!=null)return
            field.selectAll();JOptionPane.showMessageDialog(this,"Пример #FF8855")
        }
    }
    override fun pickLights(name:String,choices:List<LampOption>,done:(String,List<String>)->Unit){
        val field=JTextField(name,28)
        val panel=JPanel(java.awt.GridLayout(0,1,1,4))
        val lights=choices.map{lamp->
            JCheckBox().apply{
                putClientProperty("html.disable",true);text=lamp.title;isSelected=lamp.selected
                font=Font("Segoe UI",Font.PLAIN,16);panel.add(this)
            }
        }
        val count=JLabel()
        fun updateCount(){count.text="Выбрано "+lights.count{it.isSelected}+" из "+lights.size+" · нужно минимум два устройства"}
        lights.forEach{it.addActionListener{updateCount()}};updateCount()
        val list=JScrollPane(panel).apply{preferredSize=Dimension(455,(choices.size*38+22).coerceIn(120,325))}
        while(next("Группа устройств",arrayOf("Название группы",field,count,list))){
            val ids=choices.indices.filter{lights[it].isSelected}.map{choices[it].id}
            if(field.text.trim().length in 1..32 && ids.size>=2){done(field.text,ids);repaint();return}
            JOptionPane.showMessageDialog(this,"Нужно название до 32 символов и хотя бы два устройства.")
        }
    }
    override fun menu(title:String,body:String,options:List<String>,done:(Int)->Unit){
        val panel=JPanel()
        panel.layout=BoxLayout(panel,BoxLayout.Y_AXIS)
        val text=JTextArea(body).apply{isEditable=false;lineWrap=true;wrapStyleWord=true;font=Font("Segoe UI",Font.PLAIN,16);margin=java.awt.Insets(8,10,8,10)}
        panel.add(JScrollPane(text).apply{preferredSize=Dimension(445,(body.lines().size*26+65).coerceIn(79,233))})
        val list=JPanel(java.awt.GridLayout(0,1,1,4))
        var index=-1
        val pane=JOptionPane(panel,JOptionPane.PLAIN_MESSAGE,JOptionPane.DEFAULT_OPTION,null,arrayOf("Закрыть"))
        options.forEachIndexed{i,opt->
            val button=JButton().apply{putClientProperty("html.disable",true);this.text=opt;font=Font("Segoe UI",Font.PLAIN,16)}
            button.addActionListener{index=i;pane.value=0}
            list.add(button)
        }
        panel.add(JScrollPane(list).apply{preferredSize=Dimension(445,(options.size*42+12).coerceAtMost(238))})
        val dialog=pane.createDialog(this,title)
        dialog.isVisible=true;dialog.dispose()
        if(index>=0)done(index)
        repaint()
    }
    private val scale get()=min(width/1280.0,height/800.0).coerceAtLeast(.02)
    private val left get()=(width-1280*scale)*.5
    private val top get()=(height-800*scale)*.5
    private fun pt(e:MouseEvent)=Pt((e.x-left)/scale,(e.y-top)/scale)
    init {
        background=Color(PAPER)
        hub.start()
        val m=object:MouseAdapter(){
            override fun mousePressed(e:MouseEvent){
                if(SwingUtilities.isLeftMouseButton(e)){controller.press(pt(e));repaint()}
            }
            override fun mouseReleased(e:MouseEvent){
                if(SwingUtilities.isLeftMouseButton(e)){controller.release(pt(e));repaint()}
            }
            override fun mouseDragged(e:MouseEvent){controller.move(pt(e));repaint()}
            override fun mouseWheelMoved(e:MouseWheelEvent){
                val p=pt(e)
                if(controller.cam.map.contains(p))controller.zoom(p,1.14.pow(-e.preciseWheelRotation))
                else if(controller.viewport.contains(p))controller.wheel(e.preciseWheelRotation)
                repaint()
            }
        }
        addMouseListener(m);addMouseMotionListener(m);addMouseWheelListener(m)
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ESCAPE"),"back")
        actionMap.put("back",object:AbstractAction(){
            override fun actionPerformed(e:ActionEvent){controller.back();repaint()}
        })
    }
    private val animationTimer=javax.swing.Timer(15){repaint()}.apply{isRepeats=false}
    override fun paintComponent(graphics:Graphics){
        super.paintComponent(graphics)
        val g=graphics.create() as Graphics2D
        g.translate(left,top);g.scale(scale,scale)
        controller.draw(DesktopBoard(g));g.dispose()
        if(isShowing){
            val next=if(controller.needsFrame)15L else controller.repaintAfter
            if(next==null)animationTimer.stop() else {
                animationTimer.initialDelay=next.toInt()
                animationTimer.restart()
            }
        }
    }
    override fun input(title:String,current:String,done:(String)->Unit) {
        JOptionPane.showInputDialog(this,title,current)?.let(done)
    }
    override fun notice(message:String){JOptionPane.showMessageDialog(this,message,"Мой дом",JOptionPane.INFORMATION_MESSAGE)}
    override fun confirm(message:String,ok:()->Unit){
        val r=JOptionPane.showOptionDialog(this,message,"Мой дом",JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,null,arrayOf("Да","Отмена"),"Отмена")
        if(r==0)ok()
    }
}

fun main(){
    SwingUtilities.invokeLater {
        val root=File(WindowPanel::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        val frame=JFrame("Мой дом · HomePanel")
        frame.defaultCloseOperation=WindowConstants.EXIT_ON_CLOSE
        val view=WindowPanel(File(root,"preview.dat"))
        frame.contentPane=view
        frame.addWindowListener(object:WindowAdapter(){
            override fun windowIconified(e:WindowEvent){view.visibleOnDesktop(false)}
            override fun windowDeiconified(e:WindowEvent){view.visibleOnDesktop(true)}
        })
        val screen=java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        val k=min(1.0,min((screen.width-36)/1280.0,(screen.height-88)/800.0))
        frame.contentPane.preferredSize=Dimension((1280*k).toInt(),(800*k).toInt())
        frame.pack();frame.setLocationRelativeTo(null);frame.isVisible=true
    }
}
