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
    Column(modifier.background(PANEL,shape).border(1.dp,LINE,shape).padding(horizontal=14.dp,vertical=if(compact) 3.dp else 6.dp),
        verticalArrangement=if(compact) Arrangement.spacedBy(2.dp,Alignment.CenterVertically) else Arrangement.spacedBy(1.dp),content=content)
}

@Composable
private fun Amount(value: String, color: Color, size: Int) {
    Text(value,color=color,fontSize=size.sp,lineHeight=(size+4).sp,fontWeight=FontWeight.ExtraBold,style=androidx.compose.ui.text.TextStyle(lineHeightStyle=LineHeightStyle(LineHeightStyle.Alignment.Center,LineHeightStyle.Trim.Both)))
}

@Composable
internal fun ShiftDashboard(s: State, sh: Shift?, now: Long, select: (Order) -> Unit) {
    val st=sh?.let { s.stats(it,now) }
    val net=st?.net ?: 0L
    val goal=sh?.goal ?: if(isWeekend(now)) s.settings.goalWeekend else s.settings.goalWeekday
    val orders=sh?.let { s.ordersOf(it) }.orEmpty()
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(.9f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                DashboardCard(Modifier.fillMaxWidth().weight(3.2f)) {
                    Note("Результат после расходов")
                    Amount(rub(net),if(net>=0) GOOD else BAD,53)
                    if(goal>0) {
                        Spacer(Modifier.weight(1f))
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            Amount("Цель ${rub(goal)}",GOLD,17)
                            Note(pct1(net*100.0/goal))
                        }
                        Box(Modifier.fillMaxWidth().height(10.dp).background(LINE,RoundedCornerShape(50))) {
                            if(net>0) Box(Modifier.fillMaxHeight().fillMaxWidth((net.toFloat()/goal).coerceAtMost(1f))
                                .background(GOOD,RoundedCornerShape(50)))
                        }
                        Note("До цели осталось ${rub(maxOf(0L,goal-net))}")
                    } else Note("Цель не задана")

                }
                val metrics=listOf(
                    Triple("Выручка",rub(st?.gross ?: 0),INK),Triple("Выплата",rub(st?.let { it.income-it.extraIncome } ?: 0),INK),
                    Triple("Расходы",rub(st?.costs ?: 0),BAD),Triple("Заказы",orders.size.toString(),INK),
                    Triple("Результат / час",st?.netPerHour?.let(::rub) ?: "—",INK),
                    Triple("Пробег поездок",completeSum(orders.map{it.meters?.toLong()})?.takeIf{orders.isNotEmpty()}?.let(::km) ?: "—",INK))
                metrics.chunked(2).forEach { pair ->
                    Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        pair.forEach { (label,value,color) -> DashboardCard(Modifier.weight(1f).fillMaxHeight(),compact=true){
                            Text(label,color=DIM,fontSize=13.sp,lineHeight=16.sp)
                            Amount(value,color,25)
                        } }
                    }
                }
            }
            Column(Modifier.weight(1.1f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                DashboardCard(Modifier.fillMaxWidth().weight(1.3f)) {
                    Amount("Заработок за смену",INK,20)
                    if(sh==null || orders.none { it.endAt!=null }) {
                        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
                            Canvas(Modifier.fillMaxSize().padding(12.dp)) {
                                val dash=androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f,8f))
                                for(i in 0..3) {
                                    val y=size.height*i/3
                                    drawLine(LINE,Offset(0f,y),Offset(size.width,y),pathEffect=dash)
                                }
                                drawLine(DIM,Offset.Zero,Offset(0f,size.height))
                            }
                            Note(if(sh==null) "Начните смену" else "Пока нет данных о заработке")
                        }
                    } else {
                    val elapsed=now-sh.start
                    val mine=s.curve(sh,elapsed)+ (elapsed.toFloat()/HOUR to s.incomeAt(sh,elapsed))
                    val average=s.avgCurve(sh,elapsed)
                    LineChart(listOf(Triple("Факт · выплаты",GOOD,mine.map { it.first to it.second/100f }))+
                        listOfNotNull(average.takeIf { it.isNotEmpty() }?.let { points ->
                            Triple("История · выплаты",GOLD,points.map{ it.first to it.second/100f })
                        }),height=100.dp,startTime=sh.start)
                    }
                }
                DashboardCard(Modifier.fillMaxWidth().weight(1f)) {
                    Amount("Последние заказы",INK,20)
                    if(orders.isEmpty()) Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.Center,
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        Text("☷",color=DIM,fontSize=20.sp)
                        Text("Пока нет заказов текущей смены",color=INK,fontWeight=FontWeight.Medium)
                        Text("Здесь появятся ваши завершённые поездки",color=DIM,fontSize=13.sp)
                    } else Row(Modifier.fillMaxWidth()) {
                        listOf("Время" to .65f,"Тариф" to 1.4f,"Пробег" to .65f,"Выплата" to .8f).forEach { (label,width) ->
                            Text(label,Modifier.weight(width),fontSize=12.sp,color=DIM)
                        }
                    }
                    orders.takeLast(3).asReversed().forEach { o ->
                        Row(Modifier.fillMaxWidth().clickable { select(o) }.heightIn(min=27.dp),verticalAlignment=Alignment.CenterVertically) {
                            Note(o.endAt?.let(::clock) ?: "—",Modifier.weight(.65f))
                            Text(o.tariff ?: "—",Modifier.weight(1.4f),fontWeight=FontWeight.Bold)
                            Note(o.meters?.toLong()?.let(::km) ?: "—",Modifier.weight(.65f))
                            Box(Modifier.weight(.8f),contentAlignment=Alignment.CenterEnd) { Amount(rubK(o.income),GOOD,17) }
                        }
                        Rule()
                    }
                }
            }
        }
    }
}

@Composable
internal fun DashboardTabs(tabs: List<Pair<Int,String>>, selected: Int, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(PANEL,RoundedCornerShape(12.dp)).border(1.dp,LINE,RoundedCornerShape(12.dp)).padding(2.dp)) {
        tabs.forEach { (id,label) ->
            val active=id==selected
            val shape=RoundedCornerShape(12.dp)
            Box(Modifier.weight(1f).heightIn(min=44.dp).background(if(active) androidx.compose.ui.graphics.lerp(PANEL,GOLD,.14f) else PANEL,shape)
                .then(if(active) Modifier.border(1.dp,GOLD,shape) else Modifier)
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

private val dashboardTabs = listOf(0 to "Смена",2 to "Заказы",1 to "История",5 to "Аналитика",6 to "Настройки")

@Composable
internal fun DashboardShell(shift:Shift?, now:Long, tab:Int, select:(Int)->Unit, edit:()->Unit,
    headerActions:@Composable RowScope.()->Unit, content:@Composable ()->Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            DashboardBrand("Личная аналитика водителя",Modifier.weight(1f))
            TextButton({select(6)}) { Text("⚙",fontSize=24.sp,color=DIM) }
            headerActions()
        }
        DashboardTabs(dashboardTabs,if(tab in 3..4) 5 else tab,select)
        if(tab==0) {
            if(shift!=null) ShiftStatus(shift,now,edit) else {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    Note("●  Смена не открыта")
                    Button(onClick=edit, shape=RoundedCornerShape(14.dp), colors=ButtonDefaults.buttonColors(containerColor=GOLD,contentColor=BG)) { Text("▶   Начать смену",fontWeight=FontWeight.SemiBold) }
                }
                Rule()
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top=8.dp)) { content() }
    }
}
