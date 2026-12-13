package taxi.battle

import java.util.Locale

internal data class BotPage(val text: String, val buttons: List<Pair<String,String>>, val fullWidthRows: Int = 0, val picture: ReportArt.Card? = null, val caption: String = "")
private val menu = listOf("Смена" to "shift", "Статистика" to "today", "Заказы" to "history")
private val periods = FinancePeriod.entries.filter { it !in listOf(FinancePeriod.SHIFT,FinancePeriod.CUSTOM) }.map { it.title to it.key } + ("Завершённые" to "closed")
internal fun cash(value: Long?) = value?.let(::rubK) ?: "—"
internal fun distance(m: Long?) = m?.let { java.math.BigDecimal.valueOf(it,3).stripTrailingZeros().toPlainString().replace('.',',')+" км" } ?: "—"
internal fun duration(s: Long?) = s?.takeIf { it>=0 }?.let {
    listOf(it/3600 to "ч", it/60%60 to "мин", it%60 to "с")
        .filter { part -> part.first>0 }.joinToString(" ") { part -> "${part.first} ${part.second}" }.ifEmpty { "0 с" }
} ?: "—"

private const val divider = "\n\n────────────\n\n"

private fun orderCount(n:Int) = "$n " + when {
    n%100 in 11..14 -> "заказов"
    n%10==1 -> "заказ"
    n%10 in 2..4 -> "заказа"
    else -> "заказов"
}
internal fun safeTariff(value:String?) = value?.takeIf { it in listOf("Эконом","Комфорт","Комфорт+","Комфорт плюс","Бизнес","Business","Premier","Детский","Минивэн","Грузовой","Доставка","Курьер","Вместе","Межгород") } ?: "—"
internal val Order.reportVerified get() = checked && !repaired && kotlin.math.abs(fare-held-payout)<=EPS &&
    (finalPayout==null || kotlin.math.abs(finalPayout-income)<=EPS)

internal fun goalBlock(sh:Shift, st:ShiftStats, now:Long, compact:Boolean=false):String = buildString {
    if(compact) append("🎯 <b>Цель</b> · ") else appendLine("🎯 <b>ДОСТИЖЕНИЕ ЦЕЛИ</b>\n")
    if(sh.goal<=0) { append("Цель не задана"); return@buildString }
    val percent=100.0*st.net/sh.goal
    val bars=Math.round(percent.coerceIn(0.0,100.0)/10).toInt()
    appendLine("${cash(st.net).removeSuffix(" ₽")} / ${cash(sh.goal)}")
    append("▰".repeat(bars)+"▱".repeat(10-bars)+" <b>"+pct1(percent)+"</b>")
    val gap=sh.goal-st.net
    if(gap<=0) {
        if(compact) append("\n🟢 <b>Цель выполнена · +"+cash(-gap)+"</b>")
        else append(divider+"🟢 <b>Цель выполнена</b>\nПревышение: "+cash(-gap))
        return@buildString
    }
    append(if(compact) "\nОсталось " else "\n\nОсталось заработать: ")
    append("<b>"+rub(gap)+"</b>")
    val at=sh.end ?: now
    val left=sh.plannedEnd-at
    if(sh.end==null && left>0) {
        if(compact) append(" за <b>"+duration(left/1000)+"</b>") else append("\nОсталось времени: "+duration(left/1000))
        append(if(compact) "\nНужный темп: " else "\nНеобходимый темп: ")
        append("<b>"+rub(Math.round(gap.toDouble()*HOUR/left))+"/ч</b>")
    } else append(if(sh.end==null) "\nПлановое время закончилось" else "\nСмена завершена")
    val planLength=sh.plannedEnd-sh.start
    if(planLength<=0) return@buildString
    val elapsed=(at-sh.start).coerceIn(0L,planLength)
    val planned=Math.round(sh.goal.toDouble()*elapsed/planLength)
    val delta=st.net-planned
    append(if(compact) "\n" else divider)
    when {
        kotlin.math.abs(delta)<50 -> append("🟢 <b>Работа по плану</b>")
        delta<0 -> append("🟠 <b>Отставание от плана: "+rub(-delta)+"</b>"+if(compact) "" else "\nТекущий результат ниже планового.")
        else -> append("🟢 <b>Опережение плана: "+rub(delta)+"</b>"+if(compact) "" else "\nТекущий результат выше планового.")
    }
}

private fun State.shiftBlock(sh:Shift, st:ShiftStats, title:String):String = buildString {
    appendLine("💰 <b>"+title+"</b>\n")
    appendLine("<b>"+cash(st.net)+"</b> после расходов\n")
    val meters=completeSum(ordersOf(sh).map { it.meters?.toLong() })
    appendLine("⏱ "+duration(st.elapsedSec/60*60)+" · "+orderCount(st.orders)+" · "+distance(meters))
    appendLine("📊 Средний темп: "+(st.netPerHour?.let(::rub) ?: "—")+"/ч\n")
    appendLine("Выручка: "+cash(st.gross))
    appendLine("Удержания: "+cash(st.service+st.park+st.other))
    appendLine("После удержаний: "+cash(st.income-st.extraIncome))
    if(st.extraIncome!=0L) appendLine("Прочие доходы: "+cash(st.extraIncome))
    append("Расходы: "+cash(st.costs)+if(!st.fuelActual && st.fuel>0) " (топливо по плану)" else "")
}

internal fun State.purchaseCoveredBy(o:Order,sh:Shift):Boolean {
    if(!sh.bought || sh.buyCost<=0) return false
    val paid=ordersOf(sh).sumOf { it.income }
    return paid>=sh.buyCost && paid-o.income<sh.buyCost
}

internal fun State.orderSummary(o:Order,sh:Shift,now:Long,purchaseCovered:Boolean=false):BotPage {
    val st=stats(sh,now)
    val hold=pctOf(o.held,o.fare)?.let { String.format(Locale.ROOT,"%.2f",it).replace('.',',')+"%" } ?: "—"
    val ordinal=ordersOf(sh).indexOfFirst { it.id==o.id }+1
    val body=buildString {
        appendLine("🚕 <b>"+safeTariff(o.tariff)+" · Заказ №"+ordinal+"</b>")
        appendLine("<b>"+(if(o.income>0) "+" else "")+cash(o.income)+"</b>")
        appendLine("Пассажир "+cash(o.fare)+" · удержано "+hold)
        appendLine(distance(o.meters?.toLong())+" · "+duration(o.workSeconds))
        append("⚡ <b>"+(o.workRate?.let(::rub) ?: "—")+"/ч</b> · "+cash(o.tripKmRate)+"/км")
        if(purchaseCovered) append("\n<b>Покупка смены окупилась</b> · "+cash(sh.buyCost))
        append("\n\n"+goalBlock(sh,st,now,compact=true))
    }
    return BotPage(body,listOf("🧾 Детали заказа" to "detail:"+o.id,"📊 Анализ смены" to "shift:"+sh.id,"📈 Моя статистика" to "today"),picture=orderArt(o,sh,st,now,ordinal,purchaseCovered),caption="🚕 ${safeTariff(o.tariff)} · Заказ №$ordinal\nВыплата: ${cash(o.income)}\nСмена: ${cash(st.net)}\nДо цели: ${rub((sh.goal-st.net).coerceAtLeast(0))}")
}

internal fun orderPage(o: Order, details: Boolean=false): BotPage {
    val held=o.held
    val text=buildString {
        appendLine("🚕 <b>${safeTariff(o.tariff)} · ${cash(o.income)}</b> водителю")
        appendLine("Пассажир ${cash(o.fare)} · удержано ${cash(held)} (${pctOf(held,o.fare)?.let(::pct1) ?: "—"})")
        if(details) {
            appendLine("\n<b>Расчёт заказа</b>")
            appendLine(o.efficiencyLine())
            appendLine("Финансовая сверка: "+if(o.reportVerified) "сошлась" else "не подтверждена")
            appendLine("Цена ${cash(o.cardPrice)}")
            appendLine("Сервис всего ${cash(o.service)}")
            appendLine("  Комиссия Яндекса ${cash(o.serviceCommission)}, в ней НДС ${cash(o.vat)}")
            appendLine("  Доп. услуги ${cash(o.additionalServices)}")
            appendLine("  Режим дохода ${cash(o.confirmedModeFee)}")
            appendLine("Парк ${cash(o.park)} · прочие удержания ${cash(o.other)}, в них налог ${cash(o.tax)}")
            appendLine("Чаевые ${cash(o.tips)} · спрос ${cash(o.surge)}")
            appendLine("Экономия от лояльности ${cash(o.statedLoyaltySaving)}")
            appendLine("\n<b>Время заказа · МСК</b>")
            appendLine("Создан ${o.createdAt?.let(::clockSec) ?: "—"} · принят ${o.recognized["Принят"]?.takeIf { it.matches(Regex("""\d\d:\d\d(:\d\d)?""")) } ?: "—"}")
            appendLine("Выехал ${o.departedAt?.let(::clockSec) ?: "—"} · прибыл ${o.arrivedAt?.let(::clockSec) ?: "—"}")
            appendLine("В пути ${o.pickedAt?.let(::clockSec) ?: "—"} · выполнен ${o.endAt?.let(::clockSec) ?: "—"}")
            appendLine("Подача ${duration(o.pickupSec)} · ожидание ${duration(o.waitSec)}")
        }
        appendLine()
        appendLine("${distance(o.meters?.toLong())} · поездка ${duration(o.durationSec?.toLong())} · всего ${duration(o.workSeconds)}")
        append("${cash(o.workRate)}/ч с подачей и ожиданием · ${cash(o.tripKmRate)}/км")
    }
    return BotPage(text,listOf(if(details) "← К сводке" to "order:${o.id}" else "Подробнее" to "detail:${o.id}")+menu)
}

internal fun State.shiftPage(sh:Shift, now:Long, title:String="Смена"):BotPage {
    val s=stats(sh,now)
    return BotPage(shiftBlock(sh,s,title)+divider+goalBlock(sh,s,now),menu,picture=shiftArt(sh,s,now,title),caption="$title · ${orderCount(s.orders)}\nПосле расходов: ${cash(s.net)}")
}

internal fun State.botPage(action:String, now:Long):BotPage? {
    if(action=="menu") return BotPage("🚕 <b>Мой таксометр</b>\n\nТекущая смена, сохранённые заказы и итоги за период.",menu)
    if(action=="history" || action.startsWith("history:")) {
        val page = if(action=="history") 0 else action.substringAfter(':').toIntOrNull()?.takeIf { it>=0 } ?: return null
        if(orders.isEmpty()) return BotPage("🧾 <b>Заказы</b>\nПока нет сохранённых заказов.",menu)
        val sorted = orders.sortedWith(compareByDescending<Order> { it.endAt ?: it.shotAt ?: Long.MIN_VALUE }.thenByDescending { it.id })
        val last = sorted.lastIndex / 5
        val current = page.coerceAtMost(last)
        val buttons = sorted.drop(current*5).take(5).map { o ->
            val date = (o.endAt ?: o.shotAt)?.let { dateIso(it).substring(5,16) } ?: "Без даты"
            "$date · ${cash(o.income)}" to "order:${o.id}"
        }.toMutableList()
        val receiptCount = buttons.size
        if(current>0) buttons += "‹ Новее" to "history:${current-1}"
        if(current<last) buttons += "Старее ›" to "history:${current+1}"
        buttons += "Меню" to "menu"
        return BotPage("🧾 <b>Заказы · ${orders.size}</b>\nСтраница ${current+1} из ${last+1}. Выберите заказ по времени (МСК) и выплате.",buttons,receiptCount)
    }
    if(action.startsWith("shift:")) return shifts.singleOrNull { it.id==action.substringAfter(':').toLongOrNull() }?.let { shiftPage(it,now) }
    if(action=="shift") return active?.let { shiftPage(it,now) } ?: BotPage("Активной смены нет.",menu)
    if(action.startsWith("detail:") || action.startsWith("order:")) {
        val id=action.substringAfter(':').toLongOrNull() ?: return null
        return orders.singleOrNull { it.id==id }?.let { if(action.startsWith("detail:")) orderPage(it,true).copy(picture=detailArt(it,now),caption="🧾 Детали заказа · ${cash(it.income)}") else { val o=it; shifts.singleOrNull { sh -> sh.id==o.shiftId }?.let { sh -> orderSummary(o,sh,now) } ?: orderPage(o) } } ?: BotPage("Заказ отсутствует в истории.",menu)
    }
    val rolling=when(action) { "days7" -> 7; "days30" -> 30; else -> null }
    val title=rolling?.let { "Последние $it дней" } ?: periods.firstOrNull { it.second==action }?.first ?: return null
    val selected=if(rolling!=null) { val day=java.time.Instant.ofEpochMilli(now).atOffset(java.time.ZoneOffset.ofHours(3)).toLocalDate(); FinancePeriod.CUSTOM.select(this,now,day.minusDays(rolling-1L),day) } else if(action=="closed") shifts.filter { it.end!=null } else FinancePeriod.entries.single { it.key==action }.select(this,now)
    val base=active ?: shifts.maxByOrNull { it.start }
    val norm=base?.let { sh -> sh.historicalBaseline?.let { it to sh.histNormN } ?: histNorm(sh) }
    val totals=finance(selected,now)
    return BotPage(buildString {
        appendLine("📊 <b>Моя статистика · $title</b>")
        appendLine("По началу смены (МСК)")
        totals.rows().forEach { (name,value) -> appendLine("$name · $value") }
        appendLine()
        appendLine("Личная цель текущей смены ${cash(active?.goal)}")
        append("Историческая норма за смену: "+(norm?.let { "${cash(it.first)} по ${it.second} сопоставимым сменам" } ?: "недостаточно истории"))
    },listOf("7 дней" to "days7","30 дней" to "days30")+periods + listOf("Смена" to "shift","Заказы" to "history"),picture=statsArt(selected,now,title),caption="📈 Моя статистика · $title")
}
