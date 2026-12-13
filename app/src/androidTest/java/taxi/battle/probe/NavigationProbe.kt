package taxi.battle.probe

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import taxi.battle.RussianLabels
import taxi.battle.Bounds
import taxi.battle.OcrLine
import taxi.battle.navBar
import taxi.battle.norm
import java.util.concurrent.TimeUnit

/** Read-only instrument. Only allowlisted labels, counters, coordinates and flags leave memory. */
class NavigationProbe : Instrumentation() {
    private val vocabulary = listOf("Профиль","История заказов","Выйти на линию","Завершён","Комфорт",
        "Комфорт+","Создан","Выполнено","Комиссия","Стоимость поездки")
    private var storageToken: java.util.UUID? = null
    private var restart = false
    private var reportExamples=false
    private var backupsOnly=false
    private var storageOnly = false
    private var syntheticOnly = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        reportExamples=arguments?.getString("reportExamples")=="true"
        backupsOnly=arguments?.getString("backupsOnly")=="true"
        storageOnly = arguments?.getString("storageOnly") == "true"
        if(storageOnly) storageToken = java.util.UUID.fromString(arguments?.getString("storageToken"))
        restart = arguments?.getString("checkRestart") == "true"
        syntheticOnly = arguments?.getString("syntheticOnly") == "true"
        start()
    }
    override fun onStart() {
        val result = Bundle()
        if(reportExamples) {
            result.putString("images",taxi.battle.renderReportExamples(targetContext))
            finish(-1,result)
            return
        }
        if(backupsOnly) {
            try {
                taxi.battle.verifyBackups(targetContext)
                result.putString("backups","passed"); finish(-1,result)
            } catch(e:Exception) {
                result.putString("failure",e.javaClass.simpleName+"@"+e.stackTrace.take(5).joinToString { it.fileName+":"+it.lineNumber }); finish(0,result)
            }
            return
        }
        if(storageOnly) {
            try {
                taxi.battle.verifyCollectedStorage(targetContext,requireNotNull(storageToken),restart)
                result.putString("storage","passed")
                finish(-1,result)
            } catch(e: Exception) {
                result.putString("failure",e.javaClass.simpleName + "@" + e.stackTrace.firstOrNull { it.fileName=="CollectedStorageProbe.kt" }?.lineNumber)
                finish(0,result)
            }
            return
        }
        val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        fun read(image: Bitmap): List<OcrLine> = Tasks.await(reader.process(InputImage.fromBitmap(image,0)),
            12,TimeUnit.SECONDS).textBlocks.flatMap { it.lines }.mapNotNull { l ->
                l.boundingBox?.let { OcrLine(l.text,it.left,it.top,it.right,it.bottom) }
            }
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=32f; color=Color.BLACK }
            val image = Bitmap.createBitmap(640,640,Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            vocabulary.forEachIndexed { i,label -> canvas.drawText(label,24f,48f+i*60,paint) }
            val samples = read(image)
            if (syntheticOnly) {
                RussianLabels().use { russian ->
                    russian.prepare(targetContext)
                    for ((i,label) in vocabulary.withIndex()) {
                        val row = samples.singleOrNull { it.cy in (i*60+10)..(i*60+52) }
                        val start = SystemClock.elapsedRealtime()
                        val text = row?.let { russian.read(image,Bounds(it.left,it.top,it.right,it.bottom)) }
                        result.putString("rus$i","exact=${text==label} ms=${SystemClock.elapsedRealtime()-start}")
                    }
                }
            }
            image.recycle()
            for ((i,label) in vocabulary.withIndex()) {
                val row = samples.filter { it.cy in (i*60+10)..(i*60+52) }
                result.putString("synthetic$i","exact=${row.any { it.text==label }} norm=${row.any { it.norm==norm(label) }} rows=${row.size}")
            }
            if (syntheticOnly) { finish(-1,result); return }
            val ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val info = ui.serviceInfo
            info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            ui.serviceInfo = info
            val root = (1..15).firstNotNullOfOrNull {
                SystemClock.sleep(120)
                ui.rootInActiveWindow?.takeIf { it.packageName == "ru.yandex.taximeter" }
            } ?: error("window")
            check(root.packageName == "ru.yandex.taximeter")
            val profile = mutableListOf<Rect>()
            fun visit(n: AccessibilityNodeInfo) {
                if(n.windowId!=root.windowId || n.packageName!="ru.yandex.taximeter") return
                if (n.isVisibleToUser && n.isEnabled && listOf(n.text,n.contentDescription).any { it?.toString()=="Профиль" })
                    profile.add(Rect().also(n::getBoundsInScreen))
                for(i in 0 until n.childCount) n.getChild(i)?.let(::visit)
            }
            visit(root)
            val rect = profile.single()
            val snap = ui.takeScreenshot() ?: error("frame")
            check(ui.rootInActiveWindow?.windowId == root.windowId)
            val start = SystemClock.elapsedRealtime()
            val lines = read(snap)
            result.putString("live","w=${snap.width} h=${snap.height} ms=${SystemClock.elapsedRealtime()-start} lines=${lines.size} profileNode=$rect nav=${navBar(lines,snap.width,snap.height)!=null}")
            for ((i,label) in vocabulary.withIndex()) {
                result.putString("live$i","exact=${lines.count { it.text==label }} norm=${lines.count { it.norm==norm(label) }} substring=${lines.count { norm(label) in it.norm }}")
            }
            val inside = lines.filter { rect.contains(it.cx,it.cy) }
            result.putString("profileRegion","lines=${inside.size} bounds=${inside.map { Rect(it.left,it.top,it.right,it.bottom) }}")
            snap.recycle()
            finish(-1,result)
        } catch(e: Exception) {
            result.putString("error",e.javaClass.simpleName + " line=" + e.stackTrace.firstOrNull { it.className == javaClass.name }?.lineNumber)
            finish(0,result)
        } finally { reader.close() }
    }
}
