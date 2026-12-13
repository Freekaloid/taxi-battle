package taxi.battle

import java.time.LocalTime
import kotlin.math.abs

internal data class RouteReview(val fields: Map<String,String?>, val mandatory: Boolean,
    val finances: Boolean, val timeline: Boolean, val sections: Boolean = false) {
    val complete get() = mandatory && finances && timeline && sections
    fun display() = buildString {
        appendLine("Обязательные поля: " + if (mandatory) "собраны" else "неполные")
        appendLine("Финансовая сверка: " + if (finances) "сошлась" else "не подтверждена")
        appendLine("Этапы поездки: " + if (timeline) "собраны" else "неполные")
        appendLine("Детализация: " + if (sections) "просмотрена" else "не вся")
        for ((key,value) in fields) appendLine("$key — ${value ?: "отсутствует"}")
    }.trimEnd()
}

private val currency = Regex("""^([+−–-]?)\s*(\d{1,3}(?: \d{3})+|\d+)(?:[.,](\d{1,2}))?\s*₽$""")
internal fun signedKopecks(text: String): Long? {
    val s=text.replace('\u00a0',' ').replace('\u202f',' ').trim()
    val m=currency.matchEntire(s) ?: return null
    val rub=m.groupValues[2].replace(" ","").toLongOrNull() ?: return null
    if(rub>Long.MAX_VALUE/100-1) return null
    val kop=rub*100+m.groupValues[3].padEnd(2,'0').toLong()
    return if(m.groupValues[1] in listOf("-","−","–")) -kop else kop
}

internal class RouteCard {
    private val values = mutableMapOf<String,String>()
    private var header: CardHeader? = null
    private val times=listOf("Создан","Выехал","На месте","В пути","Выполнено","Ожидаемое время подачи","Принят")
    private val financial=RouteView.sections.dropLast(1) + listOf("Комиссии сервиса","Комиссия сервиса за заказ",
        "Повышенный спрос","Комиссия сервиса, НДС","Удержание налогов","Дополнительные услуги","Экономия от лояльности","Ваш доход","Цена","Режим дохода")
    private val observedBlocks=mutableSetOf<String>()
    private fun save(key:String,value:String) {
        if(values.put(key,value)?.let { it!=value }==true) halt(PilotStop.MOVED)
    }

    fun ingest(v:RouteView) {
        val panel=v.cardPanel ?: halt(PilotStop.SCREEN)
        val rows=v.items.filter { it.inside(panel) }
        ingestRows(v.items, rows)
    }

    fun ingestVisibleText(lines: List<OcrLine>) {
        val rows = lines.map { RouteItem(emptyList(), it.bounds(), it.text, false, false, false) }
        ingestRows(rows, rows)
        // OCR иногда возвращает «Ваш доход 544,32 ₽» одной строкой: отделяем известную подпись от суммы.
        for (row in lines) {
            val text = row.text.replace('\u00a0', ' ').replace('\u202f', ' ').trim()
            val label = financial.sortedByDescending(String::length).firstOrNull { caption ->
                text.length > caption.length && text.startsWith(caption, ignoreCase = true) &&
                    !text[caption.length].isLetterOrDigit()
            } ?: continue
            val rest = text.substring(label.length).trim().trimStart('—', '–', '-', ':', ' ')
            if (rest.isEmpty()) continue
            (signedKopecks(rest) ?: signedKopecks("$rest ₽"))?.let { save(label, it.toString()) }
        }
        // OCR can separate the currency glyph or attach it to the amount as Cyrillic Р.
        // Accept a number only on the same baseline as an explicit financial caption.
        val amount = Regex("""^[+−–-]?\s*(?:\d{1,3}(?:[ \u00a0\u202f]\d{3})+|\d+)(?:[.,]\d{2})?\s*[₽РPрp]?$""")
        for (row in lines) {
            val label = financial.singleOrNull { sameCaption(it, row.text) } ?: continue
            val value = lines.singleOrNull { it.left >= row.right && amount.matches(it.text.trim()) &&
                abs(it.cy - row.cy) <= minOf(it.bottom-it.top,row.bottom-row.top)/2 } ?: continue
            val numeric = value.text.trim().trimEnd('₽','Р','P','р','p').trimEnd()
            signedKopecks("$numeric ₽")?.let { save(label,it.toString()) }
        }
    }

    private fun ingestRows(all: List<RouteItem>, rows: List<RouteItem>) {
        for(r in all) for(line in r.parts) readCardHeader(line)?.let {
            if(header!=null && header!=it) halt(PilotStop.MOVED)
            header=it
        }
        for(r in rows) {
            val label=r.title.substringBefore(" · +").takeIf { it in times } ?: r.title
            if(r.clickable && label in RouteView.sections) observedBlocks+=label
            val paired=r.parts.drop(1).singleOrNull() ?: rows.singleOrNull { it!==r && it.box.left >= r.box.right &&
                abs(it.cy-r.cy) <= minOf(it.box.bottom-it.box.top,r.box.bottom-r.box.top)/2 && it.parts.size==1 }?.title ?: continue
            val key=when {
                label.startsWith("Дополнительные услуги",true) -> "Дополнительные услуги"
                label.startsWith("Режим дохода",true) -> "Режим дохода"
                label.startsWith("Удержани",true) && label.contains("налог",true) -> "Удержание налогов"
                label.contains("эконом",true) && label.contains("лояльност",true) -> "Экономия от лояльности"
                else -> label
            }
            if(key.startsWith("За заказ",true)) {
                val rates=percentsIn(key.replace('\u00a0',' '))
                rates.firstOrNull()?.let { save("Ставка",it.toString()) }
                if(key.contains("снижена с",true)) rates.getOrNull(1)?.let { save("Базовая ставка",it.toString()) }
            }
            when {
                key in financial -> signedKopecks(paired)?.let { save(key,it.toString()) }
                key=="Номер заказа" && paired.matches(Regex("""\d{6,12}""")) -> save(key,paired)
                key=="Тариф" && paired in listOf("Эконом","Комфорт","Комфорт+","Комфорт плюс","Бизнес","Business","Premier","Детский","Минивэн","Грузовой","Доставка","Курьер","Вместе","Межгород") -> save(key,paired)
                key=="Пробег" -> Regex("""(\d+(?:[.,]\d+)?)\s*км""",RegexOption.IGNORE_CASE).matchEntire(paired.replace('\u00a0',' '))?.let {
                    save(key,Math.round(it.groupValues[1].replace(',','.').toDouble()*1000).toString())
                }
                key in times -> runCatching { LocalTime.parse(paired.padStart(8,'0')).toSecondOfDay() }.getOrNull()?.let { save(key,it.toString()) }
                key=="Длительность поездки" && paired.matches(Regex("""(?:\d{1,2}:)?\d{1,2}:\d{2}""")) ->
                    save(key,paired.split(':').fold(0) { n,p -> n*60+p.toInt() }.toString())
                key in listOf("Оплата","Способ оплаты") && paired in listOf("Безналичные","Наличные","Корпоративный") -> save("Оплата",paired)
            }
        }
    }

    fun assess(state:State, now:Long, opened:Set<String> = emptySet(), atEnd:Boolean=false): PilotAssessment {
        fun amount(k:String)=values[k]?.toLongOrNull()
        fun deduction(k:String)=amount(k)?.let(::abs)
        val fare=amount("Оплата от пассажира")
        val svc=deduction("Комиссия и услуги сервиса")
        val park=deduction("Комиссия парка")
        val other=deduction("Другие удержания")
        val tips=amount("Чаевые")
        val total=amount("Итого")
        val base=if(fare!=null && svc!=null && park!=null && other!=null) fare-svc-park-other else null
        val commission=deduction("Комиссии сервиса")
        val extraFee=deduction("Дополнительные услуги")
        val vat=deduction("Комиссия сервиса, НДС")
        val preVat=deduction("Комиссия сервиса за заказ")
        val income=amount("Ваш доход")
        val checked=base!=null && base>=0 && total!=null && base+(tips ?: 0L)==total &&
            (income==null || income==total) &&
            (commission==null || commission==svc || extraFee!=null && commission+extraFee==svc) &&
            (commission==null || vat==null || preVat==null || vat+preVat==commission)
        val cost=if(base!=null) Cost(fare!!,svc!!,park!!,other!!,base,checked) else null
        val ts=times.map { values[it]?.toIntOrNull() }
        val timeline=if(ts.take(5).all { it!=null } && ts.take(5).zipWithNext().all { (a,b)->(b!!-a!!+86400)%86400<=14400 })
            Timeline(ts[0]!!,ts[1]!!,ts[2]!!,ts[3]!!,ts[4]!!,ts[5]) else null
        val number=values["Номер заказа"]
        val duration=values["Длительность поездки"]?.toIntOrNull()
        val details=number?.let { Details(it,values["Тариф"],values["Пробег"]?.toIntOrNull(),duration,values["Оплата"]) }
        val extra=CardExtra(surge=amount("Повышенный спрос"),vat=vat,commission=commission,modeFee=deduction("Режим дохода"),
            commissionPct=values["Ставка"]?.toDoubleOrNull(),commissionBasePct=values["Базовая ставка"]?.toDoubleOrNull())
        val assessment=PilotCard(header,timeline,number,details,cost,tips,extra,tax=deduction("Удержание налогов")).assess(state,now)
        val report=linkedMapOf<String,String?>()
        report["Номер заказа"]=number
        report["Дата заголовка"]=header?.dateText
        report["Время заголовка"]=header?.let { LocalTime.of(it.startMinute/60,it.startMinute%60).toString() }
        listOf("Тариф","Оплата","Пробег").forEach { report[it]=values[it] }
        for(k in listOf("Оплата от пассажира","Цена","Повышенный спрос","Комиссия и услуги сервиса","Комиссии сервиса",
                "Дополнительные услуги","Режим дохода","Комиссия сервиса за заказ","Комиссия сервиса, НДС","Комиссия парка","Другие удержания",
                "Удержание налогов","Чаевые","Экономия от лояльности","Ваш доход","Итого")) report[k]=amount(k)?.let(::rubK)
        report["Выплата без чаевых (расчёт)"]=base?.let(::rubK)
        report["Ставка"]=extra.commissionPct?.let(::pct)
        report["Базовая ставка"]=extra.commissionBasePct?.let(::pct)
        for ((i,k) in times.withIndex()) report[k]=ts[i]?.let { LocalTime.ofSecondOfDay(it.toLong()).toString() }
        fun span(a:Int,b:Int)=((b-a+86400)%86400).toString()
        report["Подача, с"]=timeline?.let { span(it.created,it.arrived) }
        report["Ожидание, с"]=timeline?.let { span(it.arrived,it.picked) }
        report["Опоздание к подаче, с"]=timeline?.let { t -> t.eta?.let { eta ->
            val seconds=(t.arrived-eta+129600)%86400-43200
            seconds.coerceAtLeast(0).toString()
        } }
        report["Длительность поездки, с"]=duration?.toString()
        val review=RouteReview(report,number!=null && header!=null && details?.tariff!=null && details.meters!=null && cost!=null && total!=null,
            checked,timeline!=null && duration!=null && abs((timeline.done-timeline.picked+86400)%86400-duration)<=1,
            atEnd && opened.containsAll(observedBlocks) && opened.containsAll(listOf("Оплата от пассажира","Комиссия и услуги сервиса","Длительность поездки")))
        return assessment.copy(review=review)
    }
}
// Stable bits indicate presence only. Values never enter the trace.
internal val fieldNames = listOf("Номер заказа","Дата заголовка","Выполнено (МСК)","Смена","Тариф","Оплата",
    "Оплата пассажира","Выплата без чаевых","Сервис с услугами","Комиссия Яндекса","Парк","Прочие удержания",
    "Налог","Чаевые","Пробег, м","Поездка","Подача","Ожидание","Прибытие на подачу (МСК)","Ожидаемая подача (МСК)",
    "Повышенный спрос","Режим дохода","НДС","Комиссия, %","Базовая комиссия, %","Баллы лояльности",
    "Время заголовка","Экономия от лояльности","Итого по карточке","Создан","Выехал","На месте","В пути","Выполнено","Ожидаемое время подачи","Ваш доход")
internal fun PilotAssessment.fieldMask() = fields().filter { it.value!=null }.fold(0L) { mask, field ->
    val i=fieldNames.indexOf(field.name)
    if(i<0) mask else mask or (1L shl i)
}
