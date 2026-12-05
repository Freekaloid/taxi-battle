package taxi.battle

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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

/**
 * Служба специальных возможностей для Яндекс Про. Яндекс Про прячет содержимое экранов от таких служб,
 * поэтому автопилот работает «глазами»: делает снимок экрана, распознаёт его тем же OCR, что и скриншоты,
 * и нажимает туда, где нашёл нужную надпись. Перед каждым нажатием проверяет, что экран тот, что ожидался;
 * если нет — останавливается и ничего больше не трогает.
 *
 * Кнопка поверх приложений: касание — автопилот (забрать последний завершённый заказ из истории),
 * долгое нажатие — записать структуру экрана в Telegram (диагностика), перетаскивание — передвинуть.
 */
class AutoService : AccessibilityService() {
    companion object {
        val running = MutableStateFlow(false)
        const val YP = "ru.yandex.taximeter"
    }

    private class Stop(msg: String) : Exception(msg)

    private val scope = MainScope()
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var button: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var subtitle: TextView? = null
    private var job: Job? = null
    private var shots = 0
    @Volatile private var lastPackage = ""

    override fun onServiceConnected() {
        Store.init(this)
        Telegram.start(this)
        running.value = true
        showButton()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val p = e.packageName?.toString() ?: return
        if (p != "com.android.systemui") lastPackage = p
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        running.value = false
        scope.cancel()
        button?.let { runCatching { wm().removeView(it) } }
        button = null
        super.onDestroy()
    }

    /** Приложение в активном окне — спрашиваем Android напрямую, а не по последнему событию. */
    private fun currentApp(): String? = runCatching {
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.let { ws -> (ws.firstOrNull { it.isActive } ?: ws.firstOrNull { it.isFocused } ?: ws.firstOrNull()) }
            ?.root?.packageName?.toString()
    }.getOrNull() ?: rootInActiveWindow?.packageName?.toString()

    private fun inYandexPro() = currentApp()?.startsWith(YP) ?: lastPackage.startsWith(YP)

    private fun wm() = getSystemService(WINDOW_SERVICE) as WindowManager
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(text: String, long: Boolean = false) = Toast.makeText(this, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    // ---------- Кнопка ----------

    /**
     * Плашка поверх Яндекс Про: тёмная, с золотой рамкой и стрелкой — «РАССЧИТАТЬ РАБСТВО · Считать заказ».
     * Стоит справа внизу над нижней панелью. Касание — автопилот, долгое нажатие — диагностика, перетаскивание — передвинуть.
     */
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
                addView(TextView(context).apply { text = "Считать заказ"; textSize = 12f; setTextColor(INK.toArgb()) }.also { subtitle = it })
            })
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var downAt = 0L
        v.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; startX = lp.x; startY = lp.y; moved = false; downAt = SystemClock.uptimeMillis(); true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (abs(dx) + abs(dy) > dp(10)) moved = true
                    // Привязка к правому нижнему углу: x и y считаются от правого и нижнего края.
                    if (moved) { lp.x = startX - dx.toInt(); lp.y = startY - dy.toInt(); wm().updateViewLayout(v, lp) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) { if (SystemClock.uptimeMillis() - downAt > 700) record() else autopilot() }
                    true
                }
                else -> false
            }
        }
        runCatching { wm().addView(v, lp); button = v; params = lp }.onFailure { toast("Не удалось показать кнопку: $it") }
    }

    /** Во время работы кнопка остаётся видна («Считаю…»), но пропускает касания сквозь себя — к Яндекс Про. */
    private fun busy(on: Boolean) {
        val v = button ?: return; val lp = params ?: return
        lp.flags = if (on) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        v.alpha = if (on) 0.55f else 1f
        subtitle?.text = if (on) "Считаю…" else "Считать заказ"
        runCatching { wm().updateViewLayout(v, lp) }
    }

    // ---------- Автопилот ----------

    private fun autopilot() {
        if (job?.isActive == true) return
        if (!inYandexPro()) { toast("Откройте Яндекс Про на главном экране и нажмите ещё раз (сейчас на экране: ${currentApp() ?: lastPackage.ifEmpty { "неизвестно" }})"); return }
        val shiftId = Store.state.value.active?.id ?: run { toast("Сначала начните смену в Рабстве Яндекса"); return }
        job = scope.launch {
            busy(true)
            try {
                // Общий предел: что бы ни случилось, через 60 секунд автопилот остановится и кнопка вернётся.
                withTimeoutOrNull(60_000) { pilot(shiftId); true } ?: toast("Автопилот остановлен: не уложился в 60 секунд", long = true)
            } catch (e: Stop) {
                toast("Автопилот остановлен: ${e.message}", long = true)
                // Что было распознано на последнем экране — в Telegram, чтобы разобраться без догадок.
                Telegram.sendFile("autopilot-${clock(System.currentTimeMillis()).replace(':', '-')}.txt", "Остановка: ${e.message}\n\n${Store.lastOcr.value}")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                toast("Автопилот: ошибка — $e", long = true)
            } finally {
                // Возврат на главный экран — всегда, даже после остановки или ошибки (но не если ушли из Яндекс Про).
                runCatching { withTimeoutOrNull(10_000) { goHome() } }
                busy(false)
            }
        }
    }

    private suspend fun pilot(shiftId: Long) {
        // 1. Главный экран: внизу должна быть панель «Заказы … Профиль». Иначе (идёт заказ, открыт другой экран) — стоп.
        var (lines, w, h) = look()
        val nav = navBar(lines, w, h) ?: throw Stop("не вижу нижнюю панель Яндекс Про — откройте главный экран")
        tap(nav.last().cx, nav.last().cy)                                   // «Профиль» — крайняя справа
        delay(1100)

        // 2. Профиль. «История заказов» — в середине меню. Если её не видно сразу: два быстрых движения в самое начало
        //    (Яндекс Про помнит прокрутку), три быстрых шага вниз без снимков, потом поиск с подсказкой направления.
        var item: OcrLine? = look().let { s -> lines = s.lines; w = s.w; h = s.h; historyItem(lines, h) }
        if (item == null) {
            repeat(2) { swipe(w * 0.5f, h * 0.25f, h * 0.85f, ms = 250); delay(120) }
            repeat(3) { swipe(w * 0.5f, h * 0.70f, h * 0.45f, ms = 300); delay(120) }
            for (i in 0 until 8) {
                delay(250)
                val s = look(); lines = s.lines; w = s.w; h = s.h
                item = historyItem(lines, h)
                if (item != null) break
                // Проскочили (видны «Гараж», «Заправки»…) — шаг назад, иначе — вниз.
                if (historyDirection(lines, h) < 0) swipe(w * 0.5f, h * 0.45f, h * 0.65f, ms = 350)
                else swipe(w * 0.5f, h * 0.70f, h * 0.45f, ms = 350)
            }
        }
        val hist = steady(item ?: throw Stop("не нашёл «Историю заказов» в профиле")) { historyItem(it.lines, it.h) }
        tap(hist.cx, hist.cy)
        delay(1800)

        // 3. История: самый верхний «Завершён».
        val list = look()
        if (!looksLikeHistory(list.lines, list.w)) throw Stop("не похоже на историю заказов")
        val done = steady(firstCompleted(list.lines, list.w, list.h) ?: throw Stop("в истории не видно завершённых заказов")) { firstCompleted(it.lines, it.w, it.h) }
        tap(list.w * 0.5f, done.cy.toFloat())
        delay(2000)

        // 4. Карточка. Пока «Расчёт стоимости» свёрнут, снимаем его пятью суммами (это проверено контрольной суммой).
        //    После этого раскрываем все свёрнутые блоки сверху вниз и собираем всё, что видно: суммы, проценты, спрос, баллы.
        //    Как только раскрыто время поездки и виден пробег — заканчиваем: ниже нужного нет.
        var time: String? = null; var cost: Parsed? = null; var details: Parsed? = null; var tips = 0L
        var scan = CardScan()
        var column = emptyList<Long>()                 // столбец сумм, склеенный из окончательных снимков
        var stages: Timeline? = null                   // раскрытая «Длительность поездки»
        val text = LinkedHashSet<String>()
        val opened = HashSet<String>()
        var prev = ""
        var beforeTap: List<String>? = null
        var pastMeters = false
        for (i in 0 until 30) {
            val s = look(leftHalf = true)                                       // карточка — левая половина, справа карта: читаем только её
            val left = s.lines.sortedBy { it.cy }
            // Защита: если прошлое нажатие увело с карточки (попали не в стрелку раскрытия), вернуться назад.
            val was = beforeTap
            beforeTap = null
            if (was != null && was.count { t -> left.any { it.text == t } } < maxOf(2, was.size / 6)) { performGlobalAction(GLOBAL_ACTION_BACK); delay(700); continue }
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
                details = Parsed(null, if (o == null) d else o.copy(tariff = o.tariff ?: d.tariff, meters = o.meters ?: d.meters, durationSec = o.durationSec ?: d.durationSec, payment = o.payment ?: d.payment))
            }
            // Баллы: лояльность — строка выше «Расчёта стоимости» (у «Ваш доход»); узнаём по месту, подпись OCR читает ненадёжно.
            // Баллы приоритета (ниже, в «Деталях заказа») не учитываем.
            val sc = scanCard(left, s.h)
            scan += sc.copy(priority = null, loyalty = if (costBefore == null) sc.priority ?: sc.loyalty else null)
            if (stages == null) stages = timeline(left, s.w)
            left.forEach { text += it.text }
            // Раскрываем только после того, как сумма снята: раскрытый расчёт уже не сходится пятью числами подряд.
            val collapsed = collapsedRows(left, s.w, s.h)
            if (cost != null) {
                // Все видимые свёрнутые блоки за один заход, снизу вверх: раскрытие нижнего не сдвигает верхние.
                val rows = collapsed.filter { rowKey(it, left) !in opened }.sortedByDescending { it.cy }
                if (rows.isNotEmpty()) {
                    beforeTap = left.map { it.text }
                    for (row in rows) { opened += rowKey(row, left); tap(row.cx, row.cy); delay(120) }
                    delay(500)                                                    // дать блокам развернуться: иначе на снимок попадёт середина анимации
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
            val sig = left.joinToString("|") { it.text }
            if (sig == prev) break                                              // дальше не листается — низ карточки
            prev = sig
            // Карточка — шторка снизу, над ней карта: палец ставим низко, в саму шторку, иначе двигается карта.
            // Пока свёрнутый расчёт виден не целиком — шаг маленький, чтобы все пять сумм попали на один снимок; иначе крупный.
            val small = cost == null && collapsed.isNotEmpty()
            swipe(s.w * 0.25f, s.h * 0.86f, s.h * (if (small) 0.68f else 0.50f), ms = if (small) 300 else 380)
            delay(180)
        }
        val raw = text.joinToString("\n")

        // 5. Сохранить. Возврат на главный экран делает autopilot() в любом случае.
        if (cost == null) throw Stop("не разобрал «Расчёт стоимости» — суммы не сошлись ни на одном снимке")
        if (details == null) throw Stop("не нашёл «Детали заказа»")
        save(shiftId, cost, details, tips, time, scan, raw, column, stages)
    }

    /**
     * Назад до главного экрана Яндекс Про: «назад», пока не появится нижняя панель, затем вкладка «Заказы».
     * Не больше 4 шагов; если на экране уже не Яндекс Про — ничего не делает.
     */
    private suspend fun goHome() {
        repeat(4) {
            if (!inYandexPro()) return
            val s = look()
            val nav = navBar(s.lines, s.w, s.h)
            if (nav != null) { tap(nav.first().cx, nav.first().cy); return }
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(500)
        }
    }

    /**
     * Те же шаги, что у скриншотов: сумма, потом детали. Затем время из карточки и детали из раскрытых блоков.
     * Если заказ уже был записан (скриншотами или прошлым запуском) — только дополняет его деталями.
     */
    private fun save(activeId: Long, cost: Parsed, details: Parsed, tipsFound: Long, time: String?, scan: CardScan, raw: String, column: List<Long>, stages: Timeline?) {
        val now = System.currentTimeMillis()
        val ts = stages?.epochs(now)
        // Заказ идёт в ту смену, во время которой он выполнен (по «Выполнено» из карточки), а не обязательно в текущую.
        val shiftId = ts?.get("done")?.let { done ->
            Store.state.value.shifts.lastOrNull { done >= it.start - 15 * 60_000 && done <= (it.end ?: now) + 5 * 60_000 }?.id
                ?: run { toast("Заказ выполнен ${date(done)} в ${clock(done)} — в это время смены не было, не записан", long = true); return }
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
            modeFee = x.modeFee ?: modeFee, vat = x.vat ?: vat, loyaltyPts = x.loyaltyPts ?: loyaltyPts, card = raw,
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
            else toast("Заказ не собрался — проверьте вкладку «Заказы»", long = true)
            return
        }
        // Время из карточки — начало заказа; конец ≈ начало + поездка. Точнее, чем момент нажатия кнопки.
        val start = time?.let { timeOf(it, now) }
        val o = (if (start != null && o0.durationSec != null) o0.copy(endAt = start + o0.durationSec * 1000L, timeSource = TimeSource.CARD) else o0).enrich()
        Store.saveOrder(o)
        val s = Store.state.value
        val shift = s.shifts.firstOrNull { it.id == shiftId } ?: return
        val st = s.stats(shift, now)
        toast("Заказ ${st.orders}: ${rub(o.payout)} · чистыми ${rub(st.net)} · $found", long = true)
        if (o.endAt != null) Telegram.send(s.orderReport(shift, o, now, before))
    }

    /** Ключ строки для «уже раскрывали»: подпись на той же высоте + сумма. Координаты меняются при прокрутке, ключ — нет. */
    private fun rowKey(row: OcrLine, left: List<OcrLine>) =
        left.filter { it.cx < row.cx && abs(it.cy - row.cy) < 30 }.joinToString(" ") { it.norm } + "|" + row.text.filter { it.isDigit() }

    // ---------- Глаза и руки ----------

    private data class Look(val lines: List<OcrLine>, val w: Int, val h: Int)

    /** Снимок экрана и распознавание. Заодно проверяет, что мы всё ещё в Яндекс Про. */
    /** [leftHalf] — распознавать только левую половину (карточка заказа): вдвое быстрее. Координаты остаются экранными. */
    private suspend fun look(leftHalf: Boolean = false): Look {
        if (!inYandexPro()) throw Stop("на экране уже не Яндекс Про (${currentApp()})")
        val b = screenshot() ?: throw Stop("не удалось сделать снимок экрана")
        val part = if (leftHalf) Bitmap.createBitmap(b, 0, 0, b.width / 2, b.height) else b
        try {
            // Наша кнопка видна на снимке («Считать заказ» — тоже «заказ»): всё, что в её области, отбрасываем.
            val own = button?.takeIf { it.isShown }?.let { v -> IntArray(2).also { v.getLocationOnScreen(it) }.let { Rect(it[0] - 8, it[1] - 8, it[0] + v.width + 8, it[1] + v.height + 8) } }
            val lines = ocr(part).filter { own == null || !own.contains(it.cx, it.cy) }
            Store.lastOcr.value = "автопилот ${clock(System.currentTimeMillis())}, экран ${b.width}×${b.height}\n" +
                lines.sortedBy { it.cy }.joinToString("\n") { "${it.text}   [${it.cx},${it.cy}]" }
            return Look(lines, b.width, b.height)
        } finally { if (part !== b) part.recycle(); b.recycle() }
    }

    /** Снимок экрана; Android не даёт снимать чаще ~3 раз в секунду — при отказе одна повторная попытка. */
    private suspend fun screenshot(): Bitmap? {
        delay(150)
        return shot() ?: run { delay(400); shot() }
    }

    private suspend fun shot(): Bitmap? = withTimeoutOrNull(3_000) {
        suspendCancellableCoroutine { c ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hb = r.hardwareBuffer
                    val bmp = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    hb.close()
                    c.resume(bmp)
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

    private suspend fun tap(x: Number, y: Number) = gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 60)

    /**
     * Провести пальцем от y=[from] до y=[to]. [slow] — медленно, без разгона: список останавливается сразу,
     * а не едет по инерции (первое касание по едущему списку его только останавливает, нажатие теряется).
     */
    private suspend fun swipe(x: Float, from: Float, to: Float, slow: Boolean = false, ms: Long = if (slow) 1100 else 350) =
        gesture(Path().apply { moveTo(x, from); lineTo(x, to) }, ms)

    /** Ждёт, пока найденная строка перестанет двигаться (два снимка подряд на одном месте), и возвращает её. */
    private suspend fun steady(first: OcrLine, find: (Look) -> OcrLine?): OcrLine {
        var cur = first
        repeat(4) {
            delay(250)
            val next = find(look()) ?: return cur
            if (abs(next.cy - cur.cy) <= 12) return next
            cur = next
        }
        return cur
    }

    private suspend fun gesture(p: Path, ms: Long): Boolean {
        if (!inYandexPro()) throw Stop("на экране уже не Яндекс Про (${currentApp()})")
        return withTimeoutOrNull(ms + 3_000) { suspendCancellableCoroutine { c ->
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) = c.resume(true)
                override fun onCancelled(d: GestureDescription?) = c.resume(false)
            }, null)
            if (!ok) c.resume(false)
        } } ?: false
    }

    // ---------- Диагностика (долгое нажатие) ----------

    private fun record() {
        val roots = runCatching { windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root } }
            .getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow) }
        shots++
        val text = buildString {
            appendLine("# Рабство Яндекса · структура экрана №$shots · ${dateIso(System.currentTimeMillis())} · последнее окно: $lastPackage")
            for (r in roots) { appendLine("## окно ${r.packageName}"); dump(r, 0, this) }
            appendLine("## последнее распознавание")
            appendLine(Store.lastOcr.value)
        }
        Telegram.sendFile("screen-$shots.txt", text)
        toast("Экран №$shots записан и отправлен в Telegram")
    }

    private fun dump(n: AccessibilityNodeInfo, depth: Int, out: StringBuilder) {
        if (depth > 80) return
        val b = Rect().also { n.getBoundsInScreen(it) }
        out.append("  ".repeat(depth)).append(n.className?.toString()?.substringAfterLast('.') ?: "?")
        n.viewIdResourceName?.let { out.append(" id=").append(it.substringAfter(":id/")) }
        n.text?.takeIf { it.isNotBlank() }?.let { out.append(" text=\"").append(it.toString().replace("\n", "⏎")).append('"') }
        out.append(" [${b.left},${b.top}][${b.right},${b.bottom}]")
        if (n.isClickable) out.append(" click")
        if (n.isScrollable) out.append(" scroll")
        out.append('\n')
        for (i in 0 until n.childCount) n.getChild(i)?.let { dump(it, depth + 1, out) }
    }
}
