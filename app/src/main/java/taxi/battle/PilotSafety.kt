package taxi.battle

internal enum class PilotStop(val reason: String) {
    PREPARE_TIMEOUT("Истекло время подготовки"), OCR_INIT("Не удалось подготовить OCR"),
    API("Требуется Android 11 или новее"), SERVICE("Служба недоступна"),
    SHIFT("Требуется активная смена учёта"), WINDOW("Изменилось активное окно"),
    WORK("Цель перекрыта элементом управления заказом"), SCREEN("Экран или элемент не подтверждён"),
    HOME_UNCONFIRMED("Не найден профиль"), TREE_LIMIT("Превышен предел дерева экрана"),
    ORDER_MISSING("Не удалось открыть завершённый заказ"),
    CLICK_REFUSED("Android отклонил нажатие"),
    HISTORY_MISSING("Пункт истории заказов отсутствует"), HISTORY_AMBIGUOUS("Пункт истории заказов неоднозначен"),
    PROFILE_STALLED("Прокрутка профиля не изменила содержимое"), PROFILE_CHANGED("Экран профиля изменился"),
    MOVED("Изменился экран или положение элемента"), TIME("Истекло время операции"),
    USER("Остановлено пользователем"), LIMIT("Достигнут предел действий"),
    PARTIAL("Сбор частичный"), STALLED("Нет прогресса"), READ("Не удалось прочитать карточку"),
    SAVED("Заказ сохранён"), DUPLICATE("Заказ уже учтён"), DATE("Требуется подтверждение даты"),
    MANY_SHIFTS("Несколько подходящих смен"), NO_SHIFT("Не определена смена"), REVIEW_DUP("Возможен дубль, проверьте историю"),
    INVALID("Проверьте поля и причины в настройках помощника"),
    ERROR("Ошибка службы"), DONE("Сбор завершён");

    // В хранилище и Telegram допускаются только известные коды, без внешнего текста.
    companion object {
        fun diagnostic(code: String?) = entries.find { it.name == code }?.let { "Помощник Яндекс Про · ${it.reason}" }
    }
}

internal class Halt(val causeCode: PilotStop) : Exception()
internal fun halt(code: PilotStop): Nothing = throw Halt(code)

internal class PilotRun {
    private var deadline: Long? = null
    fun begin(now: Long): Boolean {
        if (deadline != null) return false
        deadline = now + 60_000
        return true
    }
    fun end() { deadline = null }
    fun check(now: Long, api: Int, connected: Boolean, sameShift: Boolean, packageName: String?) {
        val until = deadline ?: halt(PilotStop.USER)
        if (api < 30) halt(PilotStop.API)
        if (!connected) halt(PilotStop.SERVICE)
        if (!sameShift) halt(PilotStop.SHIFT)
        if (packageName != "ru.yandex.taximeter") halt(PilotStop.WINDOW)
        if (now >= until) halt(PilotStop.TIME)
    }
}

internal enum class PilotScreen { HOME, PROFILE, HISTORY, CARD }
internal data class PilotFrame(val lines: List<OcrLine>, val w: Int, val h: Int,
    val original: List<OcrLine> = lines, val elements: List<Element> = emptyList()) {
    val left = lines.filter { it.right <= w / 2 }.sortedBy { it.cy }
    fun label(value: String) = lines.singleOrNull { it.norm == norm(value) }
    fun completed() = lines.filter { it.cx > w / 2 && it.cy > h * .15 && it.norm == norm("Завершён") }.minByOrNull { it.cy }
    fun cardAnchor() = left.lastOrNull { it.norm in cardLabels }
    fun requireScreen(screen: PilotScreen, checkGlobalDanger:Boolean=true) {
        if (checkGlobalDanger && (lines.any { dangerous(it.text) } || (original !== lines && original.any { dangerous(it.text) }))) halt(PilotStop.WORK)
        if (elements.any { it.blocksGesture }) halt(PilotStop.SCREEN)
        val ok = when (screen) {
            PilotScreen.HOME -> navBar(lines,w,h)?.lastOrNull()?.norm == norm("Профиль")
            PilotScreen.PROFILE -> label("История заказов") != null && label("Профиль") != null
            PilotScreen.HISTORY -> looksLikeHistory(lines,w) && label("История заказов") != null && completed() != null
            PilotScreen.CARD -> cardAnchor() != null && w > h && !looksLikeHistory(lines,w) &&
                (cardTime(left) != null || parseDetails(left.map { it.text }) != null ||
                    left.count { it.norm in cardLabels } >= 2 || timeline(left,w) != null ||
                    collapsedCost(left,w,h) != null)
        }
        if (!ok) halt(PilotStop.SCREEN)
    }

    fun observeScreen(screen: PilotScreen, side: FrameSide, report: (Difference) -> Unit) {
        try {
            requireScreen(screen)
        } catch (e: Halt) {
            val state = if (e.causeCode == PilotStop.WORK) Observation.DANGER else Observation.UNCONFIRMED
            report(Difference(TraceCode.SCREEN_CHECK, side = side, observed = state))
            throw e
        }
        report(Difference(TraceCode.SCREEN_CHECK, side = side, observed = Observation.CONFIRMED))
    }

    fun verifiedTarget(fresh: PilotFrame, screen: PilotScreen,
                       matches: (PilotFrame) -> Int = { 0 },
                       report: (Difference) -> Unit = {},
                       target: (PilotFrame) -> OcrLine?): OcrLine {
        fun missing(frame: PilotFrame, side: FrameSide) {
            val reason = if (matches(frame) > 1) TraceCode.TARGET_AMBIGUOUS else TraceCode.TARGET_MISSING
            report(Difference(reason, side = side))
            val old = if (side == FrameSide.FRESH) target(this) else null
            if (old != null && frame.lines.any { it.bounds() == old.bounds() && it.text != old.text })
                report(Difference(TraceCode.TARGET_TEXT_CHANGED, side = side))
        }
        fun check(frame: PilotFrame, side: FrameSide) {
            try { frame.observeScreen(screen, side, report) } catch (e: Halt) {
                if (e.causeCode == PilotStop.SCREEN && target(frame) == null) missing(frame, side)
                throw e
            }
        }
        check(this, FrameSide.ORIGINAL)
        check(fresh, FrameSide.FRESH)
        val a = target(this) ?: run { missing(this, FrameSide.ORIGINAL); halt(PilotStop.SCREEN) }
        val b = target(fresh) ?: run { missing(fresh, FrameSide.FRESH); halt(PilotStop.SCREEN) }
        if (w != fresh.w || h != fresh.h || a != b) {
            frameDifferences(this, fresh, a, b).forEach(report)
            halt(PilotStop.MOVED)
        }
        return b
    }

    companion object {
        fun dangerous(text: String): Boolean {
            val value = norm(text)
            return danger.any { it in value }
        }

        private val cardLabels = listOf("Расчёт стоимости","Детали заказа","Длительность поездки","Ваш доход").map(::norm)
        private val danger = listOf("Входящий заказ","Новый заказ","Принять","Отклонить","Пропустить","На месте подачи",
            "Завершить поездку","Начать поездку","Отменить заказ","До подачи","За пассажиром","Я на месте","Ожидание пассажира","Клиент выходит","В пути с пассажиром").map(::norm)
    }
}
