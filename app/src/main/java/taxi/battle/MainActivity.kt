package taxi.battle

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface Dlg {
    data class Start(val bought: Boolean) : Dlg
    data object End : Dlg
    data object EntryForm : Dlg
    data object EditStart : Dlg
    data class OrderForm(val order: Order?, val shiftId: Long, val loose: Loose? = null) : Dlg
    data class Report(val text: String) : Dlg
}

private val TABS = listOf("Смена", "История", "Заказы", "Тарифы", "Комиссии", "Время суток", "Автомобили", "Настройки")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Telegram.start(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = GOLD, onPrimary = Color(0xFF1B1407), background = BG, surface = PANEL, onBackground = INK, onSurface = INK, onSurfaceVariant = DIM, outline = LINE)) {
                Surface(Modifier.fillMaxSize(), color = BG) { App() }
            }
        }
    }
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    val s by Store.state.collectAsState()
    val shift = s.active
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var dlg by remember { mutableStateOf<Dlg?>(null) }

    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(Unit) {
        perms.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.POST_NOTIFICATIONS)
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        )
    }
    LaunchedEffect(shift?.id) { if (shift != null) ctx.startForegroundService(Intent(ctx, WatchService::class.java)) }
    val t = maxOf(now, shift?.start ?: 0)

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
        // Шапка: портрет и название слева, герб по центру, состояние смены справа.
        Box(Modifier.fillMaxWidth().height(68.dp)) {
            Image(painterResource(R.drawable.crest), "Герб", Modifier.align(Alignment.Center).height(60.dp))
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.portrait), null, Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)))
                Text("  Такси Батл", fontFamily = SERIF, fontWeight = FontWeight.Bold, fontSize = 26.sp)
            }
            Text(
                if (shift == null) "Перед сменой"
                else "Смена${shift.number?.let { " №$it" } ?: ""} · ${shift.car} · с ${clock(shift.start)} · ${hm((t - shift.start) / 1000)}" + if (shift.onBreak) " · перерыв" else "",
                Modifier.align(Alignment.CenterEnd).clickable(enabled = shift != null) { dlg = Dlg.EditStart }.padding(vertical = 14.dp), fontSize = 16.sp,
            )
        }
        Rule()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TABS.forEachIndexed { i, name ->
                Column(Modifier.clickable { tab = i }.heightIn(min = 48.dp).padding(horizontal = 14.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(name, color = if (tab == i) GOLD else DIM, fontSize = 16.sp, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal)
                    Box(Modifier.padding(top = 4.dp).height(2.dp).width(36.dp).background(if (tab == i) GOLD else Color.Transparent))
                }
            }
        }
        Rule()
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 16.dp)) {
            when (tab) {
                0 -> if (shift == null) StartPane(s, t) { dlg = it } else ShiftPane(s, shift, t) { dlg = it }
                1 -> HistoryTab(s) { dlg = it }
                2 -> OrdersTab(s) { dlg = it }
                3 -> TariffsTab(s)
                4 -> CommissionTab(s, t)
                5 -> HoursTab(s, t)
                6 -> CarsTab(s)
                else -> SettingsTab(s)
            }
        }
    }

    when (val d = dlg) {
        is Dlg.Start -> StartDialog(s, d.bought) { dlg = null }
        Dlg.End -> shift?.let { EndDialog(s, it) { dlg = null } }
        Dlg.EntryForm -> shift?.let { EntryDialog(it.id) { dlg = null } }
        Dlg.EditStart -> shift?.let { sh ->
            var v by remember { mutableStateOf(clock(sh.start)) }
            var end by remember { mutableStateOf(clock(sh.plannedEnd)) }
            val st = timeOf(v, System.currentTimeMillis())
            FormDialog("Время смены", "Сохранить", st != null, {
                val pe = timeOf(end, st!! + DAY)?.let { if (it <= st) it + DAY else it } ?: (st + s.settings.shiftHours * HOUR)
                Store.updateShift(sh.id) { it.copy(start = st, plannedEnd = pe) }; dlg = null
            }, { dlg = null }) {
                Note("Заказы и расходы смены сохраняются. От начала считаются доход в час и прогноз.")
                Field("Начало, ЧЧ:ММ", v, { v = it }, number = false)
                Field("Плановое окончание, ЧЧ:ММ", end, { end = it }, number = false)
            }
        }
        is Dlg.OrderForm -> OrderDialog(d) { dlg = null }
        is Dlg.Report -> AlertDialog(onDismissRequest = { dlg = null }, containerColor = PANEL, confirmButton = { TextButton({ dlg = null }) { Text("Закрыть", color = GOLD) } },
            text = { Text(d.text, Modifier.verticalScroll(rememberScrollState()), color = INK, fontSize = 15.sp) })
        null -> Unit
    }
}

// ---------- Вкладка «Смена» ----------

@Composable
private fun StartPane(s: State, now: Long, open: (Dlg) -> Unit) {
    val st = s.settings
    val goal = if (isWeekend(now)) st.goalWeekend else st.goalWeekday
    val draft = Shift(0, null, st.cars.first(), now, null, now, false, 0, 0, goal)
    val norm = s.histNorm(draft)
    val best = s.buckets(null, now).filter { it.perHour != null }.maxByOrNull { it.perHour!! }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.weight(1.04f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Eyebrow("План на " + listOf("понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье")[mskDow(now)])
            Text(rub(goal), fontFamily = SERIF, fontSize = 76.sp, lineHeight = 80.sp)
            Note("Цель чистыми за ${st.shiftHours} часов" + if (isWeekend(now)) " · выходной" else "")
            Panel {
                Text(norm?.let { "Историческая норма: ${rub(it.first)} чистыми" } ?: "Исторической нормы пока нет", fontWeight = FontWeight.Bold)
                Note(norm?.let { "Среднее по ${it.second} сопоставимым сменам от 6 часов" } ?: "Нужны завершённые смены от 6 часов — загрузите отчёт парка в настройках.")
                best?.let { Note("Лучшие часы по вашей статистике: ${BUCKETS[it.idx]} · ${rub(it.perHour!!)}/ч") }
            }
            Heading("Начать смену")
            Note("Выберите способ оплаты смены.")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Primary("С комиссией") { open(Dlg.Start(false)) }
                Secondary("Купленная · ${rub(st.buyCost)}") { open(Dlg.Start(true)) }
            }
        }
        Column(Modifier.weight(1f)) { ShiftList(s, 8, open) }
    }
}

@Composable
private fun ShiftPane(s: State, shift: Shift, now: Long, open: (Dlg) -> Unit) {
    val st = s.stats(shift, now)
    val fc = s.forecast(shift, now)
    val os = s.ordersOf(shift)
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1.04f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                Column {
                    Eyebrow("Чистыми за смену" + if (st.preliminary) " · предварительно" else "")
                    Text(rub(st.net), fontFamily = SERIF, fontSize = 76.sp, lineHeight = 80.sp, color = if (st.net < 0) DIM else INK)
                }
                Column(Modifier.padding(bottom = 12.dp)) {
                    Metric("После удержаний", rub(st.income), size = 30.sp)
                    Metric("В час", st.perHour?.let { rub(it) } ?: "—", size = 30.sp)
                }
            }
            Note("Выручка ${rub(st.gross)} · топливо ${rub(st.fuel)}" + (if (st.fuelActual) "" else " (план)") + (if (st.buyCost > 0) " · смена ${rub(st.buyCost)}" else "") + (if (st.otherCosts > 0) " · прочие расходы ${rub(st.otherCosts)}" else ""))

            val status = when { st.timeSuspect -> "Проверьте время начала смены"; fc == null -> "Мало данных для прогноза"; fc.onTrack -> "Идём по плану"; else -> "Отстаём от плана" }
            Panel(if (fc?.onTrack == true) GOOD else WARN) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(status, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(pct1(st.net * 100.0 / shift.goal), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                LinearProgressIndicator(progress = { (st.net.toFloat() / shift.goal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(6.dp), color = GOLD, trackColor = LINE)
                Note("Цель чистыми · ${rub(shift.goal)} · осталось ${rub(maxOf(0L, shift.goal - st.net))}" + (shift.histNorm?.let { " · историческая норма ${rub(it)} по ${shift.histNormN} сменам: ${pct1(st.net * 100.0 / it)}" } ?: ""))
                if (st.timeSuspect) Text("Поездок (${hm(st.rideSec)}) больше, чем длится смена. Нажмите на время смены в шапке и поправьте начало.", color = WARN)
                else if (fc != null) {
                    Text(
                        "Прогноз к ${clock(shift.plannedEnd)} · ${rub(fc.netAtEnd)} чистыми (${pct1(fc.goalPct)})" +
                            (if (!fc.onTrack && fc.needPerHour != null) " · до конца смены нужно ${rub(fc.needPerHour)}/ч" else ""), fontSize = 17.sp,
                    )
                    if (fc.pessNet != null && fc.optNet != null) Note("Сценарии по ${fc.scenarioN} сменам: ${rub(fc.pessNet)} – ${rub(fc.optNet)}" + if (fc.scenarioN < 10) " (условно)" else "")
                } else Note("Прогноз появится после 45 минут смены и двух заказов.")
            }
            Row { Metric("Чистыми / ч", st.netPerHour?.let { rub(it) } ?: "—", Modifier.weight(1f)); Metric("Заказы", "${st.orders}", Modifier.weight(1f)); Metric("Средний чек", st.avgCheck?.let { rub(it) } ?: "—", Modifier.weight(1f)); Metric("Пробег с пасс.", km(st.meters), Modifier.weight(1f)) }
            Row { Metric("С пассажиром", hm(st.rideSec), Modifier.weight(1f)); Metric("Вне поездок", hm(st.outsideSec), Modifier.weight(1f), WARN); Metric("Загрузка", st.loadPct?.let { pct1(it) } ?: "—", Modifier.weight(1f)); Metric("Удержано", st.totalPct?.let { pct1(it) } ?: "—", Modifier.weight(1f)) }
            SplitBar(st.rideSec, st.outsideSec)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Primary("+ Заказ") { open(Dlg.OrderForm(null, shift.id)) }
                Secondary("Расход / доход") { open(Dlg.EntryForm) }
                Secondary(if (shift.onBreak) "Продолжить" else "Перерыв", color = if (shift.onBreak) WARN else INK) { Store.toggleBreak(System.currentTimeMillis()) }
                Secondary("Завершить смену") { open(Dlg.End) }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                val peers = s.peers(shift).size
                val until = maxOf(now, shift.plannedEnd) - shift.start
                val mine = s.curve(shift, now - shift.start).map { it.first to it.second / 100f }
                val avg = s.avgCurve(shift, until).map { it.first to it.second / 100f }
                Heading("Смена против прошлых")
                if (os.any { it.endAt == null }) Note("Заказы без времени (загружены задним числом) на график не попадают.")
                if (avg.isEmpty() && mine.size < 2) Note("График появится после первых заказов. Для сравнения нужны прошлые смены.")
                else LineChart(listOfNotNull(Triple("эта смена", GOLD, mine), if (avg.isEmpty()) null else Triple("среднее по $peers сменам", DIM, avg)), Modifier.padding(top = 6.dp))
                Text(s.comment(shift, now, null), Modifier.padding(vertical = 10.dp), fontSize = 16.sp)
                Rule()
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                    Heading("Журнал заказов"); Note("${os.size} заказов · суммы после удержаний")
                }
            }
            items(s.loose.count { it.shiftId == shift.id }) { i ->
                val l = s.loose.filter { it.shiftId == shift.id }[i]
                Row(Modifier.fillMaxWidth().clickable { open(Dlg.OrderForm(null, shift.id, l)) }.padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column { Text("Детали без суммы · №${l.d.number}", color = WARN); Note("Нажмите, чтобы ввести суммы") }
                    Text(clock(l.at))
                }
            }
            items(os.size) { i -> OrderRow(s, shift, os, os.size - 1 - i, open) }
        }
    }
}

@Composable
private fun OrderRow(s: State, shift: Shift, os: List<Order>, idx: Int, open: (Dlg) -> Unit) {
    val o = os[idx]
    val prevEnd = if (idx == 0) shift.start else os[idx - 1].endAt
    val outside = if (o.startAt != null && prevEnd != null) maxOf(0L, o.startAt!! - prevEnd) / 1000 else null
    Column(Modifier.clickable { open(Dlg.OrderForm(o, shift.id)) }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(o.endAt?.let { clock(it) } ?: "№${idx + 1}", Modifier.width(64.dp), fontSize = 16.sp)
            Column(Modifier.weight(1f)) {
                when {
                    !o.checked -> Text("Проверить суммы", color = WARN, fontSize = 17.sp)
                    !o.hasDetails -> Text("Ожидает данных", color = WARN, fontSize = 17.sp)
                    else -> Text(listOfNotNull(o.tariff, o.meters?.let { km(it.toLong()) }).joinToString(" · ").ifEmpty { "Заказ" }, fontSize = 17.sp)
                }
                Note(listOfNotNull(
                    o.durationSec?.let { "${hm(it)} в пути" }, outside?.let { "вне поездок ${hm(it)}" },
                    if (o.endAt == null) "время неизвестно" else null, if (o.repaired) "запятая восстановлена" else null, if (!o.hasDetails) "нет экрана деталей" else null,
                ).joinToString(" · "))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(rub(o.income), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (o.checked) INK else WARN)
                Note("из ${rub(o.fare)}" + (pctOf(o.fare - o.payout, o.fare)?.let { " · −${pct1(it)}" } ?: ""))
            }
        }
        Rule()
    }
}

// ---------- Остальные вкладки ----------

@Composable
private fun ShiftList(s: State, limit: Int, open: (Dlg) -> Unit) {
    val done = s.shifts.filter { it.end != null }.sortedByDescending { it.start }
    Heading("Прошлые смены")
    Note(s.avgNet { true }?.let { "Среднее за ${it.second} смен от 6 часов · ${rub(it.first)} чистыми" } ?: "Завершённых смен пока нет")
    LazyColumn {
        items(minOf(limit, done.size)) { i ->
            val sh = done[i]; val st = s.stats(sh, sh.end!!)
            Column(Modifier.clickable { open(Dlg.Report(s.finalReport(sh).replace(Regex("<[^>]+>"), ""))) }) {
                Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((sh.number?.let { "№$it · " } ?: "") + date(sh.start) + if (sh.bought) " · купленная" else "", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Note("${st.orders} заказов · ${km(st.meters)} · ${hm(st.elapsedSec)}" + (st.perHour?.let { " · ${rub(it)}/ч" } ?: ""))
                    }
                    Text(rub(st.net), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (st.net >= sh.goal) GOOD else INK)
                }
                Rule()
            }
        }
    }
}

@Composable
private fun HistoryTab(s: State, open: (Dlg) -> Unit) {
    val done = s.shifts.filter { it.end != null && it.end - it.start >= COMPARABLE_MS }.sortedBy { it.start }.takeLast(14)
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading("Чистая прибыль по сменам")
            if (done.isEmpty()) Note("Нужны завершённые смены от 6 часов.")
            else Bars(done.map { date(it.start).substringBefore(',').substringBefore(' ') + "." + (mskMonth(it.start)) }, done.map { s.stats(it, it.end!!).net / 100f }, color = { i, v -> if (v * 100 >= done[i].goal) GOOD else GOLD })
            Note("Зелёные — цель смены закрыта. Расходы прошлых смен из отчёта парка расчётные: плановое топливо и стоимость купленной смены.")
            Heading("Средняя чистая прибыль")
            TableRow(listOf("Смены от 6 часов", "Чистыми", "Смен"), header = true)
            for ((name, f) in listOf<Pair<String, (Shift) -> Boolean>>(
                "Все" to { true }, "Дневные" to { !it.isNight(s.settings) }, "Ночные (с ${s.settings.nightStartHour}:00)" to { it.isNight(s.settings) },
                "С комиссией" to { !it.bought }, "Купленные" to { it.bought }, "Будни" to { !isWeekend(it.start) }, "Выходные" to { isWeekend(it.start) },
            )) s.avgNet(f)?.let { TableRow(listOf(name, rub(it.first), "${it.second}")); Rule() }
        }
        Column(Modifier.weight(1f)) { ShiftList(s, 200, open) }
    }
}

private fun mskMonth(t: Long) = java.text.SimpleDateFormat("MM", java.util.Locale.ROOT).apply { timeZone = MSK }.format(java.util.Date(t))

@Composable
private fun OrdersTab(s: State, open: (Dlg) -> Unit) {
    val shifts = s.shifts.sortedByDescending { it.start }.take(5)
    if (shifts.isEmpty()) { Note("Заказов пока нет."); return }
    LazyColumn {
        for (sh in shifts) {
            val os = s.ordersOf(sh)
            item { Heading((sh.number?.let { "Смена №$it · " } ?: "") + date(sh.start) + " · ${os.size} заказов", Modifier.padding(top = 14.dp)) }
            items(os.size) { i -> OrderRow(s, sh, os, os.size - 1 - i, open) }
        }
    }
}

@Composable
private fun TariffsTab(s: State) {
    var all by rememberSaveable { mutableStateOf(true) }
    val cur = s.active ?: s.shifts.lastOrNull()
    val rows = tariffStats(if (all || cur == null) s.orders else s.ordersOf(cur))
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("Вся история", all) { all = true }; Chip("Последняя смена", !all) { all = false } }
        TableRow(listOf("Тариф", "Заказов", "После удержаний", "Средний чек", "Поездка", "Дистанция", "₽ / км", "₽ / час поездки", "Удержано", "Доля дохода", "Доля времени"), header = true)
        for (r in rows) {
            TableRow(listOf(r.name, "${r.orders}", rub(r.income), rub(r.avgCheck), r.avgDurationSec?.let { mmss(it) } ?: "—", r.avgMeters?.let { km(it.toLong()) } ?: "—",
                r.perKm?.let { rubK(it) } ?: "—", r.perRideHour?.let { rub(it) } ?: "—", r.deductedPct?.let { pct1(it) } ?: "—", r.incomeShare?.let { pct1(it) } ?: "—", r.rideShare?.let { pct1(it) } ?: "—"))
            Rule()
        }
        if (rows.size >= 2) Bars(rows.map { it.name }, rows.map { it.perRideHour?.let { v -> v / 100f } }, height = 180.dp)
        Note("Столбцы — доход за час поездки. Средний чек сам по себе не показывает выгодность тарифа: сравнивайте ₽ за километр и ₽ за час поездки. " +
            "Если включены оба тарифа сразу, ожидание перед заказом нельзя отнести к конкретному тарифу, поэтому оно здесь не учитывается.")
    }
}

@Composable
private fun CommissionTab(s: State, now: Long) {
    val cur = s.active ?: s.shifts.lastOrNull()
    val gross = s.orders.sumOf { it.fare }
    val shifts = s.shifts.filter { s.ordersOf(it).isNotEmpty() }.takeLast(30)
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Фактические удержания")
            Note("Средневзвешенно: сумма удержаний, делённая на сумму стоимости заказов.")
            TableRow(listOf("", "Яндекс", "Парк", "Другие", "Всего", "Заказов"), header = true)
            fun row(name: String, os: List<Order>) {
                val g = os.sumOf { it.fare }
            }
            for ((name, os) in listOf("Вся история" to s.orders, "Обычная комиссия" to s.orders.filter { !it.boughtMode(s.settings) }, "Купленная смена" to s.orders.filter { it.boughtMode(s.settings) },
                "Последняя смена" to (cur?.let { s.ordersOf(it) } ?: emptyList()))) {
                val g = os.sumOf { it.fare }
                if (g == 0L) continue
                TableRow(listOf(name, pct(os.sumOf { it.service } * 100.0 / g), pct(os.sumOf { it.park } * 100.0 / g), pct(os.sumOf { it.other } * 100.0 / g), pct((g - os.sumOf { it.payout }) * 100.0 / g), "${os.size}"))
                Rule()
            }
            if (gross == 0L) Note("Заказов пока нет.")
            Heading("Комиссия Яндекса по сменам", Modifier.padding(top = 10.dp))
            if (shifts.size >= 2) LineChart(listOf(Triple("комиссия и услуги сервиса, %", GOLD, shifts.mapIndexedNotNull { i, sh -> s.stats(sh, sh.end ?: now).servicePct?.let { i.toFloat() to it.toFloat() } })), unit = "%", height = 160.dp)
            Note("По горизонтали — последние ${shifts.size} смен по порядку.")
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Покупка смены или комиссия")
            val mc = cur?.let { s.modeCompare(it) }
            if (cur == null || mc == null) Note("Для сравнения нужно хотя бы по 10 заказов в каждом режиме. Режим заказа определяется по комиссии парка.")
            else Panel(if (mc.saved >= 0) GOOD else WARN) {
                Text((cur.number?.let { "Смена №$it" } ?: date(cur.start)) + " · " + if (cur.bought) "купленная" else "с комиссией", fontWeight = FontWeight.Bold)
                Text("Отдано сервису и парку" + (if (cur.bought) " с покупкой смены" else "") + ": ${rub(mc.actual)}")
                Text("В другом режиме было бы: ${rub(mc.alt)} (расчётно, по ставкам ${mc.n} заказов)")
                Text(if (mc.saved >= 0) "Экономия от выбранного режима: ${rub(mc.saved)}" else "Переплата за выбранный режим: ${rub(-mc.saved)}", color = if (mc.saved >= 0) GOOD else WARN, fontWeight = FontWeight.Bold)
                mc.breakEvenGross?.let { Note("Покупка смены окупается с выручки ${rub(it)} за оплаченный период.") }
            }
            Note("Покупка смены не освобождает от всех удержаний: услуги сервиса продолжают списываться, комиссия парка выше. " +
                "Заказы после окончания оплаченного периода в сравнение не входят.")
        }
    }
}

@Composable
private fun HoursTab(s: State, now: Long) {
    var type by rememberSaveable { mutableIntStateOf(-1) }
    val b = s.buckets(type.takeIf { it >= 0 }, now)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Все дни" to -1, "Будни" to 0, "Пятница" to 1, "Выходные" to 2).forEach { (n, v) -> Chip(n, type == v) { type = v } } }
        Heading("Доход после удержаний за час работы")
        Bars(BUCKETS, b.map { it.perHour?.let { v -> v / 100f } }, color = { _, v -> val top = b.mapNotNull { it.perHour }.maxOrNull() ?: 0; if (v * 100 >= top * 0.9f) GOOD else GOLD })
        TableRow(listOf("Интервал", "Отработано", "Доход", "Заказов", "Средняя выплата", "Загрузка", "₽ / час"), header = true)
        for (x in b) {
            TableRow(listOf(BUCKETS[x.idx], if (x.workedSec > 0) hm(x.workedSec) else "не работал", rub(x.income), "${x.orders}", if (x.orders > 0) rub(x.income / x.orders) else "—",
                x.loadPct?.let { pct1(it) } ?: "—", x.perHour?.let { rub(it) } ?: "—"))
            Rule()
        }
        Note("Учитываются только часы, когда шла смена. Деньги относятся к интервалу завершения заказа, минуты поездки делятся между интервалами. " +
            "Заказы без известного времени сюда не попадают. Тип дня — по началу смены.")
    }
}

@Composable
private fun CarsTab(s: State) {
    val cars = (s.settings.cars + s.shifts.map { it.car }).distinct()
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Сравнение автомобилей")
        TableRow(listOf("Автомобиль", "Смен от 6 ч", "Чистыми за смену", "После удержаний / ч", "Заказов за смену", "₽ / км с пассажиром"), header = true)
        val rows = cars.map { car ->
            val ss = s.shifts.filter { it.car == car && it.end != null && it.end - it.start >= COMPARABLE_MS }
            val sts = ss.map { s.stats(it, it.end!!) }
            val m = sts.sumOf { it.meters }
            car to listOf(car, "${ss.size}", if (ss.isEmpty()) "—" else rub(sts.sumOf { it.net } / ss.size), if (ss.isEmpty()) "—" else rub(sts.sumOf { it.income } * 3600 / sts.sumOf { it.elapsedSec }.coerceAtLeast(1)),
                if (ss.isEmpty()) "—" else "${sts.sumOf { it.orders } / ss.size}", if (m > 0) rubK(sts.sumOf { it.income } * 1000 / m) else "—") to (if (ss.isEmpty()) null else sts.sumOf { it.net } / ss.size / 100f)
        }
        for ((r, _) in rows) { TableRow(r.second); Rule() }
        if (rows.count { it.second != null } >= 2) Bars(rows.map { it.first.first }, rows.map { it.second }, height = 180.dp)
        else Note("Сравнивать пока не с чем: в истории одна машина. Добавьте вторую в настройках и выбирайте её при начале смены.")
    }
}

@Composable
private fun SettingsTab(s: State) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st = s.settings
    var goalD by remember { mutableStateOf(rubField(st.goalWeekday)) }; var goalE by remember { mutableStateOf(rubField(st.goalWeekend)) }
    var buy by remember { mutableStateOf(rubField(st.buyCost)) }; var fuel by remember { mutableStateOf(rubField(st.fuel)) }
    var pb by remember { mutableStateOf(st.parkBoughtPct.toString()) }; var pn by remember { mutableStateOf(st.parkNormalPct.toString()) }
    var night by remember { mutableStateOf(st.nightStartHour.toString()) }; var hours by remember { mutableStateOf(st.shiftHours.toString()) }
    var cars by remember { mutableStateOf(st.cars.joinToString(", ")) }
    var token by remember { mutableStateOf(Telegram.prefs(ctx).getString("token", "").orEmpty()) }
    val tg by Telegram.status.collectAsState()
    val ocr by Store.lastOcr.collectAsState()
    var msg by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) msg = runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            var r: ImportResult? = null
            Store.mutate { cur -> cur.importReport(text, Store::newId).also { r = it }.state }
            r!!.let { "Отчёт загружен: уточнено заказов ${it.updated}, добавлено ${it.added}, новых смен ${it.newShifts}, компенсаций за отмену ${it.compensations}. Без данных об удержаниях пропущено: ${it.skipped}." }
        }.getOrElse { "Не удалось прочитать файл: $it" }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) msg = runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(Store.fullJson().toByteArray()) }; "История сохранена в файл." }.getOrElse { "Не удалось сохранить: $it" }
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Цели и расходы")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Цель в будни, ₽ чистыми", goalD, { goalD = it }, Modifier.weight(1f)); Field("Цель в выходные, ₽", goalE, { goalE = it }, Modifier.weight(1f)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Покупка смены, ₽", buy, { buy = it }, Modifier.weight(1f)); Field("Топливо на смену (план), ₽", fuel, { fuel = it }, Modifier.weight(1f)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Парк при купленной смене, %", pb, { pb = it }, Modifier.weight(1f)); Field("Парк при комиссии, %", pn, { pn = it }, Modifier.weight(1f)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Ночная смена начинается с, час", night, { night = it }, Modifier.weight(1f)); Field("Длительность смены, часов", hours, { hours = it }, Modifier.weight(1f)) }
            Field("Автомобили через запятую", cars, { cars = it }, Modifier.fillMaxWidth(), number = false)
            Primary("Сохранить настройки") {
                Store.mutate {
                    it.copy(settings = st.copy(
                        goalWeekday = kopOf(goalD) ?: st.goalWeekday, goalWeekend = kopOf(goalE) ?: st.goalWeekend, buyCost = kopOf(buy) ?: st.buyCost, fuel = kopOf(fuel) ?: st.fuel,
                        parkBoughtPct = pb.replace(',', '.').toDoubleOrNull() ?: st.parkBoughtPct, parkNormalPct = pn.replace(',', '.').toDoubleOrNull() ?: st.parkNormalPct,
                        nightStartHour = night.toIntOrNull()?.coerceIn(0, 23) ?: st.nightStartHour, shiftHours = hours.toIntOrNull()?.coerceIn(1, 24) ?: st.shiftHours,
                        cars = cars.split(',').map { c -> c.trim() }.filter { c -> c.isNotEmpty() }.ifEmpty { st.cars },
                    ))
                }
                msg = "Настройки сохранены. Цель и норма уже идущей смены не меняются."
            }
            if (msg.isNotEmpty()) Note(msg, color = GOOD)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Telegram")
            Field("Токен бота (от @BotFather)", token, { token = it.trim() }, Modifier.fillMaxWidth(), number = false)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Secondary("Подключить") { scope.launch(Dispatchers.IO) { Telegram.connect(ctx, token) } }
                Secondary("Отправить выгрузку в Telegram") { Telegram.sendExport(); msg = "Файлы поставлены в очередь отправки." }
            }
            if (tg.isNotEmpty()) Note(tg)
            Note("Бот отвечает на /status, /last, /report, /history, /compare, /export, пока приложение запущено.")
            Heading("Данные", Modifier.padding(top = 10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Secondary("Загрузить отчёт парка (CSV)") { picker.launch("*/*") }
                Secondary("Сохранить историю в файл") { saver.launch("taxi-battle-history.json") }
            }
            Note("Отчёт парка уточняет реальное время заказов по номеру, добавляет прошлые смены, чаевые и оплаченные отмены. Повторная загрузка ничего не дублирует.")
            Heading("Последний скриншот", Modifier.padding(top = 10.dp))
            Note(ocr.ifEmpty { "В этом запуске скриншотов не было." })
        }
    }
}

// ---------- Диалоги ----------

@Composable
private fun StartDialog(s: State, bought: Boolean, close: () -> Unit) {
    val st = s.settings
    val now = remember { System.currentTimeMillis() }
    var car by remember { mutableStateOf(s.shifts.lastOrNull { !it.imported }?.car?.takeIf { it in st.cars } ?: st.cars.first()) }
    var start by remember { mutableStateOf(clock(now)) }
    var hours by remember { mutableStateOf(st.shiftHours.toString()) }
    var odo by remember { mutableStateOf("") }
    var fuel by remember { mutableStateOf(rubField(st.fuel)) }
    var buy by remember { mutableStateOf(rubField(st.buyCost)) }
    val t = timeOf(start, now + 5 * 60_000)
    val h = hours.replace(',', '.').toDoubleOrNull()
    FormDialog(if (bought) "Купленная смена" else "Смена с комиссией", "Начать смену", t != null && h != null && h > 0, {
        Store.startShift(car, t!!, bought, if (bought) kopOf(buy) ?: st.buyCost else 0, t + (h!! * HOUR).toLong(), kopOf(fuel) ?: st.fuel, odo.toIntOrNull()); close()
    }, close) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { st.cars.forEach { c -> Chip(c, car == c) { car = c } } }
        Field("Начало, ЧЧ:ММ", start, { start = it }, number = false)
        Field("Планируемая длительность, часов", hours, { hours = it })
        Field("Одометр на начало, км (необязательно)", odo, { odo = it })
        Field("Топливо по плану, ₽", fuel, { fuel = it })
        if (bought) Field("Стоимость смены, ₽", buy, { buy = it })
        Note("Цель: ${rub(if (isWeekend(t ?: now)) st.goalWeekend else st.goalWeekday)} чистыми. Историческая норма фиксируется при старте.")
    }
}

@Composable
private fun EndDialog(s: State, shift: Shift, close: () -> Unit) {
    val now = remember { System.currentTimeMillis() }
    val st = s.stats(shift, now)
    var end by remember { mutableStateOf(clock(now)) }
    var odo by remember { mutableStateOf("") }
    var fuel by remember { mutableStateOf("") }
    val t = timeOf(end, now + 60_000)?.takeIf { it > shift.start }
    FormDialog("Завершить смену?", "Завершить", t != null, {
        kopOf(fuel)?.takeIf { it > 0 }?.let { Store.addEntry(shift.id, FUEL, it, false) }
        val after = Store.updateShift(shift.id) { it.copy(end = t, odoEnd = odo.toIntOrNull() ?: it.odoEnd, breaks = it.breaks.map { b -> if (b.to == null) b.copy(to = t) else b }) }
        after.shifts.firstOrNull { it.id == shift.id }?.let { Telegram.send(after.finalReport(it)) }
        Telegram.sendFile("taxi-battle-history.json", Store.fullJson(after))
        close()
    }, close) {
        Text("Чистыми ${rub(st.net)} из ${rub(shift.goal)} · ${st.orders} заказов · ${hm(st.elapsedSec)}")
        Field("Окончание, ЧЧ:ММ", end, { end = it }, number = false)
        Field("Топливо фактически, ₽ (пусто — оставить план ${rub(st.fuel)})", fuel, { fuel = it })
        Field("Одометр на конец, км (необязательно)", odo, { odo = it })
        Note("Итоговый отчёт и файл с историей уйдут в Telegram.")
    }
}

@Composable
private fun EntryDialog(shiftId: Long, close: () -> Unit) {
    var income by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(FUEL) }
    var amount by remember { mutableStateOf("") }
    val kinds = if (income) listOf("Чаевые", "Компенсация за отмену", "Бонус", "Другой доход") else listOf(FUEL, "Мойка", "Платная дорога", "Парковка", "Аренда", "Другой расход")
    val a = kopOf(amount)?.takeIf { it > 0 }
    FormDialog("Расход или доход", "Добавить", a != null, { Store.addEntry(shiftId, kind, a!!, income); close() }, close) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("Расход", !income) { income = false; kind = FUEL }; Chip("Доход", income) { income = true; kind = "Чаевые" } }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { kinds.forEach { k -> Chip(k, kind == k) { kind = k } } }
        Field("Сумма, ₽", amount, { amount = it })
        if (!income) Note("Фактическое топливо заменяет плановое в расчёте чистой прибыли.")
    }
}

@Composable
private fun OrderDialog(d: Dlg.OrderForm, close: () -> Unit) {
    val o = d.order
    val det = d.loose?.d
    var fare by remember { mutableStateOf(rubField(o?.fare)) }; var service by remember { mutableStateOf(rubField(o?.service)) }
    var park by remember { mutableStateOf(rubField(o?.park)) }; var other by remember { mutableStateOf(rubField(o?.other)) }
    var payout by remember { mutableStateOf(rubField(o?.payout)) }; var tips by remember { mutableStateOf(rubField(o?.tips?.takeIf { it > 0 })) }
    var number by remember { mutableStateOf(o?.number ?: det?.number ?: "") }
    var tariff by remember { mutableStateOf(o?.tariff ?: det?.tariff ?: "") }
    var kmv by remember { mutableStateOf((o?.meters ?: det?.meters)?.let { (it / 1000.0).toString().removeSuffix(".0") } ?: "") }
    var dur by remember { mutableStateOf((o?.durationSec ?: det?.durationSec)?.let { mmss(it) } ?: "") }
    var end by remember { mutableStateOf(o?.endAt?.let { clock(it) } ?: "") }
    val f = kopOf(fare); val p = kopOf(payout)
    val sv = kopOf(service) ?: 0; val pk = kopOf(park) ?: 0; val ot = kopOf(other) ?: 0
    val mismatch = f != null && p != null && kotlin.math.abs(f - sv - pk - ot - p) > EPS
    val durSec = Regex("""^(\d+)[:.](\d{2})$""").find(dur.trim())?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() } ?: dur.trim().toIntOrNull()?.let { it * 60 }
    FormDialog(if (o == null) "Новый заказ" else "Заказ", "Сохранить", f != null && p != null, {
        val now = System.currentTimeMillis()
        val t = timeOf(end, now + 60_000)
        Store.mutate { s ->
            val saved = (o ?: Order(Store.newId(), d.shiftId, 0, 0, 0, 0, 0, source = "manual")).copy(
                fare = f!!, service = sv, park = pk, other = ot, payout = p!!, tips = kopOf(tips) ?: 0,
                number = number.trim().ifEmpty { null }, tariff = tariff.trim().ifEmpty { null }, meters = kmv.replace(',', '.').toDoubleOrNull()?.let { (it * 1000).toInt() }, durationSec = durSec,
                endAt = t ?: o?.endAt, timeSource = if (t != null && t != o?.endAt) TimeSource.MANUAL else o?.timeSource ?: TimeSource.UNKNOWN,
                checked = !mismatch, edited = true,   // человек посмотрел; если суммы всё равно не сходятся — пометка остаётся
            )
            s.copy(orders = if (o == null) s.orders + saved else s.orders.map { if (it.id == saved.id) saved else it }, loose = s.loose.filter { it.id != d.loose?.id })
        }
        close()
    }, close, extra = {
        if (o != null) TextButton({ Store.deleteOrder(o.id); close() }) { Text("Удалить", color = BAD) }
        if (d.loose != null) TextButton({ Store.dropLoose(d.loose.id); close() }) { Text("Убрать детали", color = BAD) }
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Оплата от пассажира", fare, { fare = it }, Modifier.weight(1f)); Field("Итого", payout, { payout = it }, Modifier.weight(1f)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Комиссия сервиса", service, { service = it }, Modifier.weight(1f)); Field("Комиссия парка", park, { park = it }, Modifier.weight(1f)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Другие удержания", other, { other = it }, Modifier.weight(1f)); Field("Чаевые", tips, { tips = it }, Modifier.weight(1f)) }
        if (mismatch) Text("Оплата минус удержания не равна «Итого»: заказ останется с пометкой «проверить».", color = WARN)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Номер заказа", number, { number = it }, Modifier.weight(1f)); Field("Тариф", tariff, { tariff = it }, Modifier.weight(1f), number = false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Пробег, км", kmv, { kmv = it }, Modifier.weight(1f)); Field("Длительность, мм:сс", dur, { dur = it }, Modifier.weight(1f), number = false) }
        Field("Время завершения, ЧЧ:ММ (пусто — неизвестно)", end, { end = it }, number = false)
        if (o?.repaired == true) Note("Запятая в одной из сумм восстановлена распознаванием по контрольной сумме.")
    }
}
