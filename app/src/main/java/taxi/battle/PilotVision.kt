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

    // Locate the word itself even when the first OCR engine supplied no text boxes.
    fun locateProfile(frame: Bitmap, area: Bounds): OcrLine? {
        val width = area.right - area.left
        val height = area.bottom - area.top
        val pixels = IntArray(width * height)
        frame.getPixels(pixels,0,width,area.left,area.top,width,height)
        for (i in pixels.indices) {
            val value = Color.red(pixels[i])
            val level = 255 - (value * 4).coerceAtMost(255)
            pixels[i] = Color.rgb(level,level,level)
        }
        val mono = Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888)
        val scaled = Bitmap.createScaledBitmap(mono,width*2,height*2,true)
        val api = checkNotNull(engine)
        try {
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
            api.setImage(scaled)
            api.getUTF8Text()
            val iter = api.resultIterator ?: return null
            try {
                iter.begin()
                val matches = mutableListOf<OcrLine>()
                val word = TessBaseAPI.PageIteratorLevel.RIL_WORD
                do {
                    if (sameCaption(iter.getUTF8Text(word).orEmpty(),"Профиль")) {
                        val r = iter.getBoundingRect(word)
                        matches += OcrLine("Профиль",area.left+r.left/2,area.top+r.top/2,
                            area.left+(r.right+1)/2,area.top+(r.bottom+1)/2)
                    }
                } while (iter.next(word))
                return matches.singleOrNull()
            } finally { iter.delete() }
        } finally {
            api.clear()
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            scaled.recycle()
            mono.recycle()
        }
    }

    fun lines(frame: Bitmap): List<OcrLine> {
        val api = checkNotNull(engine)
        try {
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
            api.setImage(frame)
            api.getUTF8Text()
            val iter = api.resultIterator ?: return emptyList()
            try {
                iter.begin()
                val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                return buildList {
                    do {
                        val text = iter.getUTF8Text(level)?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            val r = iter.getBoundingRect(level)
                            add(OcrLine(text,r.left,r.top,r.right,r.bottom))
                        }
                    } while (iter.next(level))
                }
            } finally { iter.delete() }
        } finally {
            api.clear()
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
        }
    }

    override fun close() { engine?.recycle(); engine = null }
}

