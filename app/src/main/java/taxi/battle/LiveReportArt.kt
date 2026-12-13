package taxi.battle

import taxi.battle.ReportArt.Bar
import taxi.battle.ReportArt.Bars
import taxi.battle.ReportArt.Card
import taxi.battle.ReportArt.Gauge
import taxi.battle.ReportArt.Grid
import taxi.battle.ReportArt.Hero
import taxi.battle.ReportArt.ListRows
import taxi.battle.ReportArt.Metric
import taxi.battle.ReportArt.Plot
import taxi.battle.ReportArt.Point

private fun tone(v:Long)=if(v<0) ReportArt.red else ReportArt.green
private fun hourly(v:Long?)=v?.let { rub(it)+"/ч" } ?: "—"
private fun fuelLabel(st:ShiftStats)=if(!st.fuelActual && st.fuel>0) "Расходы с плановым топливом" else "Расходы"
private fun goal(sh:Shift,st:ShiftStats):Gauge {
    val pct=pctOf(st.net,sh.goal)
    val gap=sh.goal-st.net
    val note=if(gap>0) "Осталось заработать  "+rub(gap) else "Превышение цели  "+rub(-gap)
    return Gauge("Личная цель   "+rub(sh.goal),pct?.let(::pct1) ?: "—",pct?.div(100),if(pct==null) "Цель не задана" else note)
}

internal fun orderArt(o:Order,sh:Shift,st:ShiftStats,now:Long,ordinal:Int,covered:Boolean):Card {
    val planText=goalBlock(sh,st,now,true).replace(Regex("<[^>]+>"),"").lines()
    val rate=planText.firstOrNull { it.startsWith("Нужный темп:") }?.substringAfter(": ") ?: "—"
    val status=planText.last().substringAfter(' ',planText.last())
    val blocks=listOf(Hero("Выплата за заказ",cash(o.income),tone(o.income),"Пассажир  "+cash(o.fare)),
        Gauge("Распределение оплаты",(pctOf(o.held,o.fare)?.let(::pct1) ?: "—")+" удержано",pctOf(o.payout,o.fare)?.div(100),"Выплата без чаевых  "+cash(o.payout)+"    /    Удержания  "+cash(o.held),true),
        Grid(listOf(Metric("Пробег",distance(o.meters?.toLong())),Metric("Полное время",duration(o.workSeconds)),Metric("Выплата за час",hourly(o.workRate)),Metric("Выплата за км",o.tripKmRate?.let { rubK(it)+"/км" } ?: "—"))),
        Hero("Результат смены  ·  "+st.orders+" зак.",cash(st.net),tone(st.net),"Выплаты  "+cash(st.income-st.extraIncome)+"   /   "+fuelLabel(st)+"  "+cash(st.costs)),
        goal(sh,st),Grid(listOf(Metric("Осталось времени",duration(((sh.plannedEnd-(sh.end ?: now))/1000).coerceAtLeast(0))),Metric("Необходимый темп",rate,ReportArt.gold))),
        ListRows("Личный план",listOf(Metric("Статус",status,ReportArt.gold))))
    return Card(safeTariff(o.tariff)+"   /   Заказ №"+ordinal,clock(now),blocks,
        (if(o.reportVerified) "Финансовая сверка сошлась" else "Финансовая сверка не подтверждена")+
        if(covered) "   ·   Покупка смены окупилась" else "")
}
internal fun detailArt(o:Order,now:Long):Card {
    fun fee(k:String,v:Long)=Bar(k,cash(v),v.toDouble(),ReportArt.red)
    val times=listOf("Создан" to o.createdAt,"Выехал" to o.departedAt,"На месте" to o.arrivedAt,"В пути" to o.pickedAt,"Выполнено" to o.endAt)
    return Card("Детали заказа   /   "+safeTariff(o.tariff),clock(now),listOf(
        Hero("Итоговая выплата",cash(o.income),tone(o.income),"Пассажир  "+cash(o.fare)+"   ·   "+distance(o.meters?.toLong())),
        Bars("Удержания   ·   "+cash(o.held),listOf(fee("Сервис",o.service),fee("Парк",o.park),fee("Другие удержания",o.other))),
        ListRows("Детализация",listOf(Metric("Комиссия Яндекса",cash(o.serviceCommission)),Metric("Дополнительные услуги",cash(o.additionalServices)),Metric("НДС внутри комиссии",cash(o.vat)),Metric("Налог внутри удержаний",cash(o.tax)),Metric("Чаевые",cash(o.tips)))),
        ListRows("Хронология заказа",times.map { Metric(it.first,it.second?.let(::clockSec) ?: "—") }),
        Grid(listOf(Metric("Подача",duration(o.pickupSec)),Metric("Ожидание",duration(o.waitSec)),Metric("Поездка",duration(o.durationSec?.toLong())),Metric("Полное время",duration(o.workSeconds))))
    ),if(o.reportVerified) "Финансовая сверка сошлась" else "Сверка не подтверждена")
}

internal fun State.shiftArt(sh:Shift,st:ShiftStats,now:Long,title:String):Card {
    val end=sh.end ?: now
    val os=ordersOf(sh)
    val es=entriesOf(sh)
    val events=mutableListOf<Pair<Long,Long>>()
    for(o in os) o.endAt?.let { events+=it to o.income }
    for(e in es) events+=e.at to if(e.income) e.amount else -e.amount
    var amount= -st.buyCost - if(st.fuelActual) 0 else st.fuel
    val points=mutableListOf(Point(sh.start.toDouble(),amount.toDouble()))
    for((t,v) in events.sortedBy { it.first }) {amount+=v;points+=Point(t.toDouble(),amount.toDouble())}
    points+=Point(end.toDouble(),amount.toDouble())
    val planEnd=minOf(end,sh.plannedEnd)
    val planRatio=(planEnd-sh.start).toDouble()/(sh.plannedEnd-sh.start).coerceAtLeast(1)
    val bucketRows=os.filter { it.endAt!=null }.groupBy { (it.endAt!!+MSK_OFFSET)/(3*HOUR) }.toSortedMap().map { (slot,orders) ->
        val start=slot*3*HOUR-MSK_OFFSET
        val pay=orders.sumOf { it.income }
        Bar(clock(maxOf(start,sh.start))+"–"+clock(minOf(start+3*HOUR,end)),cash(pay),pay.toDouble())
    }
    val blocks=mutableListOf<ReportArt.Block>(Hero("Результат после расходов",cash(st.net),tone(st.net),duration(st.elapsedSec)+"   ·   "+st.orders+" зак."),goal(sh,st),
        Plot("Динамика результата",if(os.any { it.endAt==null }) emptyList() else points,listOf(Point(sh.start.toDouble(),0.0),Point(planEnd.toDouble(),sh.goal*planRatio)),clock(sh.start),clock(end)),
        Grid(listOf(Metric("Выручка",cash(st.gross)),Metric("Выплаты",cash(st.income-st.extraIncome)),Metric("Удержания",cash(st.service+st.park+st.other)),Metric(fuelLabel(st),cash(st.costs)),Metric("Пробег поездок",distance(completeSum(os.map { it.meters?.toLong() }))),Metric("Средний чек",cash(st.avgCheck)),Metric("Результат за час",hourly(st.netPerHour)),Metric("Нужный темп",if(sh.end==null && sh.plannedEnd>end) hourly(rate((sh.goal-st.net).coerceAtLeast(0),HOUR,sh.plannedEnd-end)) else "—"))))
    if(bucketRows.isNotEmpty())blocks+=Bars("Выплаты по интервалам",bucketRows)
    return Card(title,clock(now),blocks,if(sh.bought) "Купленная смена" else "Смена с комиссией")
}

internal fun State.statsArt(selected:List<Shift>,now:Long,title:String):Card {
    val closed=selected.filter { it.end!=null }.sortedBy { it.start }
    val stats=finance(closed,now)
    val values=closed.zip(stats.shifts)
    val eligible=values.filter { it.first.goal>0 }
    val achieved=eligible.count { (sh,st)->st.net>=sh.goal }
    val blocks=mutableListOf<ReportArt.Block>(Hero("Общий результат",if(closed.isEmpty()) "Нет данных" else cash(stats.net),tone(stats.net),"${closed.size} завершённых смен   ·   ${stats.orders.size} заказов"))
    if(closed.isNotEmpty()){
        blocks+=Grid(listOf(Metric("В среднем за смену",cash(rate(stats.net,1,closed.size.toLong()))),Metric("Средний результат за час",hourly(if(stats.shifts.any { it.timeSuspect }) null else rate(stats.net,3600,stats.elapsed))),Metric("Выполнено целей","$achieved из ${eligible.size}"),Metric("Доля успешных смен",pctOf(achieved.toLong(),eligible.size.toLong())?.let(::pct1) ?: "—")))
        blocks+=Plot("Результаты смен",values.mapIndexed { i,v->Point(i.toDouble(),v.second.net.toDouble()) },closed.mapIndexed { i,sh->Point(i.toDouble(),sh.goal.toDouble()) },dateIso(closed.first().start).take(10),dateIso(closed.last().start).take(10),true)
        val buckets=copy(shifts=closed).buckets(null,now)
        blocks+=Bars("Выплата за час работы",buckets.map { b->Bar("%02d–%02d".format(b.idx*3,(b.idx*3+3)%24),hourly(b.perHour),b.perHour?.toDouble()) })
    }
    return Card("Моя статистика   /   $title",clock(now),blocks,if(closed.isEmpty()) "Здесь появятся итоги завершённых смен" else "Цель индивидуальна для каждой смены")
}
