package taxi.battle

import java.time.LocalTime
import kotlin.math.abs

/** Accumulate only labelled values from the order sheet; never retain an address or a whole UI tree. */
internal class RouteCard {
    private val values = mutableMapOf<String,String>()
    private var header: CardHeader? = null
    private var scan = CardScan()
    private val times = listOf("Создан","Выехал","На месте","В пути","Выполнено","Ожидаемое время подачи")
    private val financial = RouteView.sections.dropLast(1) + listOf("Комиссии сервиса","Комиссия сервиса за заказ",
        "Повышенный спрос","Комиссия сервиса, НДС","Удержание налогов","Режим дохода","Экономия от лояльности","Ваш доход")
    private fun save(key: String, value: String) {
        if(values.put(key,value)?.let { it!=value }==true) halt(PilotStop.MOVED)
    }
    fun ingest(v: RouteView) {
        val panel=v.cardPanel ?: halt(PilotStop.SCREEN)
        val rows=v.items.filter { it.inside(panel) }
        for(r in v.items) for(line in r.parts) readCardHeader(line)?.let {
            if(header!=null && header!=it) halt(PilotStop.MOVED)
            header=it
        }
        for(r in rows) {
            val label=r.title.substringBefore(" · +").takeIf { it in times } ?: r.title
            val paired=r.parts.drop(1).singleOrNull() ?: rows.singleOrNull { it!==r && it.box.left >= r.box.right &&
                abs(it.cy-r.cy) <= minOf(it.box.bottom-it.box.top,r.box.bottom-r.box.top)/2 && it.parts.size==1 }?.title ?: continue
            when {
                label in financial -> moneyIn(paired.replace('\u00a0',' ').replace('\u202f',' ')).singleOrNull()?.let { save(label,it.toString()) }
                label=="Номер заказа" && paired.matches(Regex("""\d{6,12}""")) -> save(label,paired)
                label=="Тариф" && paired in listOf("Эконом","Комфорт","Комфорт+","Комфорт плюс","Бизнес","Business","Premier","Детский","Минивэн","Грузовой","Доставка","Курьер","Вместе","Межгород") -> save(label,paired)
                label=="Пробег" -> Regex("""(\d+(?:[.,]\d+)?)\s*км""",RegexOption.IGNORE_CASE).matchEntire(paired)?.let {
                    save(label,Math.round(it.groupValues[1].replace(',','.').toDouble()*1000).toString())
                }
                label in times -> runCatching { LocalTime.parse(paired.padStart(8,'0')).toSecondOfDay() }.getOrNull()?.let { save(label,it.toString()) }
                label=="Длительность поездки" && paired.matches(Regex("""(?:\d{1,2}:)?\d{1,2}:\d{2}""")) ->
                    save(label,paired.split(':').fold(0) { n,p -> n*60+p.toInt() }.toString())
                label in listOf("Оплата","Способ оплаты") && paired in listOf("Безналичные","Наличные","Корпоративный") -> save("Оплата",paired)
            }
        }
        val visible = rows.map { OcrLine(it.caption,it.box.left,it.box.top,it.box.right,it.box.bottom) }
        scan += scanCard(visible,v.h)
    }
    fun assess(state: State, now: Long): PilotAssessment {
        fun amount(label:String)=values[label]?.toLongOrNull()
        val fare=amount("Оплата от пассажира")
        val svc=amount("Комиссия и услуги сервиса")
        val park=amount("Комиссия парка")
        val other=amount("Другие удержания")
        val total=amount("Итого")
        var cost:Cost?=null
        var tips:Long?=null
        if(fare!=null && svc!=null && park!=null && other!=null && total!=null) {
            val base=fare-svc-park-other
            val diff=total-base
            if(base>0 && diff in -EPS..fare && amount("Чаевые")?.let { abs(it-diff)<=EPS }!=false) {
                tips=if(diff<=EPS) 0L else diff
                cost=Cost(fare,svc,park,other,base,true)
            }
        }
        val ts=times.map { values[it]?.toIntOrNull() }
        val timeline=if(ts.take(5).all { it!=null } && ts.take(5).zipWithNext().all { (a,b)->(b!!-a!!+86400)%86400<=14400 })
            Timeline(ts[0]!!,ts[1]!!,ts[2]!!,ts[3]!!,ts[4]!!,ts[5]) else null
        val number=values["Номер заказа"]
        val details=number?.let { Details(it,values["Тариф"],values["Пробег"]?.toIntOrNull(),values["Длительность поездки"]?.toIntOrNull(),values["Оплата"]) }
        val x=cost?.let { cardExtra(it.fare,it.service,it.park,scan) } ?: CardExtra()
        val extra=x.copy(surge=amount("Повышенный спрос") ?: x.surge, vat=amount("Комиссия сервиса, НДС") ?: x.vat,
            commission=amount("Комиссии сервиса") ?: x.commission, modeFee=amount("Режим дохода") ?: x.modeFee)
        val assessment=PilotCard(header,timeline,number,details,cost,tips,extra,tax=amount("Удержание налогов")).assess(state,now)
        val supplemental=buildList {
            amount("Ваш доход")?.let { add(PreviewField("Ваш доход",rubK(it))) }
            header?.let { add(PreviewField("Время заголовка",LocalTime.of(it.startMinute/60,it.startMinute%60).toString())) }
            amount("Экономия от лояльности")?.let { add(PreviewField("Экономия от лояльности",rubK(it))) }
            add(PreviewField("Тариф",values["Тариф"]))
            add(PreviewField("Пробег, м",values["Пробег"]))
            add(PreviewField("Итого по карточке",total?.let(::rubK)))
            for ((key,name) in listOf("Оплата от пассажира" to "Оплата пассажира","Комиссия и услуги сервиса" to "Сервис с услугами","Комиссия парка" to "Парк","Другие удержания" to "Прочие удержания","Чаевые" to "Чаевые"))
                add(PreviewField(name,amount(key)?.let(::rubK),cost==null))
            for ((i,key) in times.withIndex()) ts[i]?.let { add(PreviewField(key,LocalTime.ofSecondOfDay(it.toLong()).toString())) }
        }
        return assessment.copy(supplemental=supplemental)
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
