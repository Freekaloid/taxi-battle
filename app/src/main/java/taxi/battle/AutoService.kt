package taxi.battle

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

/** Сбор по явному нажатию. Все жесты проходят через act. */
class AutoService : AccessibilityService() {
    companion object {
        val running = MutableStateFlow(false)
        const val YP = "ru.yandex.taximeter"
    }

    private val scope = MainScope()
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var button: View? = null
    private var subtitle: TextView? = null
    private var job: Job? = null
    private val run = PilotRun()
    private var shiftId: Long? = null
    private var windowId = -1
    private var revision = 0L

    override fun onServiceConnected() {
        if (Build.VERSION.SDK_INT < 30) {
            toast(PilotStop.API.reason, true)
            disableSelf()
            return
        }
        Store.init(this)
        Telegram.start(this)
        running.value = true
        showButton()
    }

    private fun stop(code: PilotStop) {
        run.end()
        job?.cancel()
        result(code)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (job?.isActive != true || e == null) return
        revision++
        if (e.packageName?.toString() == YP && e.text.any { PilotFrame.dangerous(it.toString()) }) {
            stop(PilotStop.WORK)
            return
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            activeWindow()?.id != windowId) stop(PilotStop.WINDOW)
    }

    override fun onInterrupt() { if (job?.isActive == true) stop(PilotStop.SERVICE) }

    override fun onDestroy() {
        running.value = false
        scope.cancel()
        button?.let { runCatching { wm().removeView(it) } }
        button = null
        super.onDestroy()
    }

    private fun activeWindow() = runCatching {
        val visible = windows
        val active = visible.singleOrNull { it.isActive && it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        active?.takeUnless { app ->
            visible.any { it.layer > app.layer && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                Rect().also(it::getBoundsInScreen).let { rect -> rect.height() > dp(80) } }
        }
    }.getOrNull()

    private fun checkContext() {
        val window = activeWindow()
        run.check(SystemClock.elapsedRealtime(), Build.VERSION.SDK_INT, running.value,
            shiftId != null && shiftId == Store.state.value.active?.id, window?.root?.packageName?.toString())
        if (window?.id != windowId) halt(PilotStop.WINDOW)
    }

    private fun wm() = getSystemService(WINDOW_SERVICE) as WindowManager
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(text: String, long: Boolean = false) = Toast.makeText(this, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    // ---------- Кнопка ----------

    private fun showButton() {
        if (button != null) return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM or Gravity.END; x = dp(40); y = dp(120) }
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(20), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(PANEL.toArgb()); setStroke(dp(2), GOLD.toArgb()) }
            addView(TextView(context).apply { text = "→"; textSize = 26f; setTextColor(GOLD.toArgb()); setPadding(0, 0, dp(12), 0) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply { text = "РАССЧИТАТЬ РАБСТВО"; textSize = 14f; setTextColor(GOLD.toArgb()); setTypeface(typeface, android.graphics.Typeface.BOLD); letterSpacing = 0.04f })
                addView(TextView(context).apply { text = "Готов"; textSize = 12f; setTextColor(INK.toArgb()) }.also { subtitle = it })
            })
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var stoppedOnDown = false
        v.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; startX = lp.x; startY = lp.y; moved = false; stoppedOnDown = job?.isActive == true; if (stoppedOnDown) stop(PilotStop.USER); true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (abs(dx) + abs(dy) > dp(10)) moved = true
                    // Привязка к правому нижнему углу: x и y считаются от правого и нижнего края.
                    if (moved) { lp.x = startX - dx.toInt(); lp.y = startY - dy.toInt(); wm().updateViewLayout(v, lp) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && !stoppedOnDown && ev.eventTime - ev.downTime < android.view.ViewConfiguration.getLongPressTimeout()) autopilot()
                    true
                }
                else -> false
            }
        }
        runCatching { wm().addView(v, lp); button = v }.onFailure { toast("Не удалось показать кнопку: $it") }
    }

    private fun result(code: PilotStop) {
        getSharedPreferences("pilot_status", MODE_PRIVATE).edit().putString("last", code.name).apply()
        subtitle?.text = when (code) {
            PilotStop.DONE -> "Успешно завершено"
            PilotStop.ERROR -> "Ошибка"
            else -> "Остановлено"
        }
        toast(code.reason)
    }

    private fun autopilot() {
        if (job?.isCompleted == false || !run.begin(SystemClock.elapsedRealtime())) return
        shiftId = Store.state.value.active?.id
        windowId = activeWindow()?.id ?: -1
        subtitle?.text = "Сбор · нажмите для остановки"
        job = scope.launch {
            try {
                checkContext()
                withTimeoutOrNull(60_000) { pilot(shiftId!!); true } ?: halt(PilotStop.TIME)
                result(PilotStop.DONE)
            } catch (e: Halt) {
                result(e.causeCode)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                result(PilotStop.ERROR)
            } finally { run.end() }
        }
    }

    private suspend fun pilot(shiftId: Long) {
        var frame = look()
        frame = act(frame, PilotScreen.HOME, PilotScreen.PROFILE) { it.label("Профиль") }
        frame = act(frame, PilotScreen.PROFILE, PilotScreen.HISTORY) { it.label("История заказов") }
        frame = act(frame, PilotScreen.HISTORY, PilotScreen.CARD) { it.completed() }
        var time: String? = null; var cost: Parsed? = null; var details: Parsed? = null; var tips = 0L
        var scan = CardScan()
        var column = emptyList<Long>()                 // столбец сумм, склеенный из окончательных снимков
        var stages: Timeline? = null                   // раскрытая «Длительность поездки»
        val opened = HashSet<String>()
        var scrolls = 0
        var pastMeters = false
        while (true) {
            val s = frame
            val left = s.left
            val costBefore = cost
            if (time == null && cost == null) time = cardTime(left)
            val p = parse(left.map { it.text })
            // Свёрнутый расчёт по порядку строк; «Итого» больше расчётного — разница это чаевые.
            // Запасной вариант — пять сошедшихся сумм. «Последние пять как есть» не берём: даёт сдвиг, если «Итого» обрезано краем.
            if (cost == null) {
                val cc = collapsedCost(left, s.w, s.h)
                if (cc != null) { cost = Parsed(cc.first, null); tips = cc.second }
                else if (p.cost != null && p.cost.checked) cost = Parsed(p.cost, null)
            }
            // Детали собираются по частям: номер и тариф выше, пробег — под временем поездки.
            val d = p.details
            if (d != null) {
                val o = details?.details
                if (o != null && o.number != d.number) halt(PilotStop.MOVED)
                details = Parsed(null, if (o == null) d else o.copy(tariff = o.tariff ?: d.tariff, meters = o.meters ?: d.meters, durationSec = o.durationSec ?: d.durationSec, payment = o.payment ?: d.payment))
            }
            // Баллы: лояльность — строка выше «Расчёта стоимости» (у «Ваш доход»); узнаём по месту, подпись OCR читает ненадёжно.
            // Баллы приоритета (ниже, в «Деталях заказа») не учитываем.
            val sc = scanCard(left, s.h)
            scan += sc.copy(priority = null, loyalty = if (costBefore == null) sc.priority ?: sc.loyalty else null)
            if (stages == null) stages = timeline(left, s.w)
            // Раскрываем только после того, как сумма снята: раскрытый расчёт уже не сходится пятью числами подряд.
            val collapsed = collapsedRows(left, s.w, s.h)
            if (cost != null) {
                val row = collapsed.lastOrNull { rowKey(it, left) !in opened }
                if (row != null) {
                    if (opened.size >= 12) halt(PilotStop.LIMIT)
                    val key = rowKey(row, left)
                    opened += key
                    frame = act(frame, PilotScreen.CARD, PilotScreen.CARD) { f ->
                        collapsedRows(f.left, f.w, f.h).singleOrNull { rowKey(it, f.left) == key }
                    }
                    continue
                }
            }
            // На этом снимке свёрнутого больше нет — его содержимое окончательное, добавляем столбец сумм.
            column = stitch(column, amountColumn(left, s.w))
            // Способ оплаты — строка под пробегом; латинские двойники «Наличных» не ловятся, поэтому ещё и по похожести.
            val dd = details?.details
            val pay = if (dd != null && dd.payment == null) paymentIn(left) else null
            if (dd != null && pay != null) details = Parsed(null, dd.copy(payment = pay))
            // Время поездки раскрыто, пробег и оплата видны — ниже в карточке ничего нужного нет, возвращаемся.
            // Если оплату не узнали, после пробега листаем ещё один раз и всё равно заканчиваем.
            if (cost != null && stages != null && details?.details?.meters != null) {
                if (details?.details?.payment != null || pastMeters) break
                pastMeters = true
            }
            if (++scrolls > 8) halt(PilotStop.LIMIT)
            frame = act(frame, PilotScreen.CARD, PilotScreen.CARD, scroll = true) { it.cardAnchor() }
        }
        checkContext()
        save(shiftId, cost ?: halt(PilotStop.READ), details ?: halt(PilotStop.READ), tips, time, scan, column, stages)
    }

    /**
     * Те же шаги, что у скриншотов: сумма, потом детали. Затем время из карточки и детали из раскрытых блоков.
     * Если заказ уже был записан (скриншотами или прошлым запуском) — только дополняет его деталями.
     */
    private fun save(activeId: Long, cost: Parsed, details: Parsed, tipsFound: Long, time: String?, scan: CardScan, column: List<Long>, stages: Timeline?) {
        val now = System.currentTimeMillis()
        val ts = stages?.epochs(now)
        // Заказ идёт в ту смену, во время которой он выполнен (по «Выполнено» из карточки), а не обязательно в текущую.
        val shiftId = ts?.get("done")?.let { done ->
            Store.state.value.shifts.lastOrNull { done >= it.start - 15 * 60_000 && done <= (it.end ?: now) + 5 * 60_000 }?.id
                ?: halt(PilotStop.SHIFT)
        } ?: activeId
        var before: ShiftStats? = null
        var done: Order? = null
        Store.mutate { st ->
            before = st.shifts.firstOrNull { it.id == shiftId }?.let { st.stats(it, now) }
            val a = st.ingest(shiftId, cost, now, Store::newId).state
            a.ingest(shiftId, details, now + 1, Store::newId).also { done = it.completed }.state
        }
        val c = cost.cost!!
        // Главное — шаблон: суммы на своих местах. Арифметика по процентам — запасной вариант и источник ставки «без уровня».
        val a = cardExtra(c.fare, c.service, c.park, scan)
        val b = cardBreakdown(column, c.copy(total = c.total + tipsFound))         // в раскрытом виде «Итого» — с чаевыми
        val x = CardExtra(
            // Спрос: найденная сумма важнее «спроса не было» — из двух способов берём больший.
            surge = listOfNotNull(b?.surge, a.surge).maxOrNull(), commissionPct = a.commissionPct ?: b?.commissionPct, commissionBasePct = a.commissionBasePct,
            commission = b?.commission ?: a.commission, modeFee = b?.modeFee ?: a.modeFee, vat = b?.vat ?: a.vat,
            loyaltyPts = a.loyaltyPts,
        )
        fun Order.enrich() = copy(
            surge = x.surge ?: surge, commissionPct = x.commissionPct ?: commissionPct, commissionBasePct = x.commissionBasePct ?: commissionBasePct,
            modeFee = x.modeFee ?: modeFee, vat = x.vat ?: vat, loyaltyPts = x.loyaltyPts ?: loyaltyPts,
            card = card ?: "Карточка распознана без сохранения текста экрана",
            tips = if (tipsFound > 0) tipsFound else this.tips,
        ).let { o ->
            // Этапы из карточки — самое точное время заказа: «Выполнено» становится временем завершения.
            if (ts == null) o else o.copy(
                createdAt = ts["created"], arrivedAt = ts["arrived"], pickedAt = ts["picked"], etaAt = ts["eta"],
                endAt = ts["done"], timeSource = TimeSource.CARD,
                durationSec = o.durationSec ?: ts["picked"]?.let { p -> ts["done"]?.let { d -> ((d - p) / 1000).toInt() } },
            )
        }
        val found = listOfNotNull(tipsFound.takeIf { it > 0 }?.let { "чаевые ${rub(it)}" }, x.surge?.let { "спрос ${rub(it)}" }, x.commissionPct?.let { "комиссия ${pct(it)}" }, x.modeFee?.let { "режим ${rub(it)}" }, x.vat?.let { "НДС ${rub(it)}" },
            ts?.let { t -> t["arrived"]?.let { a -> t["created"]?.let { c -> "подача ${hm((a - c) / 1000)}" } } })
            .joinToString(", ").ifEmpty { "деталей не найдено" }
        val o0 = done ?: run {
            val known = Store.state.value.orders.firstOrNull { it.number != null && it.number == details.details?.number }
            if (known != null) {
                // Расчёт снят с сошедшейся контрольной суммой — он точнее старой записи: суммы и смена исправляются.
                // Заказ, исправленный вручную, не трогаем — только дополняем деталями.
                val fixed = if (known.edited) known else known.copy(
                    shiftId = shiftId, fare = c.fare, service = c.service, park = c.park, other = c.other, payout = c.total, checked = true, repaired = c.repaired,
                )
                Store.saveOrder(fixed.enrich())
                toast("Заказ уже был записан — " + (if (known.edited) "дополнен" else "исправлен и дополнен") + ": $found", long = true)
            }
            else halt(PilotStop.READ)
            return
        }
        // Время из карточки — начало заказа; конец ≈ начало + поездка. Точнее, чем момент нажатия кнопки.
        val start = time?.let { timeOf(it, now) }
        val o = (if (start != null && o0.durationSec != null) o0.copy(endAt = start + o0.durationSec * 1000L, timeSource = TimeSource.CARD) else o0).enrich()
        Store.saveOrder(o)
        val s = Store.state.value
        val shift = s.shifts.firstOrNull { it.id == shiftId } ?: halt(PilotStop.SHIFT)
        val st = s.stats(shift, now)
        toast("Заказ ${st.orders}: ${rub(o.payout)} · чистыми ${rub(st.net)} · $found", long = true)
        if (o.endAt != null) Telegram.send(s.orderReport(shift, o, now, before))
    }

    /** Ключ строки для «уже раскрывали»: подпись на той же высоте + сумма. Координаты меняются при прокрутке, ключ — нет. */
    private fun rowKey(row: OcrLine, left: List<OcrLine>) =
        left.filter { it.cx < row.cx && abs(it.cy - row.cy) < 30 }.joinToString(" ") { it.norm } + "|" + row.text.filter { it.isDigit() }

    // ---------- Глаза и руки ----------

    private suspend fun look(): PilotFrame {
        checkContext()
        val version = revision
        val started = SystemClock.elapsedRealtime()
        val b = screenshot() ?: halt(PilotStop.READ)
        try {
            checkContext()
            val own = button?.let { v ->
                val xy = IntArray(2)
                v.getLocationOnScreen(xy)
                Rect(xy[0], xy[1], xy[0]+v.width, xy[1]+v.height)
            }
            val lines = ocr(b).filter { own?.contains(it.cx, it.cy) != true }
            checkContext()
            if (version != revision || SystemClock.elapsedRealtime() - started > 2000) halt(PilotStop.MOVED)
            return PilotFrame(lines, b.width, b.height)
        } finally { b.recycle() }
    }

    /** Снимок экрана; Android не даёт снимать чаще ~3 раз в секунду — при отказе одна повторная попытка. */
    private suspend fun screenshot(): Bitmap? {
        delay(150)
        return shot() ?: run { delay(400); shot() }
    }

    private suspend fun shot(): Bitmap? = withTimeoutOrNull(3_000) {
        if (Build.VERSION.SDK_INT < 30) halt(PilotStop.API)
        checkContext()
        suspendCancellableCoroutine { c ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val bmp = r.hardwareBuffer.use { hb ->
                        if (c.isActive) Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) else null
                    }
                    if (c.isActive) c.resume(bmp) else bmp?.recycle()
                }
                override fun onFailure(code: Int) = c.resume(null)
            })
        }
    }

    private suspend fun ocr(b: Bitmap): List<OcrLine> = withTimeoutOrNull(6_000) { ocrRaw(b) } ?: emptyList()

    private suspend fun ocrRaw(b: Bitmap): List<OcrLine> = suspendCancellableCoroutine { c ->
        recognizer.process(InputImage.fromBitmap(b, 0))
            .addOnSuccessListener { t ->
                c.resume(t.textBlocks.flatMap { it.lines }.mapNotNull { l -> l.boundingBox?.let { OcrLine(l.text, it.left, it.top, it.right, it.bottom) } })
            }
            .addOnFailureListener { c.resume(emptyList()) }
    }

    private suspend fun act(before: PilotFrame, from: PilotScreen, to: PilotScreen,
                            scroll: Boolean = false, target: (PilotFrame) -> OcrLine?): PilotFrame {
        val fresh = look()
        val row = before.verifiedTarget(fresh, from, target)
        val x = row.cx.toFloat()
        val y = row.cy.toFloat()
        val end = if (scroll) y - fresh.h * 0.18f else y
        if (end < fresh.h * 0.08f || x !in 0f..fresh.w.toFloat() || y >= fresh.h) halt(PilotStop.SCREEN)
        val corridor = Rect(row.cx, end.toInt(), row.cx + 1, row.cy + 1)
        val active = activeWindow() ?: halt(PilotStop.WINDOW)
        if (windows.any { w -> w.layer > active.layer &&
                Rect.intersects(corridor, Rect().also(w::getBoundsInScreen)) }) halt(PilotStop.WINDOW)
        val path = Path().apply { moveTo(x, y); if (scroll) lineTo(x, end) }
        checkContext()
        if (!gesture(path, if (scroll) 300 else 60)) halt(PilotStop.MOVED)
        delay(400)
        val after = look()
        after.requireScreen(to)
        if (after == fresh) halt(PilotStop.STALLED)
        return after
    }

    private suspend fun gesture(p: Path, ms: Long): Boolean {
        checkContext()
        return withTimeoutOrNull(ms + 3_000) { suspendCancellableCoroutine { c ->
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) = c.resume(true)
                override fun onCancelled(d: GestureDescription?) = c.resume(false)
            }, null)
            if (!ok) c.resume(false)
        } } ?: false
    }

}
