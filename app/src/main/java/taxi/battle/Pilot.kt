package taxi.battle

// Распознавание экранов Яндекс Про для автопилота. Чистые функции над строками OCR — проверяются тестами.
// Латинская модель ML Kit читает кириллицу латинскими двойниками («История заказов» → «McTopnя 3aka3oB»),
// поэтому текст сначала приводится к кириллице по похожим буквам, а поиск идёт по устойчивым кускам слов.

/** Строка OCR с рамкой в пикселях экрана. */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
    val norm by lazy { norm(text) }
}

private val TWINS = mapOf(
    'a' to 'а', 'b' to 'в', 'c' to 'с', 'e' to 'е', 'h' to 'н', 'k' to 'к', 'm' to 'м', 'n' to 'п', 'o' to 'о',
    'p' to 'р', 't' to 'т', 'x' to 'х', 'y' to 'у', 'u' to 'и', 'w' to 'ш', 'r' to 'г', '3' to 'з', '0' to 'о',
    '6' to 'б', 'ë' to 'е', 'ё' to 'е', 'й' to 'и',
)

/** Нижний регистр, латинские двойники → кириллица, без пробелов и знаков. */
fun norm(s: String): String = s.lowercase().mapNotNull { c -> (TWINS[c] ?: c).takeIf { it.isLetterOrDigit() } }.joinToString("")

private val PERCENT = Regex("""(?<![\d.,])(\d{1,2})(?:[.,](\d{1,2}))?\s?%""")

fun percentsIn(text: String): List<Double> = PERCENT.findAll(text).map { m ->
    (m.groupValues[1] + "." + m.groupValues[2].ifEmpty { "0" }).toDouble()
}.toList()

/** Детали заказа, вычисленные из раскрытой карточки и проверенные арифметикой. */
data class CardExtra(
    val surge: Long? = null,              // повышенный спрос, копейки
    val commissionPct: Double? = null,    // комиссия Яндекса за заказ, %
    val commissionBasePct: Double? = null,// та же комиссия без скидки за уровень лояльности, %
    val commission: Long? = null,         // комиссия Яндекса за заказ (с НДС), копейки
    val modeFee: Long? = null,            // режим дохода «Гибкий» / «Точка Б», копейки
    val vat: Long? = null,                // НДС внутри комиссии, копейки
    val priorityPts: Int? = null, val loyaltyPts: Int? = null,
)

// ---------- Раскрытая «Длительность поездки» ----------
//
// Порядок строк постоянный (заказ 893019): Создан 14:31:38 · Выехал 14:31:47 · На месте 14:41:51 · В пути 14:42:06 ·
// Выполнено 15:21:55 · Ожидаемое время подачи 14:41:05. Время справа — «ЧЧ:ММ:СС», без даты.

/** Моменты заказа — секунды от начала суток. */
data class Timeline(val created: Int, val departed: Int, val arrived: Int, val picked: Int, val done: Int, val eta: Int?)

/** Перевод в epoch-мс: «Выполнено» — последний такой момент не позже [now], остальные — назад от него. */
fun Timeline.epochs(now: Long): Map<String, Long> {
    fun before(sec: Int, ref: Long): Long {
        val t = (ref + MSK_OFFSET) / DAY * DAY - MSK_OFFSET + sec * 1000L
        return if (t > ref) t - DAY else t
    }
    val tDone = before(done, now)
    val tPicked = before(picked, tDone)
    val tArrived = before(arrived, tPicked)
    val tDeparted = before(departed, tArrived)
    val tCreated = before(created, tDeparted)
    return buildMap {
        put("created", tCreated); put("departed", tDeparted); put("arrived", tArrived); put("picked", tPicked); put("done", tDone)
        eta?.let { put("eta", before(it, tArrived + 3 * HOUR)) }
    }
}
