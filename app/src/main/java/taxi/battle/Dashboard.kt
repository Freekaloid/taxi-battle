package taxi.battle

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun DashboardCard(modifier: Modifier = Modifier, compact:Boolean=false, content: @Composable ColumnScope.() -> Unit) {
    val shape=RoundedCornerShape(14.dp)
    Column(modifier.background(PANEL,shape).border(1.dp,LINE,shape).padding(horizontal=14.dp,vertical=if(compact) 4.dp else 9.dp),
        verticalArrangement=Arrangement.spacedBy(if(compact) 1.dp else 3.dp),content=content)
}

@Composable
private fun Amount(value: String, color: Color, size: Int) {
    Text(value,color=color,fontSize=size.sp,lineHeight=(size+4).sp,fontWeight=FontWeight.Bold,style=androidx.compose.ui.text.TextStyle(lineHeightStyle=LineHeightStyle(LineHeightStyle.Alignment.Center,LineHeightStyle.Trim.Both)))
}

@Composable
internal fun ReadyDashboard(s: State, now: Long, mode: String, telegram: String, copies: Int,
    start: () -> Unit, details: (Shift) -> Unit) {
    val settings=s.settings
    val goal=if(isWeekend(now)) settings.goalWeekend else settings.goalWeekday
    val draft=Shift(0,null,settings.cars.firstOrNull().orEmpty(),now,null,now+settings.shiftHours*HOUR,false,0,0,goal)
    val norm=s.copy(shifts=s.shifts.filter { s.ordersOf(it).isNotEmpty() }).histNorm(draft)
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            DashboardCard(Modifier.weight(1f).fillMaxHeight()) {
                Note("Личная цель на сегодня")
                Amount(if(goal>0) rub(goal) else "Цель не задана",GOLD,50)
                Note("Плановая смена · ${settings.shiftHours} ч")
                Spacer(Modifier.weight(1f))
                Rule()
                Note("Целевой результат за час")
                Amount(if(goal>0 && settings.shiftHours>0) rub(divR(goal,settings.shiftHours.toLong()))+"/ч" else "—",INK,36)
                Button(start,Modifier.fillMaxWidth().height(50.dp),shape=RoundedCornerShape(12.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=GOLD,contentColor=BG)) {
                    Text("▶  Начать смену",fontWeight=FontWeight.Bold,fontSize=20.sp)
                }
            }
            DashboardCard(Modifier.weight(1f).fillMaxHeight()) {
                Heading("Историческая норма")
                Amount(norm?.let { rub(it.first) } ?: "Нет данных",if(norm==null) DIM else INK,36)
                Note(norm?.let { "По ${it.second} сопоставимым сменам" } ?: "Недостаточно завершённых рабочих смен")
                Spacer(Modifier.height(8.dp))
                Rule()
                Heading("История работы")
                val recent=s.shifts.filter { it.end!=null && !it.test && s.ordersOf(it).isNotEmpty() }.sortedByDescending { it.start }.take(3)
                if(recent.isEmpty()) Note("Пока нет сохранённых поездок")
                recent.forEach { sh -> TextButton({details(sh)}) { Text("${date(sh.start)} · ${rubK(s.stats(sh,now).net)}") } }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            listOf("Помощник" to mode,"Telegram" to telegram,"Резервные копии" to "Копий · $copies").forEach { (label,value) ->
                DashboardCard(Modifier.weight(1f)){ Metric(label,value,size=18.sp) }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
internal fun ActiveDashboard(s: State, sh: Shift, now: Long, select: (Order) -> Unit, actions: @Composable RowScope.() -> Unit) {
    val st=s.stats(sh,now)
    val orders=s.ordersOf(sh)
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(.9f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                DashboardCard(Modifier.fillMaxWidth()) {
                    Note("Результат после расходов")
                    Amount(rub(st.net),if(st.net>=0) GOOD else BAD,43)
                    if(sh.goal>0) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            Amount("Цель ${rub(sh.goal)}",GOLD,17)
                            Note(pct1(st.net*100.0/sh.goal))
                        }
                        LinearProgressIndicator(progress={ (st.net.toFloat()/sh.goal).coerceIn(0f,1f) },
                            modifier=Modifier.fillMaxWidth().height(10.dp),color=GOOD,trackColor=LINE)
                        Note("До цели осталось ${rub(maxOf(0L,sh.goal-st.net))}")
                    } else Note("Цель не задана")

                }
                val metrics=listOf(
                    Triple("Выручка",rub(st.gross),INK),Triple("Выплата",rub(st.income-st.extraIncome),INK),
                    Triple(if(st.fuelActual) "Расходы" else "Расходы · топливо план",rub(st.costs),BAD),Triple("Заказы",st.orders.toString(),INK),
                    Triple("Результат / час",st.netPerHour?.let(::rub) ?: "—",INK),
                    Triple("Пробег поездок",completeSum(orders.map{it.meters?.toLong()})?.takeIf{orders.isNotEmpty()}?.let(::km) ?: "—",INK))
                metrics.chunked(2).forEach { pair ->
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        pair.forEach { (label,value,color) -> DashboardCard(Modifier.weight(1f),compact=true){
                            Text(label,color=DIM,fontSize=13.sp,lineHeight=16.sp)
                            Amount(value,color,20)
                        } }
                    }
                }
            }
            Column(Modifier.weight(1.1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                DashboardCard(Modifier.fillMaxWidth()) {
                    Amount("Заработок за смену",INK,20)
                    val elapsed=now-sh.start
                    val mine=s.curve(sh,elapsed)+ (elapsed.toFloat()/HOUR to s.incomeAt(sh,elapsed))
                    val average=s.avgCurve(sh,elapsed)
                    if(orders.none { it.endAt!=null }) Note("График появится после заказа с известным временем")
                    else LineChart(listOf(Triple("Факт · выплаты",GOOD,mine.map { it.first to it.second/100f }))+
                        listOfNotNull(average.takeIf { it.isNotEmpty() }?.let { points ->
                            Triple("История · выплаты",GOLD,points.map{ it.first to it.second/100f })
                        }),height=88.dp,startTime=sh.start)
                    Note(sh.historicalBaseline?.let { "Историческая норма ${rub(it)} · ${sh.histNormN} смен" } ?: "Для исторической нормы недостаточно данных")
                }
                DashboardCard(Modifier.fillMaxWidth()) {
                    Amount("Последние заказы",INK,20)
                    if(orders.isEmpty()) Note("Сохранённых заказов пока нет")
                    orders.takeLast(3).asReversed().forEach { o ->
                        Row(Modifier.fillMaxWidth().clickable { select(o) }.heightIn(min=27.dp),verticalAlignment=Alignment.CenterVertically) {
                            Note(o.endAt?.let(::clock) ?: "—",Modifier.weight(.65f))
                            Text(o.tariff ?: "—",Modifier.weight(1.4f),fontWeight=FontWeight.Bold)
                            Note(o.meters?.toLong()?.let(::km) ?: "—",Modifier.weight(.65f))
                            Amount(rubK(o.income),GOOD,17)
                        }
                        Rule()
                    }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),content=actions)
    }
}

@Composable
internal fun DashboardPreview() {
    val start=14*HOUR-3*HOUR
    val now=start+332*60_000
    val shift=Shift(1,1,"",start,null,start+12*HOUR,false,0,103000,1100000,histNorm=440000,histNormN=4)
    val orders=(0..13).map { i ->
        val fare=if(i==13) 66000L else if(i==12) 105000L else if(i==0) 94000L else 60000L
        val pay=when(i){13->46455L;12->73087L;11->38240L;10->48818L;else->48040L}
        val meters=when(i){13->5000;12->24000;11->8000;else->8182}
        Order(i+1L,1,fare,fare-pay,0,0,pay,tariff="Комфорт+",meters=meters,
            endAt=start+(if(i>=11) listOf(254,297,324)[i-11] else 22*(i+1))*60_000L)
    }
    val history=(1..4).map { day ->
        val oldStart=start-day*DAY
        Shift(100L+day,null,"",oldStart,oldStart+8*HOUR,oldStart+8*HOUR,false,0,0,shift.goal)
    }
    val historicalOrders=history.flatMap { old -> (1..5).map { hour ->
        Order(old.id*10+hour,old.id,88000,0,0,0,88000,endAt=old.start+hour*HOUR)
    } }
    Column(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            DashboardBrand("Личная аналитика водителя")
            Note("Предпросмотр")
        }
        DashboardTabs(listOf(0 to "Смена",2 to "Заказы",1 to "История",5 to "Аналитика",6 to "Настройки"),0) {}
        ShiftStatus(shift,now) {}
        ActiveDashboard(State(shifts=history+shift,orders=historicalOrders+orders),shift,now,{}) {}
    }
}

@Composable
internal fun DashboardTabs(tabs: List<Pair<Int,String>>, selected: Int, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
        tabs.forEach { (id,label) ->
            val active=id==selected
            val shape=RoundedCornerShape(12.dp)
            Box(Modifier.weight(1f).heightIn(min=44.dp).background(if(active) GOLD.copy(alpha=.20f) else PANEL,shape)
                .border(1.dp,if(active) GOLD else LINE,shape)
                .clickable { select(id) }.padding(horizontal=5.dp,vertical=8.dp),
                contentAlignment=Alignment.Center) {
                Text(label,color=if(active) GOLD else DIM,fontSize=16.sp,fontWeight=FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun DashboardBrand(subtitle:String, modifier:Modifier=Modifier) {
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Canvas(Modifier.size(46.dp,38.dp)) {
            val w=size.width
            val h=size.height
            val roof=androidx.compose.ui.graphics.Path().apply {
                moveTo(w*.16f,h*.52f); lineTo(w*.28f,h*.18f); lineTo(w*.72f,h*.18f)
                lineTo(w*.84f,h*.52f)
            }
            drawPath(roof,GOLD,style=androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
            drawRoundRect(GOLD,Offset(w*.06f,h*.45f),Size(w*.88f,h*.36f),androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
            for (x in listOf(.24f,.76f)) {
                drawCircle(BG,h*.065f,Offset(w*x,h*.59f))
                drawCircle(GOLD,h*.09f,Offset(w*x,h*.82f))
            }
        }
        VerticalDivider(Modifier.height(34.dp),color=LINE)
        Column {
            Amount("Рабство Яндекса",INK,24)
            Note(subtitle)
        }
    }
}

@Composable
internal fun ShiftStatus(shift:Shift,now:Long,edit:()->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=34.dp).clickable(onClick=edit),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
        Text(if(shift.onBreak) "●  Перерыв" else "●  Смена активна",color=if(shift.onBreak) GOLD else GOOD)
        Note("${clock(shift.start)} — ${clock(now)}  ·  ${hm((now-shift.start)/1000)}")
    }
    Rule()
}
