package taxi.battle

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import java.io.ByteArrayOutputStream

// Картинки для Telegram: рисуются на устройстве обычным android.graphics, без сторонних библиотек.
// Палитра — та же, что в приложении (Ui.kt).

object Charts {
    private const val W = 1200

    private fun paint(c: androidx.compose.ui.graphics.Color, size: Float, bold: Boolean = false, serif: Boolean = false, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.toArgb(); textSize = size; textAlign = align
            typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun fill(c: androidx.compose.ui.graphics.Color) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.toArgb(); style = Paint.Style.FILL }
    private fun stroke(c: androidx.compose.ui.graphics.Color, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.toArgb(); style = Paint.Style.STROKE; strokeWidth = w; strokeJoin = Paint.Join.ROUND }

    private fun png(b: Bitmap): ByteArray = ByteArrayOutputStream().use { out -> b.compress(Bitmap.CompressFormat.PNG, 100, out); b.recycle(); out.toByteArray() }

    private fun canvas(h: Int, draw: Canvas.() -> Unit): ByteArray {
        val b = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(BG.toArgb()); draw() }
        return png(b)
    }

    private fun Canvas.header(title: String, sub: String) {
        drawText("РАБСТВО ЯНДЕКСА", 48f, 58f, paint(GOLD, 24f, bold = true))
        drawText(title, 48f, 112f, paint(INK, 44f, serif = true))
        drawText(sub, 48f, 154f, paint(DIM, 26f))
    }

    private fun Canvas.metric(x: Float, y: Float, label: String, value: String, c: androidx.compose.ui.graphics.Color = INK) {
        drawText(label, x, y, paint(DIM, 24f))
        drawText(value, x, y + 44f, paint(c, 38f, bold = true))
    }

    private fun Canvas.progress(x: Float, y: Float, w: Float, frac: Double, c: androidx.compose.ui.graphics.Color) {
        drawRoundRect(RectF(x, y, x + w, y + 16f), 8f, 8f, fill(LINE))
        drawRoundRect(RectF(x, y, x + w * frac.coerceIn(0.0, 1.0).toFloat(), y + 16f), 8f, 8f, fill(c))
    }

    /** Линии по общей шкале в прямоугольнике; ось X — часы. */
    private fun Canvas.lines(series: List<Pair<androidx.compose.ui.graphics.Color, List<Pair<Float, Long>>>>, r: RectF) {
        val maxX = series.flatMap { it.second }.maxOfOrNull { it.first }?.coerceAtLeast(1f) ?: 1f
        val maxY = series.flatMap { it.second }.maxOfOrNull { it.second }?.coerceAtLeast(1L) ?: 1L
        for (i in 0..2) {
            val y = r.bottom - r.height() * i / 2
            drawLine(r.left, y, r.right, y, stroke(LINE, 1.5f))
            drawText(rub(maxY * i / 2), r.left - 12f, y + 8f, paint(DIM, 22f, align = Paint.Align.RIGHT))
        }
        val step = if (maxX > 8) 2 else 1
        for (h in 0..maxX.toInt() step step) drawText("$h ч", r.left + r.width() * h / maxX, r.bottom + 32f, paint(DIM, 22f, align = Paint.Align.CENTER))
        for ((c, pts) in series) {
            if (pts.size < 2) continue
            val path = Path()
            pts.forEachIndexed { i, (x, y) ->
                val px = r.left + r.width() * x / maxX; val py = r.bottom - r.height() * y / maxY
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, stroke(c, 5f))
            pts.last().let { (x, y) -> drawCircle(r.left + r.width() * x / maxX, r.bottom - r.height() * y / maxY, 8f, fill(c)) }
        }
    }

    /** Столбцы со значением над каждым; null — прочерк. */
    private fun Canvas.bars(labels: List<String>, values: List<Long?>, r: RectF, color: (Int, Long) -> androidx.compose.ui.graphics.Color) {
        val max = values.filterNotNull().maxOrNull()?.coerceAtLeast(1L) ?: 1L
        val slot = r.width() / labels.size
        drawLine(r.left, r.bottom, r.right, r.bottom, stroke(LINE, 1.5f))
        labels.forEachIndexed { i, l ->
            val cx = r.left + slot * i + slot / 2
            drawText(l, cx, r.bottom + 30f, paint(DIM, 21f, align = Paint.Align.CENTER))
            val v = values[i]
            if (v == null) { drawText("—", cx, r.bottom - 10f, paint(DIM, 22f, align = Paint.Align.CENTER)); return@forEachIndexed }
            val h = (r.height() - 30f) * v.coerceAtLeast(0L) / max
            drawRect(cx - slot * 0.32f, r.bottom - h, cx + slot * 0.32f, r.bottom, fill(color(i, v)))
            if (labels.size <= 16) drawText("%,d".format((v + 50) / 100).replace(',', ' '), cx, r.bottom - h - 8f, paint(INK, 20f, align = Paint.Align.CENTER))
        }
    }

    // ---------- Карточки ----------

    /** Итог или текущее состояние смены: деньги, цель, кривая против средней, доход по часам, место среди смен. */
    fun shift(s: State, sh: Shift, now: Long): ByteArray = canvas(1080) {
        val end = sh.end ?: now
        val st = s.stats(sh, end)
        header(
            (if (sh.end == null) "Смена идёт" else "Итог смены") + (sh.number?.let { " №$it" } ?: "") + " · " + date(sh.start),
            "${clock(sh.start)}–${clock(end)} · ${hm(st.elapsedSec)} · ${sh.car} · " + if (sh.bought) "купленная" else "с комиссией",
        )
        drawText(rub(st.net), 48f, 270f, paint(if (st.net >= sh.goal) GOOD else INK, 96f, serif = true))
        drawText("чистыми" + if (st.preliminary) " · предварительно" else "", 52f, 312f, paint(DIM, 26f))
        metric(640f, 210f, "После удержаний", rub(st.income))
        metric(920f, 210f, "В час", st.perHour?.let { rub(it) } ?: "—")
        metric(640f, 300f, "Заказов", "${st.orders}")
        metric(920f, 300f, "Загрузка", st.loadPct?.let { pct1(it) } ?: "—")

        val goalFrac = st.net.toDouble() / sh.goal
        progress(48f, 376f, W - 96f, goalFrac, if (goalFrac >= 1) GOOD else GOLD)
        drawText("Цель ${rub(sh.goal)}: ${pct1(goalFrac * 100)}" + (sh.historicalBaseline?.let { " · норма ${rub(it)} по ${sh.histNormN} сменам" } ?: ""), 48f, 432f, paint(INK, 26f))

        drawText("Доход после удержаний с начала смены", 48f, 500f, paint(GOLD, 26f, bold = true))
        val mine = s.curve(sh, end - sh.start)
        val avg = s.avgCurve(sh, end - sh.start)
        lines(listOfNotNull(if (avg.isEmpty()) null else DIM to avg, GOLD to mine), RectF(150f, 530f, W - 48f, 760f))
        drawText("— эта смена", 150f, 830f, paint(GOLD, 22f))
        if (avg.isNotEmpty()) drawText("— среднее по ${s.peers(sh).size} сменам", 330f, 830f, paint(DIM, 22f))

        val h = s.hourly(sh, now)
        if (h.size >= 2) {
            drawText("По часам", 48f, 880f, paint(GOLD, 26f, bold = true))
            val top = h.maxOrNull() ?: 0L
            bars(h.indices.map { clock(sh.start + it * HOUR) }, h, RectF(48f, 900f, W - 48f, 1020f)) { _, v -> if (v == top && v > 0) GOOD else GOLD }
        }
        s.rank(sh)?.let { r -> drawText("Место среди ${r.of} смен: ${r.byNet}-е по чистой прибыли, ${r.byRate}-е по доходу в час", 48f, 1066f, paint(DIM, 22f)) }
    }

    /** Тепловая карта недели: ₽ после удержаний за час работы. */
    fun heat(s: State, now: Long): ByteArray = canvas(640) {
        header("Неделя по часам", "₽ после удержаний за час работы · смены, где известно время всех заказов")
        val cells = s.heat(now).map { it.perHour }
        val known = cells.filterNotNull(); val lo = known.minOrNull() ?: 0L; val hi = known.maxOrNull() ?: 0L
        val left = 110f; val top = 230f; val ch = 52f; val cw = (W - 48f - left) / 8
        BUCKETS.forEachIndexed { c, n -> drawText(n, left + cw * c + cw / 2, top - 16f, paint(DIM, 22f, align = Paint.Align.CENTER)) }
        listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEachIndexed { r, d ->
            val y = top + ch * r
            drawText(d, 48f, y + ch * 0.65f, paint(DIM, 24f))
            for (c in 0 until 8) {
                val v = cells[r * 8 + c]
                val f = if (v == null || hi == lo) 0.5f else (v - lo).toFloat() / (hi - lo)
                val col = if (v == null) FIELD else androidx.compose.ui.graphics.lerp(PANEL, GOOD, 0.15f + 0.85f * f)
                drawRect(left + cw * c + 3f, y + 3f, left + cw * (c + 1) - 3f, y + ch - 3f, fill(col))
                drawText(v?.let { "%,d".format((it + 50) / 100).replace(',', ' ') } ?: "—", left + cw * c + cw / 2, y + ch * 0.64f,
                    paint(if (v != null && f > 0.6f) BG else if (v == null) DIM else INK, 22f, align = Paint.Align.CENTER))
            }
        }
    }

    /** Неделя по дням против прошлой. */
    fun week(s: State, start: Long): ByteArray = canvas(700) {
        val w = s.week(start); val prev = s.week(start - 7 * DAY)
        header("Неделя ${date(start).substringBefore(',')} – ${date(start + 6 * DAY).substringBefore(',')}", "${w.shifts.size} смен · ${w.orders} заказов · цель закрыта в ${w.goalsHit}")
        drawText(rub(w.net), 48f, 270f, paint(INK, 84f, serif = true))
        drawText("чистыми за неделю", 52f, 310f, paint(DIM, 26f))
        metric(640f, 210f, "После удержаний", rub(w.income))
        metric(920f, 210f, "В час", w.perHour?.let { rub(it) } ?: "—")
        metric(640f, 300f, "Прошлая неделя", rub(prev.net), DIM)
        val days = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
        val r = RectF(48f, 380f, W - 48f, 640f)
        val max = (w.byDay + prev.byDay).filterNotNull().maxOrNull()?.coerceAtLeast(1L) ?: 1L
        val slot = r.width() / 7
        drawLine(r.left, r.bottom, r.right, r.bottom, stroke(LINE, 1.5f))
        for (d in 0..6) {
            val cx = r.left + slot * d + slot / 2
            drawText(days[d], cx, r.bottom + 32f, paint(DIM, 22f, align = Paint.Align.CENTER))
            prev.byDay[d]?.let { v -> val h = (r.height() - 30f) * v.coerceAtLeast(0L) / max; drawRect(cx - slot * 0.34f, r.bottom - h, cx - slot * 0.02f, r.bottom, fill(LINE)) }
            w.byDay[d]?.let { v ->
                val h = (r.height() - 30f) * v.coerceAtLeast(0L) / max
                drawRect(cx + slot * 0.02f, r.bottom - h, cx + slot * 0.34f, r.bottom, fill(GOLD))
                drawText("%,d".format((v + 50) / 100).replace(',', ' '), cx + slot * 0.18f, r.bottom - h - 8f, paint(INK, 20f, align = Paint.Align.CENTER))
            }
        }
        drawText("■ эта неделя", W - 420f, 370f, paint(GOLD, 22f))
        drawText("■ прошлая", W - 230f, 370f, paint(DIM, 22f))
    }
}
