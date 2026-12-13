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
        internal val working = MutableStateFlow(false)
        internal fun loadMode(ctx: android.content.Context) {
            working.value = ctx.getSharedPreferences("pilot_mode", MODE_PRIVATE).getBoolean("working", false)
        }
        internal fun setMode(ctx: android.content.Context, enabled: Boolean) {
            ctx.getSharedPreferences("pilot_mode", MODE_PRIVATE).edit().putBoolean("working", enabled).apply()
            working.value = enabled
            lastResult.value = null
        }
        internal fun confirmDate(candidate: PilotAssessment, date: java.time.LocalDate) {
            if (!working.value || lastResult.value != PilotStop.DATE || preview.value !== candidate) return
            lastResult.value = runCatching { Store.saveCollected(candidate,System.currentTimeMillis(),date) }.getOrDefault(PilotStop.ERROR)
        }
        internal val preview = MutableStateFlow<PilotAssessment?>(null)
        internal val lastResult = MutableStateFlow<PilotStop?>(null)
        val running = MutableStateFlow(false)
        const val YP = "ru.yandex.taximeter"
        /** Насколько пикселей может разойтись центр строки между двумя чтениями экрана, чтобы считаться неподвижной. Подбирается на устройстве. */
        private const val STILL = 12
    }

    private val scope = MainScope()
    private val client = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val recognizer by client
    private val measuredSizes = mutableMapOf<ButtonState, ButtonSize>()
    private var buttonState = ButtonState.READY
    private val russian = RussianLabels()
    private var button: View? = null
    private var subtitle: TextView? = null
    private var job: Job? = null
    private val run = PilotRun()
    private var datePrompt: android.app.AlertDialog? = null
    private var resetLabel: Job? = null
    private var committed = false
    private var workingAtStart = false
    private var titleView: TextView? = null
    private var shiftId: Long? = null
    private var windowId = -1
    private var revision = 0L

    private var trace: PilotTrace? = null
    private var phase = Phase.START
    private var targetType = Target.PROFILE
    private var expected = PilotScreen.HOME
    private var buttonWindowId: Int? = null
    private var awaitingLabelLayout = false
    private var overlayBefore: Bounds? = null
    private fun now() = SystemClock.elapsedRealtime()
    private fun event(code: TraceCode) = TraceEvent(code, now(), phase, targetType, expected)
    private fun bounds(v: View): Bounds {
        val xy = IntArray(2)
        v.getLocationOnScreen(xy)
        return Bounds(xy[0], xy[1], xy[0]+v.width, xy[1]+v.height)
    }
    private fun conflict(code: TraceCode): Nothing {
        trace?.add(event(code))
        halt(PilotStop.MOVED)
    }

    override fun onServiceConnected() {
        if (Build.VERSION.SDK_INT < 30) {
            toast(PilotStop.API.reason, true)
            disableSelf()
            return
        }
        Store.init(this)
        Telegram.start(this)
        loadMode(this)
        running.value = true
        showButton()
        syncButtonVisibility()
        scope.launch { working.collect { if (!it) datePrompt?.dismiss(); titleView?.text = if(it) "СБОР" else "ТЕСТОВЫЙ · СБОР" } }
    }

    private fun stop(code: PilotStop) {
        run.end()
        job?.cancel()
        result(code)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null) return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val foreground = rootInActiveWindow
            val activePackage = foreground?.packageName?.toString()
            @Suppress("DEPRECATION")
            foreground?.recycle()
            if (activePackage != null && activePackage != YP && activePackage != packageName) datePrompt?.dismiss()
            if (activePackage != null) button?.visibility =
                if (activePackage == YP) android.view.View.VISIBLE else android.view.View.GONE
        }
        if (datePrompt != null && e.packageName?.toString() == YP && e.text.any { PilotFrame.dangerous(it.toString()) }) datePrompt?.dismiss()
        if (job?.isActive != true) return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && e.packageName?.toString() == YP &&
            e.text.any { PilotFrame.dangerous(it.toString()) }) { stop(PilotStop.WORK); return }
        revision++
        val source = sourceOf(e.packageName, packageName)
        trace?.add(event(TraceCode.ACCESSIBILITY).copy(source = source,
            ownOverlay = overlayMatch(e.windowId, buttonWindowId),
            eventType = e.eventType, eventUptime = e.eventTime, revision = revision))
        if (activeWindow()?.id != windowId) stop(PilotStop.WINDOW)
    }

    override fun onInterrupt() { datePrompt?.dismiss(); if (job?.isActive == true) stop(PilotStop.SERVICE) }

    override fun onDestroy() {
        datePrompt?.dismiss()
        running.value = false
        scope.cancel()
        if (client.isInitialized()) recognizer.close()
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
            shiftId == Store.state.value.active?.id, window?.root?.packageName?.toString())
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
                addView(TextView(context).apply { titleView = this; text = if (working.value) "СБОР" else "ТЕСТОВЫЙ · СБОР"; textSize = 14f; setTextColor(GOLD.toArgb()); setTypeface(typeface, android.graphics.Typeface.BOLD); letterSpacing = 0.04f })
                addView(TextView(context).apply { text = "Готов"; textSize = 12f; setTextColor(INK.toArgb()) }.also { subtitle = it })
            })
        }
        val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        titleView?.text = "ТЕСТОВЫЙ · СБОР"
        subtitle?.setSingleLine(true)
        val size = fixedButtonSize { state ->
            subtitle?.text = if(state == ButtonState.SAVED) "Сохранено · 999 999,99 ₽" else state.label
            v.measure(natural, natural)
            ButtonSize(v.measuredWidth, v.measuredHeight)
        }
        lp.width = size.width
        lp.height = size.height
        val widthSpec = View.MeasureSpec.makeMeasureSpec(size.width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(size.height, View.MeasureSpec.EXACTLY)
        for (state in ButtonState.entries) {
            subtitle?.text = state.label
            v.measure(widthSpec, heightSpec)
            measuredSizes[state] = ButtonSize(v.measuredWidth, v.measuredHeight)
        }
        titleView?.text = if(working.value) "СБОР" else "ТЕСТОВЫЙ · СБОР"
        subtitle?.text = ButtonState.READY.label
        v.viewTreeObserver.addOnGlobalLayoutListener {
            val previous = overlayBefore
            if (previous != null) {
                val current = bounds(v)
                if (awaitingLabelLayout || current != previous) {
                    trace?.add(event(TraceCode.OVERLAY_LAYOUT).copy(bounds = current, delta = current - previous))
                    overlayBefore = current
                    awaitingLabelLayout = false
                }
            }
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
        runCatching { wm().addView(v, lp); button = v; v.visibility = android.view.View.GONE }.onFailure { toast("Не удалось показать кнопку: $it") }
    }

    private fun syncButtonVisibility() {
        // После обновления или повторного подключения службы кнопка могла остаться скрытой:
        // подпись меняется только на событии смены окна, которое в этот момент может не прийти.
        val pkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        button?.visibility = if (pkg == null || pkg == YP) View.VISIBLE else View.GONE
    }

    private fun label(state: ButtonState) {
        buttonState = state
        awaitingLabelLayout = true
        subtitle?.text = state.label
        trace?.add(event(TraceCode.LABEL_UPDATED).copy(buttonState = state, bounds = button?.let(::bounds)))
    }

    private fun result(code: PilotStop) {

        lastResult.value = code
        if (workingAtStart) getSharedPreferences("pilot_status", MODE_PRIVATE).edit().putString("last", code.name).apply()
        label(when (if(committed) PilotStop.SAVED else code) {
            PilotStop.SAVED -> ButtonState.SAVED
            PilotStop.DUPLICATE -> ButtonState.DUPLICATE
            PilotStop.NO_SHIFT, PilotStop.MANY_SHIFTS -> ButtonState.NO_SHIFT
            PilotStop.DATE -> ButtonState.DATE
            PilotStop.PARTIAL -> ButtonState.INCOMPLETE
            PilotStop.DONE -> ButtonState.SUCCESS
            PilotStop.USER, PilotStop.WINDOW, PilotStop.WORK -> ButtonState.STOPPED
            else -> ButtonState.INCOMPLETE
        })
        trace?.add(event(TraceCode.END).copy(stop = code, buttonState = buttonState, bounds = button?.let(::bounds)))
        if(committed) {
            val total = preview.value?.review?.fields?.get("Итого")
            if(total != null) subtitle?.text = "Сохранено · $total"
        }
        resetLabel?.cancel()
        resetLabel = scope.launch { delay(3000); label(ButtonState.READY) }
        toast(if(committed && code != PilotStop.SAVED) "Заказ сохранён. Возврат прерван." else code.reason)
    }

    private fun offerDateConfirmation() {
        val candidate = preview.value ?: return
        val shift = Store.state.value.active ?: return
        if (!workingAtStart || !working.value || shift.id != shiftId) return
        val date = candidate.suggestDate(Store.state.value,System.currentTimeMillis()) ?: return
        val formatted = date.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        val dialog = android.app.AlertDialog.Builder(this,android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Подтвердите дату заказа")
            .setMessage("Сохранить заказ за $formatted в текущую смену?")
            .setNegativeButton("Пропустить") { _,_ -> lastResult.value = null }
            .setPositiveButton("Сохранить") { _,_ ->
                if (!working.value || lastResult.value != PilotStop.DATE || preview.value !== candidate ||
                    Store.state.value.active?.id != shift.id) return@setPositiveButton
                confirmDate(candidate,date)
                val code = lastResult.value ?: return@setPositiveButton
                committed = code == PilotStop.SAVED
                result(code)
            }.create()
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setGravity(Gravity.TOP or Gravity.END)
        }
        dialog.setOnDismissListener { if (datePrompt === dialog) datePrompt = null }
        datePrompt = dialog
        dialog.show()
    }

    private fun autopilot() {
        if (job?.isCompleted == false || !run.begin(SystemClock.elapsedRealtime())) return
        datePrompt?.dismiss()
        resetLabel?.cancel()
        committed = false
        trace = PilotTrace()
        phase = Phase.START
        targetType = Target.PROFILE
        expected = PilotScreen.HOME
        trace?.add(event(TraceCode.START))
        for ((state, size) in measuredSizes) {
            trace?.add(event(TraceCode.OVERLAY_MEASURED).copy(buttonState = state,
                bounds = Bounds(0, 0, size.width, size.height)))
        }
        buttonWindowId = button?.createAccessibilityNodeInfo()?.let { node ->
            try { node.windowId } finally {
                @Suppress("DEPRECATION")
                node.recycle()
            }
        }
        overlayBefore = button?.let(::bounds)
        trace?.add(event(TraceCode.OVERLAY_BEFORE).copy(bounds = overlayBefore, buttonState = buttonState))
        preview.value = null
        lastResult.value = null
        workingAtStart = working.value
        shiftId = Store.state.value.active?.id
        windowId = activeWindow()?.id ?: -1
        job = scope.launch {
            try {
                checkContext()
                withTimeoutOrNull(60_000) { pilot(); true } ?: halt(PilotStop.TIME)
                result(PilotStop.DONE)
            } catch (e: Halt) {
                result(e.causeCode)
                if (e.causeCode == PilotStop.DATE) offerDateConfirmation()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                result(PilotStop.ERROR)
            } finally {
                run.end()
                russian.close()
                trace?.let { getSharedPreferences("pilot_trace", MODE_PRIVATE).edit().putString("last", it.render()).apply() }
                trace = null
                overlayBefore = null
            }
        }
    }

    private suspend fun prepare() {
        phase = Phase.PREPARE
        val started = now()
        trace?.add(event(TraceCode.PREPARE_START))
        label(ButtonState.PREPARING)
        checkContext()
        label(ButtonState.COLLECTING)
        trace?.add(event(TraceCode.PREPARE_END).copy(durationMs = now() - started))
    }

    private suspend fun pilot() {
        prepare()
        trace?.add(event(TraceCode.CONTEXT_RECHECK))
        val start = entryScreen()
        if (start == PilotScreen.PROFILE) {
            var profile = route()
            repeat(8) {
                if (profile.screen != PilotScreen.PROFILE && profile.screen != PilotScreen.HISTORY) {
                    delay(150)
                    profile = route()
                }
            }
            openHistory(profile)
        }
        val selectedDay = if (start == PilotScreen.CARD) null else {
            targetType = Target.COMPLETED
            val history = try { arrived(PilotScreen.HISTORY) } catch (e: Halt) {
                if (e.causeCode != PilotStop.ORDER_MISSING) throw e
                null
            }
            if (history != null) {
                val row = history.completed ?: halt(PilotStop.ORDER_MISSING)
                val date = historyDay(row.parts,System.currentTimeMillis())
                clickRoute(row)
                date
            } else {
                val row = russianFrame().historyCompleted() ?: halt(PilotStop.ORDER_MISSING)
                val fresh = russianFrame().historyCompleted() ?: halt(PilotStop.ORDER_MISSING)
                if (fresh.bounds() != row.bounds()) conflict(TraceCode.TARGET_BOUNDS_CHANGED)
                tapRow(fresh)
                null
            }
        }
        val nativeCard = try { arrived(PilotScreen.CARD); true } catch (e: Halt) {
            if (e.causeCode != PilotStop.READ) throw e
            false
        }
        val complete = if (nativeCard) readSheet() else {
            readVisibleCard()
            false
        }
        val assessed = preview.value?.copy(historyDate = selectedDay)
        preview.value = assessed
        checkContext()
        val outcome = when {
            !complete || assessed == null -> PilotStop.PARTIAL
            // База и резервная копия — вне главного потока; запись не прерывается остановкой.
            workingAtStart && working.value -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                Store.saveCollected(assessed,System.currentTimeMillis())
            }
            else -> PilotStop.DONE
        }
        committed = outcome == PilotStop.SAVED
        // Сбой возврата не должен прятать запрос даты: иначе собранная карточка теряется.
        val failed = try { if (nativeCard) returnHome() else returnFromVisibleCard(); null } catch (e: Halt) { e }
        if(failed != null && outcome != PilotStop.DATE) throw failed
        if(outcome != PilotStop.DONE) halt(outcome)
    }

    private suspend fun entryScreen(): PilotScreen {
        // До первого жеста весь экран читается целиком: при управлении текущим заказом сбор не начинается.
        // Открытая карточка завершённого заказа исключена — там те же слова встречаются как подписи этапов.
        if (!route().confirmedCompletedCard && russianFrame().historyCompleted() != null) return PilotScreen.HISTORY
        repeat(3) { attempt ->
            val view = route()
            when {
                view.confirmedCompletedCard -> return PilotScreen.CARD
                view.screen == PilotScreen.HISTORY -> return PilotScreen.HISTORY
                view.screen == PilotScreen.PROFILE -> return PilotScreen.PROFILE
                view.screen == PilotScreen.CARD -> halt(PilotStop.ORDER_MISSING)
                view.profile != null -> {
                    clickRoute(requireNotNull(view.profile))
                    return PilotScreen.PROFILE
                }
            }
            val label = ocrTarget("Профиль",Bounds((view.w*.65).toInt(),(view.h*.75).toInt(),view.w,view.h))
            if (label != null) {
                tapRow(label)
                return PilotScreen.PROFILE
            }
            if (attempt < 2) delay(350)
        }
        halt(PilotStop.HOME_UNCONFIRMED)
    }

    private suspend fun openHistory(initial: RouteView) {
        var view = initial
        var refreshed = 0
        var scrolls = 0
        var previousContent: List<Pair<String, Bounds>>? = null
        while (true) {
            if (view.screen == PilotScreen.HISTORY) return
            if (view.screen != PilotScreen.PROFILE || view.profilePanel == null) {
                val frame = russianFrame()
                if (frame.completed() != null && frame.label("История заказов") != null) return
                val settled = route()
                if (settled.screen == PilotScreen.PROFILE || settled.screen == PilotScreen.HISTORY) {
                    view = settled
                    continue
                }
                val history = frame.label("История заказов")
                val profileEvidence = frame.lines.any { line ->
                    listOf("Водитель такси","Рейтинг","Мои сервисы","Достижения","Приоритет","Уровень","История заказов")
                        .any { sameCaption(line.text,it) }
                }
                // Признаки профиля — его шапка. После собственного свайпа она уходит за экран, поэтому
                // требуется только до первого жеста; дальше ограничивают шесть прокруток и проверки окна.
                if (scrolls == 0 && !profileEvidence) halt(PilotStop.PROFILE_CHANGED)
                if (history != null) {
                    targetType = Target.HISTORY
                    // Два чтения подряд должны показать строку на одном месте. Точного совпадения рамок не требуем:
                    // распознавание даёт разброс в несколько пикселей, а список после свайпа ещё докатывается.
                    var seen: OcrLine = history
                    repeat(3) {
                        val current = russianFrame().label("История заказов") ?: halt(PilotStop.HISTORY_MISSING)
                        if (kotlin.math.abs(current.cx - seen.cx) <= STILL && kotlin.math.abs(current.cy - seen.cy) <= STILL) {
                            tapRow(current)
                            return
                        }
                        trace?.add(event(TraceCode.TARGET_BOUNDS_CHANGED).copy(bounds = current.bounds(), delta = current.bounds() - seen.bounds()))
                        seen = current
                    }
                    halt(PilotStop.MOVED)
                }
                if (scrolls >= 6) halt(PilotStop.HISTORY_MISSING)
                val top = frame.h / 4
                val bottom = frame.h * 3 / 4
                val x = frame.w / 3
                clearPath(x,top,bottom)
                val path = Path().apply { moveTo(x.toFloat(),bottom.toFloat()); lineTo(x.toFloat(),top.toFloat()) }
                if (!gesture(path,380)) halt(PilotStop.MOVED)
                trace?.add(event(TraceCode.ROUTE_SCROLL).copy(bounds=Bounds(x,top,x+1,bottom)))
                scrolls++
                delay(400)
                view = route()
                continue
            }
            val history = view.historyTarget()
            targetType = Target.HISTORY
            if (history != null) {
                clickRoute(history)
                break
            }
            val panel = requireNotNull(view.profilePanel)
            val content = view.profileContent(panel)
            val stop = view.profileScrollStop(panel, scrolls, content == previousContent)
            val fallback = ocrTarget("История заказов", panel.box)
            val fresh = route()
            // Контейнер пропал из дерева — не остановка, а повод перейти на чтение экрана в начале цикла.
            if (fresh.screen != PilotScreen.PROFILE) {
                if (++refreshed > 2) halt(PilotStop.PROFILE_CHANGED)
                view = fresh
                continue
            }
            val native = fresh.historyTarget()
            if (native != null) {
                clickRoute(native)
                break
            }
            if (fresh.profilePanel?.box != panel.box || fresh.profilePanel?.path != panel.path) {
                if (++refreshed > 2) halt(PilotStop.PROFILE_CHANGED)
                view = fresh
                continue
            }
            refreshed = 0
            if (fallback != null) {
                tapRow(fallback)
                break
            }
            if (stop != null) halt(stop)
            previousContent = content
            scrollPanel(requireNotNull(fresh.profilePanel), fresh)
            scrolls++
            delay(350)
            view = route()
            if (view.screen == PilotScreen.PROFILE && view.historyTarget() == null && view.profilePanel?.let { view.profileContent(it) } == content) {
                delay(250)
                view = route()
            }
        }
    }

    private fun route(screen: PilotScreen? = null): RouteView {
        checkContext()
        val v=readRoute(rootInActiveWindow,windowId)
        if(v.busy) halt(PilotStop.WORK)
        if(screen!=null && v.screen!=screen) halt(PilotStop.SCREEN)
        return v
    }

    private suspend fun arrived(screen: PilotScreen): RouteView {
        expected=screen
        phase=Phase.AFTER_GESTURE
        // Карточка после первого открытия подгружает карту и анимацию дольше трёх секунд.
        repeat(50) {
            delay(120)
            val v=route()
            if(v.screen==screen) {
                trace?.add(event(TraceCode.SCREEN_CHECK).copy(observed=Observation.CONFIRMED))
                return v
            }
        }
        halt(when(screen) { PilotScreen.HOME -> PilotStop.HOME_UNCONFIRMED; PilotScreen.PROFILE -> PilotStop.PROFILE_CHANGED; PilotScreen.HISTORY -> PilotStop.ORDER_MISSING; PilotScreen.CARD -> PilotStop.READ })
    }

    private fun clearPath(x:Int, top:Int, bottom:Int) {
        checkContext()
        val app=activeWindow() ?: halt(PilotStop.WINDOW)
        if(route().blocksPath(x,top,bottom)) halt(PilotStop.WORK)
        val r=Rect(x,top,x+1,bottom+1)
        if(windows.any { it.layer>app.layer && Rect.intersects(r,Rect().also(it::getBoundsInScreen)) }) halt(PilotStop.WINDOW)
    }

    private suspend fun tapRow(row: OcrLine) {
        clearPath(row.cx,row.cy,row.cy)
        val path=Path().apply { moveTo(row.cx.toFloat(),row.cy.toFloat()) }
        if(!gesture(path,60)) halt(PilotStop.MOVED)
    }

    private suspend fun clickRoute(item: RouteItem) {
        val x=(item.box.left+item.box.right)/2
        clearPath(x,item.cy,item.cy)
        phase=Phase.DISPATCH
        if(item.clickable) {
            val accepted=nativeAction(rootInActiveWindow,windowId,item,android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) { current ->
                val cy=(current.top+current.bottom)/2
                clearPath((current.left+current.right)/2,cy,cy)
            }
            if(!accepted)
                halt(PilotStop.CLICK_REFUSED)
        } else {
            val current=route().items.singleOrNull { it.path==item.path && it==item } ?: halt(PilotStop.MOVED)
            tapRow(OcrLine("",current.box.left,current.box.top,current.box.right,current.box.bottom))
        }
        trace?.add(event(TraceCode.ROUTE_CLICK))
    }

    private suspend fun scrollPanel(panel: RouteItem, view: RouteView, forceSwipe: Boolean=false) {
        targetType=Target.SCROLL
        clearPath((panel.box.left+panel.box.right)/2,panel.cy,panel.cy)
        if(!forceSwipe && (view.screen==PilotScreen.PROFILE || panel.box.top<view.h*.45) && panel.forward && nativeAction(rootInActiveWindow,windowId,panel,android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            trace?.add(event(TraceCode.ROUTE_SCROLL).copy(bounds=panel.box))
            return
        }
        // Start on the observed sheet. A collapsed bottom sheet expands by dragging its visible surface upwards.
        val box=panel.box
        val x=(box.left+box.right)/2
        val y=box.bottom-(box.bottom-box.top)/5
        val distance = if(view.screen==PilotScreen.CARD && box.top<view.h*.5) (box.bottom-box.top)*.46 else view.h*.48
        val end=(y-distance).toInt().coerceAtLeast(view.h/8)
        if(end>=y || !box.contains(Bounds(x,y,x+1,y+1))) halt(PilotStop.SCREEN)
        clearPath(x,end,y)
        val p=Path().apply { moveTo(x.toFloat(),y.toFloat()); lineTo(x.toFloat(),end.toFloat()) }
        if(!gesture(p,380)) halt(PilotStop.MOVED)
        trace?.add(event(TraceCode.ROUTE_SCROLL).copy(bounds=panel.box))
    }

    private suspend fun russianFrame(): PilotFrame {
        checkContext()
        val image = screenshot(Capture()) ?: halt(PilotStop.READ)
        try {
            val lines = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                russian.prepare(this@AutoService)
                russian.lines(image)
            }
            checkContext()
            if (lines.any { PilotFrame.dangerous(it.text) }) halt(PilotStop.WORK)
            return PilotFrame(lines,image.width,image.height)
        } finally { image.recycle() }
    }

    private suspend fun ocrTarget(label: String, area: Bounds): OcrLine? {
        // Only use visible text regions when a labelled node is missing.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { russian.prepare(this@AutoService) }
        val started=now()
        val capture=Capture()
        val bitmap=screenshot(capture) ?: halt(PilotStop.READ)
        try {
            val right=minOf(area.right,bitmap.width)
            val bottom=minOf(area.bottom,bitmap.height)
            if(area.left<0 || area.top<0 || right<=area.left || bottom<=area.top) return null
            val region=Bitmap.createBitmap(bitmap,area.left,area.top,right-area.left,bottom-area.top)
            val candidates=try { ocr(region).map { OcrLine(it.text,it.left+area.left,it.top+area.top,it.right+area.left,it.bottom+area.top) } }
                finally { if(region!==bitmap) region.recycle() }
            val result=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                candidates.filter { area.contains(it.bounds()) && (sameCaption(it.text,label) ||
                    sameCaption(russian.read(bitmap,it.bounds()),label)) }.let { matches ->
                        if (matches.size > 1) halt(PilotStop.HISTORY_AMBIGUOUS)
                        matches.singleOrNull() ?: if (label == "Профиль") russian.locateProfile(bitmap,Bounds(area.left,area.top,right,bottom)) else null
                    }
            }
            checkContext()
            if(result!=null && candidates.any { PilotFrame.dangerous(it.text) && result.cx in it.left..it.right && result.cy in it.top..it.bottom }) halt(PilotStop.WORK)
            if(result!=null && now()-started>2000) halt(PilotStop.MOVED)
            return result
        } finally { bitmap.recycle() }
    }

    private suspend fun readSheet(): Boolean {
        val data=RouteCard()
        val opened=mutableSetOf<String>()
        var staleSelections=0
        var pages=0
        while(true) {
            phase=Phase.CARD
            val v=route(PilotScreen.CARD)
            val panel=v.cardPanel ?: halt(PilotStop.SCREEN)
            data.ingest(v)
            val assessment=data.assess(Store.state.value,System.currentTimeMillis())
            preview.value=assessment
            trace?.add(event(TraceCode.CARD_FIELDS).copy(fieldMask=assessment.fieldMask()))
            val block=v.items.firstOrNull { it.inside(panel) && it.clickable && it.title in RouteView.sections && it.title !in opened }
            if(block!=null) {
                targetType=Target.DETAIL
                try {
                    clickRoute(block)
                } catch (e: Halt) {
                    if (e.causeCode != PilotStop.MOVED || !block.clickable || ++staleSelections > 3) throw e
                    delay(300)
                    continue
                }
                staleSelections = 0
                opened+=block.title
                delay(550)
                continue
            }
            if(++pages>24) halt(PilotStop.LIMIT)
            val before=v.items.filter { it.inside(panel) }
            scrollPanel(panel,v)
            suspend fun changed(): Boolean {
                repeat(5) {
                    delay(140)
                    val after=route(PilotScreen.CARD)
                    val next=after.cardPanel ?: halt(PilotStop.SCREEN)
                    if(next.box!=panel.box || after.items.filter { it.inside(next) }!=before) return true
                }
                return false
            }
            if(!changed()) {
                val current=route(PilotScreen.CARD)
                val next=current.cardPanel ?: halt(PilotStop.SCREEN)
                if(next.forward) {
                    scrollPanel(next,current,forceSwipe=true)
                    if(changed()) continue
                }
                break
            }
        }
        val final=data.assess(Store.state.value,System.currentTimeMillis(),opened,true)
        preview.value=final
        return final.review?.complete==true
    }

    private fun PilotFrame.cardText() = lines.filter { it.cx < w / 2 }

    private fun PilotFrame.hasCardText(): Boolean {
        val rows = cardText()
        val labels = rows.map { it.norm }.toSet()
        return (norm("Завершён") in labels && rows.any { readCardHeader(it.text) != null }) ||
            (norm("Ваш доход") in labels && (norm("Завершён") in labels || norm("Расчёт стоимости") in labels)) ||
            RouteView.sections.count { norm(it) in labels } >= 2 ||
            listOf("Номер заказа", "Длительность поездки", "Пробег", "Тариф").count { norm(it) in labels } >= 2
    }

    private suspend fun readVisibleCard() {
        val data = RouteCard()
        var frame = russianFrame()
        if (!frame.hasCardText()) halt(PilotStop.READ)
        repeat(8) {
            phase = Phase.CARD
            val rows = frame.cardText()
            data.ingestVisibleText(rows)
            val assessment = data.assess(Store.state.value, System.currentTimeMillis())
            preview.value = assessment
            trace?.add(event(TraceCode.CARD_FIELDS).copy(fieldMask = assessment.fieldMask()))
            val anchor = rows.lastOrNull { it.norm in (RouteView.sections + listOf("Ваш доход","Номер заказа","Пробег","Тариф")).map(::norm) }
                ?: return
            val x = anchor.cx
            val bottom = anchor.cy
            val top = maxOf(frame.h / 6, bottom - frame.h / 2)
            if (bottom - top < frame.h / 8) return
            clearPath(x, top, bottom)
            val path = Path().apply { moveTo(x.toFloat(),bottom.toFloat()); lineTo(x.toFloat(),top.toFloat()) }
            if (!gesture(path,380)) halt(PilotStop.MOVED)
            delay(400)
            val next = russianFrame()
            if (!next.hasCardText()) halt(PilotStop.READ)
            if (next.cardText() == rows) return
            frame = next
        }
    }

    private suspend fun returnFromVisibleCard() {
        targetType = Target.RETURN
        var frame = russianFrame()
        repeat(3) {
            if (frame.historyCompleted() != null) return@repeat
            // After Back the verified sheet can collapse to its status strip above the map.
            val collapsed = it > 0 && frame.cardText().singleOrNull { line -> line.norm == norm("Завершён") }
                ?.let { status -> status.cy > frame.h * .8 && status.cx < frame.w / 4 } == true
            if (!frame.hasCardText() && !collapsed) halt(PilotStop.SCREEN)
            checkContext()
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) halt(PilotStop.SCREEN)
            trace?.add(event(TraceCode.ROUTE_BACK))
            delay(500)
            frame = russianFrame()
        }
        if (frame.historyCompleted() == null) halt(PilotStop.SCREEN)
        checkContext()
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) halt(PilotStop.SCREEN)
        trace?.add(event(TraceCode.ROUTE_BACK))
        delay(500)
        val profile = russianFrame()
        val orders = profile.label("Заказы")?.takeIf { it.cx < profile.w / 4 && it.cy > profile.h * .75 } ?: halt(PilotStop.SCREEN)
        val fresh = russianFrame().label("Заказы") ?: halt(PilotStop.SCREEN)
        if (fresh.bounds() != orders.bounds()) conflict(TraceCode.TARGET_BOUNDS_CHANGED)
        tapRow(fresh)
        delay(500)
        val home = russianFrame()
        if (route().screen != PilotScreen.HOME && home.label("Выйти на линию") == null &&
            home.label("Уйти с линии") == null && home.label("Выйти с линии") == null) halt(PilotStop.HOME_UNCONFIRMED)
    }

    private suspend fun returnHome() {
        targetType=Target.RETURN
        fun back() {
            if(!performGlobalAction(GLOBAL_ACTION_BACK)) halt(PilotStop.SCREEN)
            trace?.add(event(TraceCode.ROUTE_BACK))
        }
        val original=route(PilotScreen.CARD).cardPanel?.box ?: halt(PilotStop.SCREEN)
        back()
        var last: Bounds?=null
        for(i in 0 until 24) {
            delay(150)
            val v=route()
            if(v.screen==PilotScreen.HISTORY) break
            val box=v.cardPanel?.box
            if(v.screen==PilotScreen.CARD && box!=null && box!=original && box.top>v.h*.65 && box==last) {
                val confirmed=route(PilotScreen.CARD)
                if(confirmed.cardPanel?.box!=box) halt(PilotStop.MOVED)
                back()
                break
            }
            last=if(v.screen==PilotScreen.CARD) box else null
        }
        arrived(PilotScreen.HISTORY)
        route(PilotScreen.HISTORY)
        back()
        arrived(PilotScreen.PROFILE)
        clickRoute(route(PilotScreen.PROFILE).orders ?: halt(PilotStop.SCREEN))
        arrived(PilotScreen.HOME)
    }

    // ---------- Глаза и руки ----------

    private class Capture {
        var copyMs: Long? = null
    }

    /** Снимок экрана; Android не даёт снимать чаще ~3 раз в секунду — при отказе одна повторная попытка. */
    private suspend fun screenshot(capture: Capture): Bitmap? {
        delay(150)
        return shot(capture) ?: run { delay(400); shot(capture) }
    }

    private suspend fun shot(capture: Capture): Bitmap? = withTimeoutOrNull(3_000) {
        if (Build.VERSION.SDK_INT < 30) halt(PilotStop.API)
        checkContext()
        suspendCancellableCoroutine { c ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val copyStart = now()
                    val bmp = r.hardwareBuffer.use { hb ->
                        if (c.isActive) Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) else null
                    }
                    if (c.isActive) capture.copyMs = (capture.copyMs ?: 0) + now() - copyStart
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

    private suspend fun gesture(p: Path, ms: Long): Boolean {
        checkContext()
        var accepted = false
        val callback = withTimeoutOrNull(ms + 3_000) { suspendCancellableCoroutine { c ->
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) = c.resume(Callback.COMPLETED)
                override fun onCancelled(d: GestureDescription?) = c.resume(Callback.CANCELLED)
            }, null)
            accepted = ok
            if (ok) trace?.add(event(TraceCode.GESTURE_ACCEPTED).copy(sent = true, callback = Callback.NONE))
            else c.resume(Callback.NONE)
        } } ?: Callback.NONE
        val outcome = gestureOutcome(accepted, callback)
        trace?.add(event(outcome).copy(sent = accepted, callback = callback))
        return outcome == TraceCode.GESTURE_COMPLETED
    }

}
