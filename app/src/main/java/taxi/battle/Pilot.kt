package taxi.battle

import kotlin.math.abs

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

/**
 * Нижняя панель главных экранов Яндекс Про: «Заказы · Предзаказы · Деньги · Чаты · Профиль» — 4–5 подписей
 * в одной строке внизу, разнесённых по ширине. Возвращает их слева направо или null, если панели нет
 * (например, идёт заказ — тогда внизу совсем другие кнопки и нажимать нельзя).
 */
fun navBar(lines: List<OcrLine>, w: Int, h: Int): List<OcrLine>? {
    val low = lines.filter { it.cy > h * 0.83 && it.cy < h * 0.95 && it.text.length in 3..14 }.sortedBy { it.cx }
    if (low.size < 4) return null
    if (low.last().cx < w * 0.8 || low.first().cx > w * 0.2) return null
    val gaps = low.zipWithNext { a, b -> b.cx - a.cx }
    return low.takeIf { gaps.all { it > w * 0.1 } }
}

/** Похожесть строк 0…1 по расстоянию Левенштейна — для надписей, которые OCR искажает по-разному. */
fun similarity(a: String, b: String): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val cur = IntArray(b.length + 1); cur[0] = i
        for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        prev = cur
    }
    return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
}

private fun OcrLine.like(word: String, min: Double = 0.55) = similarity(norm, word) >= min

/** Пункты профиля выше «Истории заказов» и ниже неё — по ним понятно, в какую сторону листать. */
private val ABOVE = listOf("диагностика", "фотоконтроль")
private val BELOW = listOf("яндексгараж", "яндексзаправки", "выгодаспро", "промокоды")

/**
 * «История заказов» в профиле (выше нижней панели). По порядку: строка с «заказ»; строка, похожая на «историязаказов»;
 * строка сразу под «Фотоконтролем»; строка сразу над «Яндекс Гаражом».
 */
fun historyItem(lines: List<OcrLine>, h: Int): OcrLine? {
    val xs = lines.filter { it.cy < h * 0.83 && it.cy > h * 0.08 }
    xs.filter { "заказ" in it.norm && "пред" !in it.norm }.minByOrNull { it.cy }?.let { return it }
    xs.maxByOrNull { similarity(it.norm, "историязаказов") }?.takeIf { it.like("историязаказов") }?.let { return it }
    val gap = h * 0.2
    // Подписи пунктов выровнены по левому краю — соседа ищем в том же столбце (стрелки «>» справа не подходят).
    xs.firstOrNull { it.like("фотоконтроль") }?.let { f -> xs.filter { it.cy > f.cy + 20 && it.cy < f.cy + gap && abs(it.left - f.left) < 150 }.minByOrNull { it.cy }?.let { return it } }
    xs.firstOrNull { it.like("яндексгараж") }?.let { g -> xs.filter { it.cy < g.cy - 20 && it.cy > g.cy - gap && abs(it.left - g.left) < 150 }.maxByOrNull { it.cy }?.let { return it } }
    return null
}

/** Куда листать профиль, если «Истории» не видно: +1 — вниз по меню, −1 — назад (проскочили), 0 — неизвестно. */
fun historyDirection(lines: List<OcrLine>, h: Int): Int {
    val xs = lines.filter { it.cy < h * 0.83 }
    return when {
        xs.any { l -> BELOW.any { l.like(it) } } -> -1
        xs.any { l -> ABOVE.any { l.like(it) } } -> 1
        else -> 0
    }
}

private val CLOCK = Regex("""^\d{1,2}:\d{2}$""")

/**
 * Самый верхний завершённый заказ в истории. Сначала ищет надпись «Завершён»; если OCR её не узнал —
 * берёт верхнюю строку списка со временем («14:41»), пропуская те, у которых справа узнано «Отменён».
 */
fun firstCompleted(lines: List<OcrLine>, w: Int, h: Int): OcrLine? {
    lines.filter { it.cx > w / 2 && it.cy > h * 0.15 && "заверш" in it.norm }.minByOrNull { it.cy }?.let { return it }
    return lines.filter { it.cx < w / 2 && it.cy > h * 0.15 && CLOCK.matches(it.text.trim()) }.sortedBy { it.cy }.firstOrNull { row ->
        lines.none { it.cx > w / 2 && abs(it.cy - row.cy) < h * 0.035 && ("отмен" in it.norm || "тмен" in it.norm) }
    }
}

/** Похоже на список истории: слева есть строки со временем «14:41». */
fun looksLikeHistory(lines: List<OcrLine>, w: Int): Boolean =
    lines.count { it.cx < w / 2 && CLOCK.matches(it.text.trim()) } >= 2

private val MONTHS = listOf("январ", "феврал", "март", "апрел", "мая", "июн", "июл", "август", "сентябр", "октябр", "ноябр", "декабр")

private val CARD_LINE = Regex("""^\s*\d{1,2}\s+\S+.*?\b(\d{1,2}):(\d{2})\b""")

/**
 * Время из строки «4 декабря · 14:41 · Комфорт+» в карточке заказа. Возвращает «ЧЧ:ММ» или null.
 * Строка узнаётся по началу «число, слово» или по названию месяца; часы статус-бара и длительность «39:49» не подходят.
 */
fun cardTime(lines: List<OcrLine>): String? = lines.firstNotNullOfOrNull { l ->
    val m = Regex("""\b(\d{1,2}):(\d{2})\b""").find(l.text) ?: return@firstNotNullOfOrNull null
    val ok = CARD_LINE.containsMatchIn(l.text) || MONTHS.any { it in l.norm }
    if (ok && m.groupValues[1].toInt() <= 23) m.value else null
}

// ---------- Раскрытая карточка заказа ----------

/** Строка суммы со стрелкой «раскрыть» (OCR читает ˅ как v/V/y): «1 629 ₽ v», «−413,65 P v», «39:49 v». Стрелка «>» — переход, не трогаем. */
private val COLLAPSED = Regex("""\d\s?[₽PР]?\s?[vVyY˅]$""")

/** Свёрнутые блоки на экране карточки (левая панель), сверху вниз. */
fun collapsedRows(left: List<OcrLine>, w: Int, h: Int): List<OcrLine> =
    left.filter { it.cx > w * 0.28 && it.cy > h * 0.12 && it.cy < h * 0.92 && COLLAPSED.containsMatchIn(it.text.trim()) }.sortedBy { it.cy }

private val MONEY = Regex("""(?<![\d.,])(\d{1,3}(?:[   ]\d{3})+|\d+)(?:[.,](\d{1,2}))?\s?[₽PР]""")
private val PERCENT = Regex("""(?<![\d.,])(\d{1,2})(?:[.,](\d{1,2}))?\s?%""")
private val POINTS = Regex("""^\+\s?(\d{1,4})(?:\s?[>›)])?$""")      // «+1», «+37 >» (у баллов лояльности стрелка-переход)

/** Суммы в копейках (знак не важен — OCR его теряет). */
fun moneyIn(text: String): List<Long> = MONEY.findAll(text).map { m ->
    m.groupValues[1].filter { it.isDigit() }.toLong() * 100 + (m.groupValues[2].takeIf { it.isNotEmpty() }?.padEnd(2, '0')?.toLong() ?: 0)
}.toList()

fun percentsIn(text: String): List<Double> = PERCENT.findAll(text).map { m ->
    (m.groupValues[1] + "." + m.groupValues[2].ifEmpty { "0" }).toDouble()
}.toList()

/** Что собрано с экранов раскрытой карточки. */
data class CardScan(
    val amounts: Set<Long> = emptySet(), val percents: List<Double> = emptyList(),
    val surge: Long? = null, val priority: Int? = null, val loyalty: Int? = null,
) {
    operator fun plus(o: CardScan) = CardScan(
        amounts + o.amounts, (percents + o.percents).distinct(),
        surge ?: o.surge, priority ?: o.priority, loyalty ?: o.loyalty,
    )
}

/** Строка, стоящая на одной высоте с [l] (подпись слева — значение справа). */
private fun rowOf(l: OcrLine, left: List<OcrLine>, h: Int) = left.filter { it !== l && abs(it.cy - l.cy) < h * 0.025 }

/** Разбор одного экрана карточки: все суммы и проценты, «Повышенный спрос», баллы приоритета и лояльности. */
fun scanCard(left: List<OcrLine>, h: Int): CardScan {
    val surge = left.firstOrNull { "спрос" in it.norm }?.let { label ->
        (moneyIn(label.text) + rowOf(label, left, h).filter { it.cx > label.cx }.flatMap { moneyIn(it.text) }).firstOrNull()
    }
    var priority: Int? = null; var loyalty: Int? = null
    for (p in left) {
        val n = POINTS.find(p.text.trim())?.groupValues?.get(1)?.toInt() ?: continue
        // «приоритета» OCR читает и как «npиopитeтa», и как «npnopnTeTa» (и → n → п): сводим п/и к одной букве.
        val label = rowOf(p, left, h).filter { it.cx < p.cx }.joinToString(" ") { it.norm.replace('п', 'и') }
        if ("риорит" in label) priority = priority ?: n else loyalty = loyalty ?: n
    }
    return CardScan(left.flatMap { moneyIn(it.text) }.toSet(), left.flatMap { percentsIn(it.text) }.distinct(), surge, priority, loyalty)
}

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

/**
 * Проценты из карточки сверяются с суммами: «21,42% от 1 629 ₽» должно дать сумму, которая есть на экране (±0,10 ₽).
 * Самая крупная такая сумма в пределах комиссии сервиса — комиссия Яндекса; остаток комиссии сервиса — режим дохода.
 * Процент выше комиссионного, которому сумма не соответствует, — ставка без скидки за уровень («снижена с 25,42%»).
 * НДС — пара сумм, дающая в сумме комиссию (286,05 + 62,93 = 348,98).
 */
fun cardExtra(fare: Long, service: Long, park: Long, scan: CardScan): CardExtra {
    fun match(p: Double) = scan.amounts.filter { abs(it - fare * p / 100) <= 10 }.minByOrNull { abs(it - fare * p / 100) }
    val byPct = scan.percents.mapNotNull { p -> match(p)?.let { p to it } }.filter { it.second != park && it.second in 1..service }
    val (cPct, c) = byPct.maxByOrNull { it.second } ?: (null to null)
    val mode = if (c != null && service - c in 1 until service && (service - c) in scan.amounts) service - c else null
    val base = cPct?.let { cp -> scan.percents.filter { it > cp + 0.3 && it <= 45 && match(it) == null }.minOrNull() }
    // НДС 20–22% «сверху» — это 16–18% от суммы с НДС; из подходящих пар берём ближайшую к этой доле.
    val vat = c?.let { total -> scan.amounts.filter { it in 1 until total / 2 && (total - it) in scan.amounts }.minByOrNull { abs(it - total * 0.175) } }
    return CardExtra(
        surge = scan.surge?.takeIf { it in 1 until fare }, commissionPct = cPct, commissionBasePct = base, commission = c,
        modeFee = mode, vat = vat, priorityPts = scan.priority, loyaltyPts = scan.loyalty,
    )
}

// ---------- Раскрытый «Расчёт стоимости» по шаблону ----------
//
// Порядок блоков в Яндекс Про постоянный (проверено на карточке заказа 893019). Столбец сумм справа сверху вниз:
//
//   Оплата от пассажира ........ F       ← заголовок
//     Заказ .................... F
//     Цена ..................... цена
//     Повышенный спрос ......... спрос   (строки нет, если спроса не было)
//   Комиссия и услуги сервиса .. S       ← заголовок
//     Комиссии сервиса ......... C
//       За заказ · 21,42% от F; с НДС · снижена с 25,42% … C
//     Дополнительные услуги .... M
//       Режим дохода · 3,97% … . M
//   Комиссия парка ............. P       ← заголовок
//     Комиссия партнёра · 1% ... P
//   Другие удержания ........... O       ← заголовок
//     Удержание налогов ........ O
//   Итого ...................... T       ← заголовок
//     Оплата картой ............ F
//     Комиссия партнёра ........ P
//     Режим «Гибкий»/«Точка Б» . M
//     Комиссия сервиса за заказ  C без НДС
//     Комиссия сервиса, НДС .... НДС
//     Удержание налогов ........ O
//
// Заголовки F, S, P, O, T известны точно — их даёт свёрнутый расчёт (контрольная сумма). По ним как по якорям
// читается всё между. Если Яндекс поменяет вёрстку — поправить здесь и в тесте autopilotReadsCardByTemplate.

/**
 * Сумма в конце строки, со стрелкой или без: «-413,65 ₽ ^», «1 629 ₽», «Цена 1 289 ₽» (OCR склеил подпись с суммой).
 * Суммы внутри описаний («21,42% от 1 629 ₽; с НДС») не берутся — после них идёт текст.
 */
private val AMOUNT_END = Regex("""(?:^|\s)[-−–]?\s?(\d{1,3}(?:[ \u00A0\u202F]\d{3})+|\d+)(?:[.,](\d{1,2}))?\s?[₽PР](?:\s?[vVyY˅˄^AΛ<>])?$""")

/** Столбец сумм левой панели сверху вниз, в копейках: строки, правый край которых — в столбце сумм. */
fun amountColumn(left: List<OcrLine>, w: Int): List<Long> = left.filter { it.right > w * 0.38 }.sortedBy { it.cy }.mapNotNull { l ->
    AMOUNT_END.find(l.text.trim())?.let { m -> m.groupValues[1].filter { it.isDigit() }.toLong() * 100 + (m.groupValues[2].takeIf { it.isNotEmpty() }?.padEnd(2, '0')?.toLong() ?: 0) }
}

/** Способ оплаты по похожести: OCR читает кириллицу латиницей, «Наличные» латинской моделью иначе не узнаются. */
fun paymentIn(lines: List<OcrLine>): String? {
    val kinds = listOf("безналичные" to "Безналичные", "наличные" to "Наличные", "корпоративный" to "Корпоративный")
    for (l in lines) {
        // Из вариантов — самый похожий: «наличные» похожи и на «безналичные», выбирать надо лучшее совпадение.
        val (word, name) = kinds.maxBy { similarity(l.norm, it.first) }
        if (similarity(l.norm, word) >= 0.6) return name
    }
    return null
}

/** Склейка столбцов соседних снимков при прокрутке: по самому длинному совпадению конца прошлого и начала нового. */
fun stitch(acc: List<Long>, next: List<Long>): List<Long> {
    for (k in minOf(acc.size, next.size) downTo 2) if (acc.takeLast(k) == next.take(k)) return acc + next.drop(k)
    return acc + next
}

/** Разбор склеенного столбца по шаблону. null — якоря не нашлись (вёрстка другая или снимки не склеились). */
fun cardBreakdown(seq: List<Long>, c: Cost): CardExtra? {
    // Раскрытый блок начинается парой «F, F» (заголовок «Оплата от пассажира» и строка «Заказ»); одиночное F раньше —
    // остаток свёрнутого вида на склейке, его пропускаем.
    val iF = (0 until seq.size - 1).firstOrNull { seq[it] == c.fare && seq[it + 1] == c.fare } ?: seq.indexOf(c.fare).takeIf { it >= 0 } ?: return null
    val iS = seq.indexOfFrom(c.service, iF + 1) ?: return null
    val iP = seq.indexOfFrom(c.park, iS + 1) ?: return null
    val iT = seq.indexOfFrom(c.total, iP + 1) ?: return null
    // Оплата: [Заказ=F, Цена, Спрос?]. Повторы F (заголовок, «Заказ», остаток свёрнутого вида) отбрасываются.
    val block = seq.subList(iF, iS)
    val payer = block.dropWhile { it == c.fare }
    val surge = when {
        payer.size >= 2 && payer[0] + payer[1] == c.fare -> payer[1]
        // «Спроса не было» — только если видны все три строки: заголовок, «Заказ» и «Цена», равная оплате.
        // Пустой блок без «Цены» значит, что строки не попали на снимок, а не что спроса нет.
        payer.isEmpty() && block.size >= 3 -> 0L
        else -> null
    }
    // Комиссия и услуги: [C, C, M, M] — C первая, M добирает до S.
    val serv = seq.subList(iS + 1, iP).dropWhile { it == c.service }
    val comm = serv.firstOrNull() ?: return null
    val mode = serv.firstOrNull { it != comm && comm + it == c.service } ?: if (comm == c.service) 0L else null
    // Итого: [F, P, M, C без НДС, НДС, O] — НДС идёт сразу за комиссией без НДС, вместе они дают C.
    val tot = seq.drop(iT + 1)
    val vat = tot.zipWithNext().firstOrNull { (a, b) -> a + b == comm && b < a }?.second
    return CardExtra(
        surge = surge, commissionPct = Math.round(comm * 10000.0 / c.fare) / 100.0, commission = comm, modeFee = mode, vat = vat,
    )
}

private fun List<Long>.indexOfFrom(v: Long, from: Int): Int? = (from until size).firstOrNull { this[it] == v }

// ---------- Раскрытая «Длительность поездки» ----------
//
// Порядок строк постоянный (заказ 893019): Создан 14:31:38 · Выехал 14:31:47 · На месте 14:41:51 · В пути 14:42:06 ·
// Выполнено 15:21:55 · Ожидаемое время подачи 14:41:05. Время справа — «ЧЧ:ММ:СС», без даты.

private val HMS = Regex("""^(\d{1,2}):(\d{2}):(\d{2})$""")

/** Моменты заказа — секунды от начала суток. */
data class Timeline(val created: Int, val departed: Int, val arrived: Int, val picked: Int, val done: Int, val eta: Int?)

fun timeline(left: List<OcrLine>, w: Int): Timeline? {
    val ts = left.filter { it.cx > w * 0.28 }.sortedBy { it.cy }
        .mapNotNull { l -> HMS.find(l.text.trim())?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toInt() } }
    if (ts.size < 5) return null
    // Пять этапов идут вперёд во времени (через полночь — тоже), каждый шаг не длиннее 4 часов.
    if (ts.take(5).zipWithNext().any { (a, b) -> (b - a + 86400) % 86400 > 4 * 3600 }) return null
    return Timeline(ts[0], ts[1], ts[2], ts[3], ts[4], ts.getOrNull(5))
}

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


// ---------- Свёрнутый «Расчёт стоимости» и чаевые ----------

/**
 * Свёрнутый расчёт: суммы со стрелкой ˅ сверху вниз — «Оплата от пассажира», «Комиссия и услуги сервиса», «Комиссия парка»,
 * «Другие удержания», [возможны ещё строки, например «Чаевые»], «Итого». «Итого» — последняя.
 * Если «Итого» больше, чем оплата − комиссия − парк − удержания, разница — чаевые.
 * Возвращает расчёт, где total — выплата без чаевых, и сумму чаевых. null — блок виден не целиком.
 */
fun collapsedCost(left: List<OcrLine>, w: Int, h: Int): Pair<Cost, Long>? {
    val xs = collapsedRows(left, w, h).mapNotNull { moneyIn(it.text).firstOrNull() }     // «39:49 ˅» без ₽ сюда не попадает
    if (xs.size < 5) return null
    val (fare, service, park, other) = xs
    val total = xs.last()
    val base = fare - service - park - other
    val tips = total - base
    // Меньше — значит «Итого» не попало на снимок (последней видна другая строка); больше оплаты чаевые быть не могут.
    if (tips < -EPS || tips > fare || base <= 0) return null
    return Cost(fare, service, park, other, base, checked = true) to tips.coerceAtLeast(0).let { if (it <= EPS) 0L else it }
}
