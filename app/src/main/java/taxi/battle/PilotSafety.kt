package taxi.battle

internal enum class PilotStop(val reason: String) {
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
internal data class PilotFrame(val lines: List<OcrLine>, val w: Int, val h: Int) {
    fun label(value: String) = lines.singleOrNull { it.norm == norm(value) }
    fun completed() = lines.filter { it.cx > w / 2 && it.cy > h * .15 && it.norm == norm("Завершён") }.minByOrNull { it.cy }
    fun historyCompleted(): OcrLine? {
        val heading = label("Все заказы") ?: label("История заказов") ?: return null
        if (heading.cy > h / 4) return null
        return completed()
    }

    companion object {
        fun dangerous(text: String): Boolean {
            val value = norm(text)
            return danger.any { it in value }
        }

        private val danger = listOf("Входящий заказ","Новый заказ","Принять","Отклонить","Пропустить","На месте подачи",
            "Завершить поездку","Начать поездку","Отменить заказ","До подачи","За пассажиром","Я на месте","Ожидание пассажира","Клиент выходит","В пути с пассажиром").map(::norm)
    }
}
