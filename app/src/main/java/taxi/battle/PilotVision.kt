package taxi.battle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

internal class RussianLabels : AutoCloseable {
    private var engine: TessBaseAPI? = null

    fun prepare(ctx: Context) {
        if (engine != null) return
        val root = File(ctx.noBackupFilesDir,"navigation-ocr-v1")
        val dir = File(root,"tessdata")
        val model = File(dir,"rus.traineddata")
        if (!model.exists()) {
            check(dir.mkdirs() || dir.isDirectory)
            val temp = File.createTempFile("rus-", ".tmp", dir)
            try {
                ctx.assets.open("ocr/rus.traineddata").use { input -> temp.outputStream().use { input.copyTo(it) } }
                check(temp.renameTo(model) || model.isFile)
            } finally { temp.delete() }
        }
        val api = TessBaseAPI()
        try {
            check(api.init(root.absolutePath,"rus"))
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            engine = api
        } catch (e: Throwable) { api.recycle(); throw e }
    }

    fun read(frame: Bitmap, box: Bounds): String {
        if (!Bounds(0,0,frame.width,frame.height).contains(box)) return ""
        val w = box.right-box.left
        val h = box.bottom-box.top
        if (w > 1200 || h > 180) return ""
        val scale = if (h < 36) 2 else 1
        val padded = Bitmap.createBitmap(w*scale+24,h*scale+24,Bitmap.Config.ARGB_8888)
        try {
            val bg = frame.getPixel(box.left,box.top)
            padded.eraseColor(if (Color.luminance(bg) < .5f) Color.BLACK else Color.WHITE)
            Canvas(padded).drawBitmap(frame,Rect(box.left,box.top,box.right,box.bottom),
                Rect(12,12,12+w*scale,12+h*scale),Paint(Paint.FILTER_BITMAP_FLAG))
            val api = checkNotNull(engine)
            try { api.setImage(padded); return api.getUTF8Text().orEmpty().trim() } finally { api.clear() }
        } finally { padded.recycle() }
    }

    override fun close() { engine?.recycle(); engine = null }
}

@Suppress("DEPRECATION")
internal fun navigationNodes(root: AccessibilityNodeInfo?, window: Int): List<NavNode> {
    if (root == null) halt(PilotStop.WINDOW)
    val found = mutableListOf<NavNode>()
    var visited = 0
    fun visit(n: AccessibilityNodeInfo, depth: Int) {
        try {
            if (n.windowId != window || n.packageName?.toString() != AutoService.YP) halt(PilotStop.WINDOW)
            if (++visited > 1024 || depth > 64) halt(PilotStop.SCREEN)
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            if (n.isVisibleToUser && (PilotFrame.dangerous(text) || PilotFrame.dangerous(desc))) halt(PilotStop.WORK)
            for (label in NavLabel.entries) {
                val t = sameCaption(text,label.caption)
                val d = sameCaption(desc,label.caption)
                if (t || d) {
                    val r = Rect().also(n::getBoundsInScreen)
                    found += NavNode(label,Bounds(r.left,r.top,r.right,r.bottom),n.isVisibleToUser,n.isEnabled,
                        n.isClickable,window,t,d,n.viewIdResourceName!=null)
                }
            }
            for (i in 0 until n.childCount) visit(n.getChild(i) ?: halt(PilotStop.SCREEN),depth+1)
        } finally { n.recycle() }
    }
    visit(root,0)
    return found
}
