package taxi.battle

import java.util.Locale

internal data class BotPage(val text: String, val buttons: List<Pair<String,String>>, val fullWidthRows: Int = 0)
private val menu = listOf("Смена" to "shift", "Статистика" to "today", "Заказы" to "history")
private val periods = FinancePeriod.entries.filter { it !in listOf(FinancePeriod.SHIFT,FinancePeriod.CUSTOM) }.map { it.title to it.key } + ("Завершённые" to "closed")
private fun cash(value: Long?) = value?.let(::rubK) ?: "—"
private fun distance(m: Long?) = m?.let { java.math.BigDecimal.valueOf(it,3).stripTrailingZeros().toPlainString().replace('.',',')+" км" } ?: "—"
private fun duration(s: Long?) = s?.takeIf { it>=0 }?.let { "%d:%02d:%02d".format(Locale.ROOT,it/3600,it/60%60,it%60) } ?: "—"
private fun safeTariff(value:String?) = value?.takeIf { it in listOf("Эконом","Комфорт","Комфорт+","Комфорт плюс","Бизнес","Business","Premier","Детский","Минивэн","Грузовой","Доставка","Курьер","Вместе","Межгород") } ?: "—"
internal val Order.reportVerified get() = checked && !repaired && kotlin.math.abs(fare-held-payout)<=EPS &&
    (finalPayout==null || kotlin.math.abs(finalPayout-income)<=EPS)

private fun goalBlock(sh:Shift, st:ShiftStats, now:Long):String = buildString {
    appendLine("🎯 <b>ЦЕЛЬ · "+cash(sh.goal)+"</b>")
    if(sh.goal<=0) { append("Цель не задана"); return@buildString }
    val percent=100.0*st.net/sh.goal
    val bars=(percent/10).toInt().coerceIn(0,10)
    appendLine("█".repeat(bars)+"░".repeat(10-bars)+" "+pct1(percent))
    val gap=sh.goal-st.net
    if(gap<=0) { append("Цель выполнена · превышение "+cash(-gap)); return@buildString }
    append("Осталось: "+cash(gap))
    val left=sh.plannedEnd-now
    if(sh.end==null && left>0) {
        appendLine()
        appendLine("До конца плана: "+hm(left/1000))
        append("Необходимый темп: "+rub(Math.round(gap.toDouble()*HOUR/left))+"/ч")
    } else append(if(sh.end==null) " · плановое время закончилось" else " · цель не выполнена")
}

private fun State.shiftBlock(sh:Shift, st:ShiftStats, title:String, showHeld:Boolean):String = buildString {
    appendLine("📊 <b>"+title+" · "+hm(st.elapsedSec)+"</b>")
    appendLine("Выручка: "+cash(st.gross))
    if(showHeld) appendLine("Удержания: "+cash(st.service+st.park+st.other))
    appendLine("После удержаний: "+cash(st.income-st.extraIncome))
    if(st.extraIncome!=0L) appendLine("Прочие доходы: "+cash(st.extraIncome))
    appendLine("Расходы: "+cash(-st.costs)+if(!st.fuelActual && st.fuel>0) " (топливо по плану)" else "")
    appendLine("<b>Результат: "+cash(st.net)+"</b>")
    val meters=completeSum(ordersOf(sh).map { it.meters?.toLong() })
    appendLine("Заказов: "+st.orders+" · "+distance(meters))
    append((st.netPerHour?.let(::rub) ?: "—")+"/ч после расходов")
}

internal fun State.orderSummary(o:Order,sh:Shift,now:Long):BotPage {
    val st=stats(sh,now)
    val hold=pctOf(o.held,o.fare)?.let { String.format(Locale.ROOT,"%.2f",it).replace('.',',')+"%" } ?: "—"
    val body=buildString {
        appendLine("✅ <b>ЗАКАЗ УЧТЁН · "+safeTariff(o.tariff)+"</b>")
        appendLine("<b>"+(if(o.income>0) "+" else "")+cash(o.income)+"</b>")
        appendLine("Пассажир "+cash(o.fare)+" · удержано "+hold)
        appendLine(distance(o.meters?.toLong())+" · "+duration(o.workSeconds)+" с подачей")
        appendLine((o.workRate?.let(::rub) ?: "—")+"/ч · "+cash(o.tripKmRate)+"/км")
        appendLine("━━━━━━━━━━━━")
        appendLine(shiftBlock(sh,st,"СМЕНА",false))
        appendLine("━━━━━━━━━━━━")
        append(goalBlock(sh,st,now))
    }
    return BotPage(body,listOf("🧾 Подробнее" to "detail:"+o.id,"📊 Смена" to "shift:"+sh.id,"📈 Моя статистика" to "today"))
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
    return BotPage(shiftBlock(sh,s,title,true)+"\n━━━━━━━━━━━━\n"+goalBlock(sh,s,now),menu)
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
        return orders.singleOrNull { it.id==id }?.let { if(action.startsWith("detail:")) orderPage(it,true) else { val o=it; shifts.singleOrNull { sh -> sh.id==o.shiftId }?.let { sh -> orderSummary(o,sh,now) } ?: orderPage(o) } } ?: BotPage("Заказ отсутствует в истории.",menu)
    }
    val title=periods.firstOrNull { it.second==action }?.first ?: return null
    val selected=if(action=="closed") shifts.filter { it.end!=null } else FinancePeriod.entries.single { it.key==action }.select(this,now)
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
    },periods + listOf("Смена" to "shift","Заказы" to "history"))
}
