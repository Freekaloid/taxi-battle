package taxi.battle

import org.json.JSONObject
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

private val TABS = listOf("Смена", "История", "Заказы", "Тарифы", "Комиссии", "Аналитика", "Настройки")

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
        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Рабство Яндекса", fontFamily = SERIF, fontWeight = FontWeight.Bold, fontSize = 25.sp)
                Note(if (shift == null) "Смена не открыта" else
                    "${if (shift.onBreak) "Перерыв" else "Смена открыта"} · с ${clock(shift.start)} · ${hm((t-shift.start)/1000)} · ${if (shift.bought) "Купленная смена" else "С комиссией"}",
                    Modifier.clickable(enabled = shift != null) { dlg = Dlg.EditStart })
            }
            val preview by AutoService.preview.collectAsState()
            preview?.review?.let { review ->
                Secondary("Предпросмотр сбора") { dlg = Dlg.Report(review.display()) }
            }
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
    val done = s.shifts.filter { it.end != null }
    val last = done.maxByOrNull { it.end!! }
    val full = done.filter { it.end!! - it.start >= COMPARABLE_MS }
    val top = full.maxByOrNull { s.stats(it, it.end!!).net }
    val sameDay = s.avgNet { mskDow(it.start) == mskDow(now) }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.weight(1.04f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Только что закрытая смена: итог прямо на главном экране, а не только в Telegram.
            if (last != null && now - last.end!! < 12 * HOUR) ShiftSummary(s, last, open)
            Eyebrow("План на " + listOf("понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье")[mskDow(now)])
            Text(rub(goal), fontFamily = SERIF, fontSize = 54.sp, lineHeight = 60.sp)
            Note("Цель чистыми за ${st.shiftHours} часов" + if (isWeekend(now)) " · выходной" else "")
            Panel {
                Text(norm?.let { "Историческая норма: ${rub(it.first)} чистыми" } ?: "Исторической нормы пока нет", fontWeight = FontWeight.Bold)
                Note(norm?.let { "Среднее по ${it.second} сопоставимым сменам от 6 часов" } ?: "Нужны завершённые смены от 6 часов — загрузите отчёт парка в настройках.")
                sameDay?.let { Note("По ${listOf("понедельникам", "вторникам", "средам", "четвергам", "пятницам", "субботам", "воскресеньям")[mskDow(now)]} в среднем ${rub(it.first)} (${it.second} ${if (it.second == 1) "смена" else "смен"})") }
                best?.let { Note("Лучшие часы по вашей статистике: ${BUCKETS[it.idx]} · ${rub(it.perHour!!)}/ч") }
                last?.let { l -> Note("Последняя смена: ${date(l.start)} · ${rub(s.stats(l, l.end!!).net)} чистыми") }
                top?.let { t -> Note("Лучший результат: ${date(t.start)} · ${rub(s.stats(t, t.end!!).net)} чистыми") }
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

/** Итог завершённой смены: деньги, темп, цель и норма, место среди прошлых смен. */
@Composable
private fun ShiftSummary(s: State, sh: Shift, open: (Dlg) -> Unit) {
    val st = s.stats(sh, sh.end!!)
    val r = s.rank(sh)
    val hit = st.net >= sh.goal
    Panel(if (hit) GOOD else WARN) {
        Eyebrow("Итог смены" + (sh.number?.let { " №$it" } ?: "") + " · ${clock(sh.start)}–${clock(sh.end!!)}")
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column {
                Text(rub(st.net), fontFamily = SERIF, fontSize = 48.sp, lineHeight = 52.sp)
                Note("после учтённых расходов" + if (st.preliminary) " · топливо плановое" else "")
            }
            Metric("После удержаний", rub(st.income))
            Metric("В час", st.perHour?.let { rub(it) } ?: "—")
            Metric("Заказов", "${st.orders}")
        }
        Text(
            (if (hit) "Цель закрыта: " else "Цель не закрыта: ") + "${pct1(st.net * 100.0 / sh.goal)} от ${rub(sh.goal)}" +
                (sh.historicalBaseline?.let { " · норма ${rub(it)} по ${sh.histNormN} сменам — ${if (st.net >= it) "выше" else "ниже"} на ${rub(kotlin.math.abs(st.net - it))}" } ?: ""),
            fontWeight = FontWeight.Bold, color = if (hit) GOOD else WARN,
        )
        Note("${hm(st.elapsedSec)} на линии · ${km(st.meters)} с пассажирами" + (st.odoKm?.let { " · $it км по одометру" } ?: "") +
            (st.loadPct?.let { " · загрузка ${pct1(it)}" } ?: "") + " · удержано ${st.totalPct?.let { pct1(it) } ?: "—"}")
        r?.let { Note("Место среди ${it.of} смен от 6 часов: ${it.byNet}-е по чистой прибыли, ${it.byRate}-е по доходу в час.") }
        Row { Secondary("Подробный отчёт") { open(Dlg.Report(s.finalReport(sh).replace(Regex("<[^>]+>"), ""))) } }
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
                    Eyebrow("После учтённых расходов" + if (st.preliminary) " · предварительно" else "")
                    Text(rub(st.net), fontFamily = SERIF, fontSize = 76.sp, lineHeight = 80.sp, color = if (st.net < 0) DIM else INK)
                }
                Column(Modifier.padding(bottom = 12.dp)) {
                    Metric("После удержаний", rub(st.income), size = 30.sp)
                    Metric("В час", st.perHour?.let { rub(it) } ?: "—", size = 30.sp)
                }
            }
            Panel(GOLD) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Metric("Выручка",rubK(st.gross),Modifier.weight(1f),GOOD)
                    Metric("Учтённые расходы",rubK(st.costs),Modifier.weight(1f),BAD)
                    Metric("Общий пробег",st.odoKm?.let { "$it км" } ?: "—",Modifier.weight(1f))
                }
            }
            Note("Выручка ${rub(st.gross)} · топливо ${rub(st.fuel)}" + (if (st.fuelActual) "" else " (план)") + (if (st.buyCost > 0) " · смена ${rub(st.buyCost)}" else "") + (if (st.otherCosts > 0) " · прочие расходы ${rub(st.otherCosts)}" else ""))

            fun knownAmounts(values: List<Long?>): String {
                val known = values.filterNotNull()
                return if(known.isEmpty()) "—" else rubK(known.sum()) + if(known.size < values.size) " (частично)" else ""
            }
            Note("Сервис ${rubK(st.service)} · парк ${rubK(st.park)} · налог ${knownAmounts(os.map { it.tax })} · чаевые по заказам ${knownAmounts(os.map { it.tips })}")
            val status = when { st.timeSuspect -> "Проверьте время начала смены"; fc == null -> "Мало данных для прогноза"; fc.onTrack -> "Идём по плану"; else -> "Отстаём от плана" }
            Panel(if (fc?.onTrack == true) GOOD else WARN) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(status, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(pctOf(st.net,shift.goal)?.let(::pct1) ?: "Цель не задана", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                if (shift.goal > 0) LinearProgressIndicator(progress = { (st.net.toFloat() / shift.goal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(6.dp), color = GOLD, trackColor = LINE)
                if (shift.goal > 0) Note("Цель чистыми · ${rub(shift.goal)} · осталось ${rub(maxOf(0L, shift.goal - st.net))}" )
                Note(shift.historicalBaseline?.let { "Историческая норма ${rubK(it)} · ${shift.histNormN} смен" } ?: "Для исторической нормы пока мало смен")
                if (st.timeSuspect) Text("Поездок (${hm(st.rideSec)}) больше, чем длится смена. Нажмите на время смены в шапке и поправьте начало.", color = WARN)
                else if (fc != null) {
                    Text(
                        "Прогноз к ${clock(shift.plannedEnd)} · ${rub(fc.netAtEnd)} чистыми (${pct1(fc.goalPct)})" +
                            (if (!fc.onTrack && fc.needPerHour != null) " · до конца смены нужно ${rub(fc.needPerHour)}/ч" else ""), fontSize = 17.sp,
                    )
                    if (fc.pessNet != null && fc.optNet != null) Note("Сценарии по ${fc.scenarioN} сменам: ${rub(fc.pessNet)} – ${rub(fc.optNet)}" + if (fc.scenarioN < 10) " (условно)" else "")
                } else Note("Прогноз появится после 45 минут смены и двух заказов.")
            }
            Row { Metric("Чистыми / ч", st.netPerHour?.let { rub(it) } ?: "—", Modifier.weight(1f)); Metric("Заказы", "${st.orders}", Modifier.weight(1f)); Metric("Средний чек", st.avgCheck?.let { rub(it) } ?: "—", Modifier.weight(1f)); Metric("Пробег с пасс.", os.takeIf { it.isNotEmpty() && it.all { o -> o.meters!=null } }?.let { km(st.meters) } ?: "—", Modifier.weight(1f)) }
            Row { Metric("С пассажиром", hm(st.rideSec), Modifier.weight(1f)); Metric("Вне поездок", hm(st.outsideSec), Modifier.weight(1f), WARN); Metric("Загрузка", st.loadPct?.let { pct1(it) } ?: "—", Modifier.weight(1f)); Metric("Удержано", st.totalPct?.let { pct1(it) } ?: "—", Modifier.weight(1f)) }
            SplitBar(st.rideSec, st.outsideSec)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Heading("Накопленная выплата по заказам")
                if (os.any { it.endAt == null }) Note("Заказы без времени (загружены задним числом) на график не попадают.")
                if (avg.isEmpty() && os.none { it.endAt != null }) Note("График появится после первых заказов. Для сравнения нужны прошлые смены.")
                else LineChart(listOfNotNull(Triple("факт · эта смена", GOOD, mine), if (avg.isEmpty()) null else Triple("среднее по $peers сменам", DIM, avg)), Modifier.padding(top = 6.dp))
                Heading("Удержания и учтённые расходы")
                val costs = listOf(st.service, st.park, st.other, st.fuel, st.buyCost, st.otherCosts)
                if (costs.any { it > 0 }) Bars(
                    listOf("Сервис","Парк","Прочие","Топливо","Покупка","Расходы"),
                    costs.map { it/100f },height=120.dp,
                    color={ i,_ -> if (i==3 && !st.fuelActual) GOLD else BAD })
                Note(if (st.fuelActual) "Расходы по записям смены" else "Топливо по плану отмечено золотистым")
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
            items(os.size) { i ->
                val index=os.lastIndex-i
                var expanded by rememberSaveable(os[index].id) { mutableStateOf(false) }
                OrderRow(shift,os,index,open,expanded,{ expanded=!expanded }) { OrderCard(s,os[index],s.gaps(),shift,open) }
            }
        }
    }
}

@Composable
private fun OrderRow(
    shift: Shift, os: List<Order>, idx: Int, open: (Dlg) -> Unit,
    expanded: Boolean = false, onToggle: (() -> Unit)? = null, details: @Composable () -> Unit = {},
) {
    val o = os[idx]
    Column(Modifier.clickable { if (onToggle != null) onToggle() else open(Dlg.OrderForm(o, shift.id)) }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(o.endAt?.let { clock(it) } ?: "№${idx + 1}", Modifier.width(64.dp), fontSize = 16.sp)
            Column(Modifier.weight(1f)) {
                when {
                    !o.checked -> Text("Проверить суммы", color = WARN, fontSize = 17.sp)
                    !o.hasDetails -> Text("Ожидает данных", color = WARN, fontSize = 17.sp)
                    else -> Text(listOfNotNull(o.tariff, o.meters?.let { km(it.toLong()) }).joinToString(" · ").ifEmpty { "Заказ" }, fontSize = 17.sp)
                }
                Note(listOfNotNull(
                    o.durationSec?.let { "${hm(it)} в пути" },
                    o.workRate?.let { "${rubK(it)}/ч заказа" }, o.tripKmRate?.let { "${rubK(it)}/км" },
                    if (o.endAt == null) "время неизвестно" else null, if (o.repaired) "запятая восстановлена" else null, if (!o.hasDetails) "нет экрана деталей" else null,
                ).joinToString(" · "))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(rubK(o.income), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (o.checked) INK else WARN)
                Note("из ${rub(o.fare)}" + (pctOf(o.fare - o.payout, o.fare)?.let { " · −${pct1(it)}" } ?: ""))
            }
        }
        if (expanded) details()
        Rule()
    }
}

private const val UNKNOWN_TARIFF = "Не распознан"
private fun needsReview(o: Order) = !o.checked || !o.hasDetails || o.tariff == null

/** Подробности заказа: куда ушли деньги, доходность, ожидание и короткий вывод. */
@Composable
private fun OrderCard(s: State, o: Order, g: Gaps, shift: Shift, open: (Dlg) -> Unit) {
    val v = s.orderView(o, g, s.orders)
    fun share(part: Long) = pctOf(part, o.fare)?.let { " (${pct1(it)})" } ?: ""
    Panel(if (needsReview(o)) WARN else GOLD, Modifier.padding(bottom = 12.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Metric("Оплата пассажира", rubK(o.fare), Modifier.weight(1f), size = 19.sp)
            Metric("Сервис всего" + share(o.service), "−" + rubK(o.service), Modifier.weight(1f), size = 19.sp)
            Metric("Парк" + share(o.park), "−" + rubK(o.park), Modifier.weight(1f), size = 19.sp)
            Metric("Другие" + share(o.other), "−" + rubK(o.other), Modifier.weight(1f), size = 19.sp)
            Metric("Получено" + (if (o.tips != null && o.tips > 0) " с чаевыми" else ""), rubK(o.income), Modifier.weight(1f), GOOD, size = 19.sp)
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("₽ за км", v.perKm?.let { rubK(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("₽ за час поездки", v.perRideHour?.let { rub(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("Ожидание до заказа", v.gapBefore?.let { hm(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("₽/ч поездки с паузой перед ней", v.perHourWithGap?.let { rub(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("Удержано всего", v.deductedPct?.let { pct1(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
        }
        Note(listOfNotNull(
            o.number?.let { "№$it" }, o.tariff ?: "тариф не распознан", o.payment ?: "оплата не указана",
            when (o.source) { "report" -> "из отчёта парка"; "manual" -> "введён вручную"; "card" -> "собран помощником"; else -> "по скриншотам" },
            when (o.timeSource) { TimeSource.REPORT -> "время из отчёта парка"; TimeSource.SCREENSHOT -> "время по скриншоту"; TimeSource.MANUAL -> "время введено вручную"; TimeSource.UNKNOWN -> "время неизвестно"; TimeSource.CARD -> "время из карточки Яндекс Про" },
            if (o.edited) "исправлен вручную" else null,
        ).joinToString(" · "))
        Note(o.efficiencyLine())
        if (o.hasCard) Note("Цена ${o.cardPrice?.let { rub(it) } ?: "—"} · оплата пассажира ${rub(o.fare)} · дополнительные услуги ${o.additionalServices?.let { rub(it) } ?: "—"}")
        if (o.hasCard) Row(Modifier.fillMaxWidth()) {
            Metric("Повышенный спрос", o.surge?.let { rub(it) + (pctOf(it, o.fare)?.let { p -> " · ${pct1(p)}" } ?: "") } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("Комиссия Яндекса", o.commissionPct?.let { pct(it) + (o.commissionBasePct?.let { b -> " вместо ${pct(b)}" } ?: "") } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("Уровень сэкономил", o.loyaltySaving?.let { rub(it) } ?: "—", Modifier.weight(1f), GOOD, size = 19.sp)
            Metric("Режим дохода", o.confirmedModeFee?.let { rub(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
            Metric("НДС в комиссии", o.vat?.let { rub(it) } ?: "—", Modifier.weight(1f), size = 19.sp)
        }
        if (o.createdAt != null) Note(listOfNotNull(
            "создан ${clockSec(o.createdAt)}", o.pickupSec?.let { "подача ${minSec(it)}" }, o.waitSec?.let { "ожидание пассажира ${minSec(it)}" },
            o.lateSec?.let { late(it) }, o.endAt?.let { "выполнен ${clockSec(it)}" },
        ).joinToString(" · "))
        o.loyaltyPts?.let { Note("баллы лояльности +$it") }
        if (o.tips != null && o.tips > 0) Note("чаевые +${rubK(o.tips)}")
        if(o.recognized.isNotEmpty()) Secondary("Распознанные поля") {
            open(Dlg.Report(o.recognized.entries.joinToString("\n") { (k,v) -> "$k — ${v ?: "отсутствует"}" }))
        }
        v.comment?.let { Text(it, fontSize = 16.sp) }
        if (!o.checked) Text("Оплата минус удержания не равна «Итого» — проверьте суммы.", color = WARN)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Secondary("Исправить") { open(Dlg.OrderForm(o, shift.id)) } }
    }
}

// ---------- Остальные вкладки ----------

@Composable
private fun ShiftList(s: State, limit: Int, open: (Dlg) -> Unit, filter: (Shift) -> Boolean = { true }) {
    val done = s.shifts.filter { it.end != null && filter(it) }.sortedByDescending { it.start }
    Heading("Прошлые смены")
    Note(s.avgNet(filter)?.let { "Среднее за ${it.second} смен от 6 часов · ${rub(it.first)} чистыми" } ?: "Завершённых смен пока нет")
    LazyColumn(contentPadding=PaddingValues(bottom=128.dp)) {
        items(minOf(limit, done.size)) { i ->
            val sh = done[i]; val st = s.stats(sh, sh.end!!)
            Column(Modifier.clickable { open(Dlg.Report(s.finalReport(sh).replace(Regex("<[^>]+>"), ""))) }) {
                Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((sh.number?.let { "№$it · " } ?: "") + date(sh.start) + if (sh.bought) " · купленная" else "", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Note("${st.orders} заказов · ${if(st.orders>0 && s.ordersOf(sh).all { it.meters!=null }) km(st.meters) else "— км"} · ${hm(st.elapsedSec)}" + (st.netPerHour?.let { " · ${rubK(it)}/ч после расходов" } ?: ""))
                    }
                    Text(rub(st.net), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (st.net >= sh.goal) GOOD else INK)
                }
                Rule()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryTab(s: State, open: (Dlg) -> Unit) {
    var period by rememberSaveable { mutableStateOf(FinancePeriod.ALL) }
    var first by rememberSaveable { mutableStateOf("") }
    var last by rememberSaveable { mutableStateOf("") }
    var car by rememberSaveable { mutableStateOf<String?>(null) }
    val now = System.currentTimeMillis()
    val cars = s.shifts.filter { it.end != null }.map { it.car }.distinct()
    fun parse(value:String) = runCatching { java.time.LocalDate.parse(value) }.getOrNull()
    val from=parse(first)
    val to=parse(last)
    val selected=period.select(s,now,from,to).filter { car==null || it.car==car }
    val ids=selected.mapTo(mutableSetOf()) { it.id }
    val pick: (Shift) -> Boolean = { it.id in ids }
    val all = s.shifts.filter { it.end != null && it.end - it.start >= COMPARABLE_MS && pick(it) }.sortedBy { it.start }
    val done = all.takeLast(20)
    val st = done.map { s.stats(it, it.end!!) }
    fun label(t: Long) = date(t).substringBefore(',').substringBefore(' ') + "." + mskMonth(t)
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                FinancePeriod.entries.forEach { p -> Chip(p.title, period == p) { period = p } }
            }
            if (cars.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Все машины", car == null) { car = null }
                cars.forEach { c -> Chip(c, car == c) { car = c } }
            }
            if(period==FinancePeriod.CUSTOM) {
                Row {
                    Field("С · ГГГГ-ММ-ДД",first,{first=it},Modifier.weight(1f),number=false)
                    Field("По · ГГГГ-ММ-ДД",last,{last=it},Modifier.weight(1f),number=false)
                }
                if(from==null || to==null || to<from) Note("Введите начальную и конечную даты по порядку.")
            }
            Heading("Итоги периода")
            Note("По дате начала смены в Москве. Прочерк означает, что исходных данных недостаточно.")
            for ((name,value) in s.finance(selected,now).rows()) TableRow(listOf(name,value))
            Heading("Результат после учтённых расходов по сменам")
            if (done.isEmpty()) Note("За выбранный период нет завершённых смен от 6 часов.")
            else {
                Bars(done.map { label(it.start) }, st.map { it.net / 100f }, color = { i, v -> if (v * 100 >= done[i].goal) GOOD else GOLD })
                Note("Зелёные — цель смены закрыта." + (if (all.size > done.size) " Показаны последние ${done.size} из ${all.size}." else "") +
                    " Расходы прошлых смен из отчёта парка расчётные: плановое топливо и стоимость купленной смены.")
                Heading("Доход после удержаний в час")
                val rates = st.map { it.perHour }
                val avgRate = s.finance(done,now).hourly
                Bars(done.map { label(it.start) }, rates.map { it?.let { v -> v / 100f } }, color = { _, v -> if (avgRate != null && v * 100 >= avgRate) GOOD else GOLD })
                Note("Час работы сравнивает смены разной длины честнее, чем итог: 7 000 ₽ за 7 часов лучше, чем 9 000 ₽ за 12." +
                    (avgRate?.let { " Зелёные — выше среднего за период (${rub(it.toLong())}/ч)." } ?: ""))
            }
            Heading("Средний результат после расходов")
            TableRow(listOf("Смены от 6 часов", "Чистыми", "В час", "Смен"), header = true)
            for ((name, f) in listOf<Pair<String, (Shift) -> Boolean>>(
                "Все" to { true }, "Дневные" to { !it.isNight(s.settings) }, "Ночные (с ${s.settings.nightStartHour}:00)" to { it.isNight(s.settings) },
                "С комиссией" to { !it.bought }, "Купленные" to { it.bought }, "Будни" to { !isWeekend(it.start) }, "Выходные" to { isWeekend(it.start) },
            )) {
                val ss = all.filter(f).map { s.stats(it, it.end!!) }
                if (ss.isEmpty()) continue
                val rate = s.finance(all.filter(f),now).hourly
                TableRow(listOf(name, rub(ss.sumOf { it.net } / ss.size), rate?.let { rub(it) } ?: "—", "${ss.size}")); Rule()
            }
            if (all.size in 1..4) Note("Средние по ${all.size} ${if (all.size == 1) "смене" else "сменам"} — пока ориентир, а не норма: разброс между сменами большой.")
        }
        Column(Modifier.weight(1f)) { ShiftList(s, 200, open, pick) }
    }
}

private fun mskYearMonth(t: Long) = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.ROOT).apply { timeZone = MSK }.format(java.util.Date(t))

private fun mskMonth(t: Long) = java.text.SimpleDateFormat("MM", java.util.Locale.ROOT).apply { timeZone = MSK }.format(java.util.Date(t))

@Composable
private fun OrdersTab(s: State, open: (Dlg) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var tariff by rememberSaveable { mutableStateOf<String?>(null) }
    var payment by rememberSaveable { mutableStateOf<String?>(null) }
    var problems by rememberSaveable { mutableStateOf(false) }
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }
    if (s.orders.isEmpty()) {
        Panel(GOLD) { Heading("Заказов пока нет"); Note("Здесь будут сохранённые заказы с выплатой и детализацией поездки.") }
        return
    }
    val g = remember(s.orders, s.shifts) { s.gaps() }
    val tariffs = s.orders.map { it.tariff ?: UNKNOWN_TARIFF }.distinct().sorted()
    val payments = s.orders.mapNotNull { it.payment }.distinct().sorted()
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val review = s.orders.count { needsReview(it) }
    val q = query.trim()
    val filtering = q.isNotEmpty() || tariff != null || payment != null || problems
    fun match(o: Order) = (q.isEmpty() || o.number?.contains(q) == true) &&
        (tariff == null || (o.tariff ?: UNKNOWN_TARIFF) == tariff) && (payment == null || o.payment == payment) && (!problems || needsReview(o))
    // Без фильтров — последние пять смен; с фильтром или поиском — вся история.
    val groups = s.shifts.sortedByDescending { it.start }.let { if (filtering) it else it.take(5) }.mapNotNull { sh ->
        val os = s.ordersOf(sh)
        os.indices.filter { match(os[it]) }.reversed().takeIf { it.isNotEmpty() }?.let { Triple(sh, os, it) }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Поиск по номеру заказа", query, { query = it }, Modifier.width(260.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Все тарифы", tariff == null) { tariff = null }
                tariffs.forEach { t -> Chip(t, tariff == t) { tariff = if (tariff == t) null else t } }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Любая оплата", payment == null) { payment = null }
            payments.forEach { p -> Chip(p, payment == p) { payment = if (payment == p) null else p } }
            Chip("Требуют проверки · $review", problems) { problems = !problems }
        }
        val choices=listOf("По сменам","Выплата","₽/ч заказа","₽/км","Подача","Ожидание","Доля удержаний")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            choices.forEachIndexed { i,name -> Chip(name,sort==i) { sort=i } }
        }
        if(sort!=0) {
            fun score(o:Order): Double? = when(sort) {
                1 -> o.income.toDouble()
                2 -> o.workRate?.toDouble()
                3 -> o.tripKmRate?.toDouble()
                4 -> o.pickupSec?.toDouble()
                5 -> o.waitSec?.toDouble()
                else -> pctOf(o.held,o.fare)
            }
            val ranked=s.orders.filter(::match).sortedWith(compareByDescending<Order> { score(it) }.thenByDescending { it.id })
            LazyColumn(Modifier.weight(1f)) {
                items(ranked.size) { i ->
                    val o=ranked[i]
                    val value=score(o)?.let { when(sort) {
                        4,5 -> "${it.toLong()} с"
                        6 -> pct1(it)
                        else -> rubK(it.toLong())
                    } } ?: "—"
                    val sh=s.shifts.firstOrNull { it.id==o.shiftId }
                    Chip("${o.endAt?.let(::dateIso) ?: "Время неизвестно"} · ${o.tariff ?: UNKNOWN_TARIFF} · $value",openId==o.id) { openId=if(openId==o.id) null else o.id }
                    if(openId==o.id && sh!=null) OrderCard(s,o,g,sh,open)
                }
            }
            return@Column
        }
        Note("Нажмите на заказ, чтобы раскрыть подробности. " + if (filtering) "Найдено: ${groups.sumOf { it.third.size }}." else "Показаны последние 5 смен; поиск и фильтры ищут по всей истории.")
        LazyColumn(Modifier.weight(1f)) {
            if (groups.isEmpty()) item { Note("Ничего не найдено.") }
            for ((sh, os, idx) in groups) {
                item { Heading((sh.number?.let { "Смена №$it · " } ?: "") + date(sh.start) + " · ${if (filtering) "${idx.size} из " else ""}${os.size} заказов", Modifier.padding(top = 14.dp)) }
                items(idx.size) { k ->
                    val i = idx[k]; val id = os[i].id
                    OrderRow( sh, os, i, open, expanded = openId == id, onToggle = { openId = if (openId == id) null else id }) { OrderCard(s, os[i], g, sh, open) }
                }
            }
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
        val src = if (all || cur == null) s.orders else s.ordersOf(cur)
        val bySurge = src.filter { it.hasCard }.groupBy { it.tariff ?: UNKNOWN_TARIFF }
        if (bySurge.isNotEmpty()) {
            Note("Повышенный спрос по тарифам (только заказы, снятые автопилотом):")
            for ((t, os) in bySurge) Note("$t: ${rub(os.sumOf { it.surge ?: 0L })} спроса из ${rub(os.sumOf { it.fare })} · " +
                (pctOf(os.sumOf { it.surge ?: 0L }, os.sumOf { it.fare })?.let { pct1(it) } ?: "—") + " · со спросом ${os.count { (it.surge ?: 0L) > 0 }} из ${os.size}")
        }
        if (rows.size >= 2) Bars(rows.map { it.name }, rows.map { it.perRideHour?.let { v -> v / 100f } }, height = 180.dp)
        Note("Столбцы — доход за час поездки. Средний чек сам по себе не показывает выгодность тарифа: сравнивайте ₽ за километр и ₽ за час поездки. " +
            "Если включены оба тарифа сразу, ожидание перед заказом нельзя отнести к конкретному тарифу, поэтому оно здесь не учитывается.")

        Heading("Заказы по длине поездки", Modifier.padding(top = 16.dp))
        val lens = s.lengthStats(if (all || cur == null) s.orders else s.ordersOf(cur))
        if (lens.isEmpty()) Note("Нет заказов с известным пробегом.")
        else {
            TableRow(listOf("Дистанция", "Заказов", "Средний чек", "Получено в среднем", "₽ / км", "₽ / час поездки", "Ожидание после", "₽ / час с ожиданием"), header = true)
            for (r in lens) {
                TableRow(listOf(r.name, "${r.orders}", rub(r.avgCheck), rub(r.avgIncome), r.perKm?.let { rubK(it) } ?: "—", r.perRideHour?.let { rub(it) } ?: "—",
                    r.avgAfterSec?.let { hm(it) } ?: "—", r.perHourWithWait?.let { rub(it) + if (r.afterN < 5) "*" else "" } ?: "—"))
                Rule()
            }
            if (lens.size >= 2) Bars(lens.map { it.name }, lens.map { it.perHourWithWait?.let { v -> v / 100f } }, height = 180.dp)
            Note("Столбцы — доход за час поездки вместе с ожиданием следующего заказа. Длинная поездка часто увозит туда, где следующий заказ ждать дольше: " +
                "этот показатель отвечает, действительно ли она выгоднее или только кажется. «Ожидание после» — от конца заказа до начала следующего, без перерывов; " +
                "последний заказ смены и заказы без времени сюда не входят. * — меньше 5 наблюдений, вывод ненадёжен. Границы дистанций условные.")
        }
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
            CardStatsPanel(s)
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
            BuyCalculator(s)
        }
    }
}

/** Детали из карточек Яндекс Про: спрос, настоящая ставка Яндекса, экономия на уровне, режим дохода, НДС. */
@Composable
private fun CardStatsPanel(s: State) {
    Heading("Из карточек Яндекс Про", Modifier.padding(top = 14.dp))
    val cur = s.active ?: s.shifts.lastOrNull()
    val rows = listOfNotNull(
        cardStats(s.orders)?.let { "Вся история" to it },
        cur?.let { sh -> cardStats(s.ordersOf(sh))?.let { "Последняя смена" to it } },
    )
    if (rows.isEmpty()) { Note("Пока нет заказов, снятых автопилотом. Кнопка «Рассчитать рабство» раскрывает карточку заказа в истории Яндекс Про и забирает спрос, ставку комиссии, режим дохода и НДС."); return }
    TableRow(listOf("", "Заказов", "Спрос", "Доля спроса", "Ставка Яндекса", "Без уровня", "Уровень сэкономил", "Режим дохода", "НДС"), header = true)
    for ((name, c) in rows) {
        TableRow(listOf(name, "${c.n}", rub(c.surge), (c.surgeShare?.let { pct1(it) } ?: "—") + " · ${c.surgeOrders} зак.", c.commissionPct?.let { pct(it) } ?: "—",
            c.basePct?.let { pct(it) } ?: "—", rub(c.saving), c.mode?.let { rub(it) } ?: "—", rub(c.vat)))
        Rule()
    }
    TableRow(listOf("Время в среднем", "Подача", "Ожидание пассажира", "К подаче", "Без заказа между заказами"), header = true)
    for ((name, c) in rows) {
        TableRow(listOf(name, c.pickupSec?.let { minSec(it) } ?: "—", c.waitSec?.let { minSec(it) } ?: "—", c.lateSec?.let { (if (it > 0) "+" else "−") + minSec(kotlin.math.abs(it)) } ?: "—",
            c.idleSec?.let { minSec(it) + " (${c.idleN})" } ?: "—"))
        Rule()
    }
    rows.first().second.let { c ->
        Note("Спрос — надбавка повышенного спроса внутри оплаты пассажира. Ставка Яндекса — комиссия за заказ без режима дохода; «без уровня» — какой она была бы без скидки " +
            "за уровень в программе лояльности. Баллы лояльности: +${c.loyaltyPts}. Считается только по заказам, снятым автопилотом.")
    }
}

/** Калькулятор: при какой выручке покупка смены выгоднее обычной комиссии. Ставки по умолчанию — фактические из истории. */
@Composable
private fun BuyCalculator(s: State) {
    val normal = s.modeRates(false); val bought = s.modeRates(true)
    fun fmt(x: Double) = String.format(java.util.Locale.ROOT, "%.1f", x).replace('.', ',')
    var gross by rememberSaveable { mutableFloatStateOf(15_000f) }
    var np by rememberSaveable { mutableStateOf(normal?.let { fmt(it.servicePct + it.parkPct) } ?: "") }
    var bp by rememberSaveable { mutableStateOf(bought?.let { fmt(it.servicePct + it.parkPct) } ?: "") }
    var cost by rememberSaveable { mutableStateOf(rubField(s.settings.buyCost)) }
    val n = np.replace(',', '.').toDoubleOrNull(); val b = bp.replace(',', '.').toDoubleOrNull(); val c = kopOf(cost)
    Heading("Калькулятор покупки смены", Modifier.padding(top = 14.dp))
    Text("Выручка за смену: ${rub((gross.toLong() / 100) * 100_00)}", fontSize = 17.sp)
    Slider(gross, { gross = it }, valueRange = 5_000f..35_000f,
        colors = SliderDefaults.colors(thumbColor = GOLD, activeTrackColor = GOLD, inactiveTrackColor = LINE))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Обычно Яндекс + парк, %", np, { np = it }, Modifier.weight(1f))
        Field("При покупке Яндекс + парк, %", bp, { bp = it }, Modifier.weight(1f))
        Field("Стоимость смены, ₽", cost, { cost = it }, Modifier.weight(1f))
    }
    Note(listOfNotNull(
        normal?.let { "обычная комиссия — по ${it.n} заказам" } ?: "по обычной комиссии мало заказов, впишите ставку сами",
        bought?.let { "купленная смена — по ${it.n} заказам" } ?: "по купленным сменам мало заказов, впишите ставку сами",
    ).joinToString("; ").replaceFirstChar { it.uppercase() } + ".")
    if (n == null || b == null || c == null) { Note("Заполните обе ставки и стоимость смены."); return }
    val r = buyCalc((gross.toLong() / 100) * 100_00, n, b, c)
    Panel(if (r.gain >= 0) GOOD else WARN) {
        Row(Modifier.fillMaxWidth()) {
            Metric("С комиссией отдадите", rub(r.normalCost), Modifier.weight(1f))
            Metric("С покупкой отдадите", rub(r.boughtCost), Modifier.weight(1f))
            Metric("Окупается с выручки", r.breakEven?.let { rub(it) } ?: "никогда", Modifier.weight(1f))
        }
        Text(if (r.gain >= 0) "Покупка выгоднее на ${rub(r.gain)}" else "Обычная комиссия выгоднее на ${rub(-r.gain)}",
            color = if (r.gain >= 0) GOOD else WARN, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
    Note("Сравнение при одинаковой выручке. Налог и топливо в обоих режимах одинаковы, поэтому не учитываются. " +
        "Ставки берутся из ваших заказов: режим заказа определяется по комиссии парка.")
}

@Composable
private fun HoursTab(s: State, now: Long) {
    var type by rememberSaveable { mutableIntStateOf(-1) }
    val b = s.buckets(type.takeIf { it >= 0 }, now)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Все дни" to -1, "Будни" to 0, "Пятница" to 1, "Выходные" to 2).forEach { (n, v) -> Chip(n, type == v) { type = v } } }
        val shift = s.active ?: s.shifts.maxByOrNull { it.start }
        if (shift != null) {
            Heading(if(shift.end==null) "Эффективность текущей смены" else "Эффективность последней смены")
            val totals=s.finance(listOf(shift),now)
            val summary=s.stats(shift,now)
            val cards=cardStats(totals.orders)
            Panel(GOLD) {
                Row(Modifier.fillMaxWidth()) {
                    Metric("За час смены",totals.hourly?.let(::rubK) ?: "—",Modifier.weight(1f))
                    Metric("За час заказов",totals.perWorkHour?.let(::rubK) ?: "—",Modifier.weight(1f))
                    Metric("Средняя подача",cards?.pickupSec?.let { "$it с" } ?: "—",Modifier.weight(1f))
                    Metric("Среднее ожидание",cards?.waitSec?.let { "$it с" } ?: "—",Modifier.weight(1f))
                }
                Note("С пассажиром ${totals.share(totals.orders.map { it.durationSec?.toLong() })?.takeIf { totals.orders.isNotEmpty() }?.let(::pct1) ?: "—"} · удержания ${summary.totalPct?.let(::pct1) ?: "—"}")
                Note(shift.historicalBaseline?.let { "Историческая норма ${rubK(it)} · ${shift.histNormN} смен" } ?: "Для исторической нормы пока мало смен")
            }
        }
        Heading("Доход после удержаний за час работы")
        val (skipShifts, skipOrders) = s.untimed(type.takeIf { it >= 0 })
        if (skipShifts > 0) Panel(WARN) {
            Text("Не учтено смен: $skipShifts (заказов без времени: $skipOrders)", fontWeight = FontWeight.Bold)
            Note("В этих сменах часть заказов загружена задним числом, их реальное время неизвестно. Такая смена пропускается целиком, " +
                "чтобы её часы не попали в интервалы без денег. Загрузите отчёт парка в настройках — он проставит время, и смены вернутся в расчёт.")
        }
        if (b.all { it.workedSec == 0L }) Note("Пока нет смен, где время известно у всех заказов.")
        Bars(BUCKETS, b.map { it.perHour?.let { v -> v / 100f } }, color = { _, v -> val top = b.mapNotNull { it.perHour }.maxOrNull() ?: 0; if (v * 100 >= top * 0.9f) GOOD else GOLD })
        TableRow(listOf("Интервал", "Отработано", "Доход", "Заказов", "Средняя выплата", "Загрузка", "₽ / час"), header = true)
        for (x in b) {
            TableRow(listOf(BUCKETS[x.idx], if (!x.observedHours) "границы расчётные" else if (x.workedSec > 0) hm(x.workedSec) else "не работал", if (x.workedSec > 0 || x.orders > 0) rub(x.income) else "—", if (x.workedSec > 0 || x.orders > 0) "${x.orders}" else "—", if (x.orders > 0) rub(x.income / x.orders) else "—",
                x.loadPct?.let { pct1(it) } ?: "—", x.perHour?.let { rub(it) } ?: "—"))
            Rule()
        }
        TableRow(listOf("Интервал","Выручка","Средний чек","Пробег поездок","Средняя подача","Среднее ожидание"),header=true)
        for(x in b) TableRow(listOf(BUCKETS[x.idx],rubK(x.gross),x.avgCheck?.let(::rubK) ?: "—",x.meters?.let(::km) ?: "—",x.pickup?.let { "$it с" } ?: "—",x.wait?.let { "$it с" } ?: "—"))
        val surged = s.orders.filter { it.hasCard && it.endAt != null && (type < 0 || s.shifts.firstOrNull { sh -> sh.id == it.shiftId }?.let { sh -> dayType(sh.start) == type } == true) }
        if (surged.isNotEmpty()) {
            Heading("Повышенный спрос по времени", Modifier.padding(top = 10.dp))
            val g = surged.groupBy { bucketOf(it.endAt!!) }
            Bars(BUCKETS, (0..7).map { i -> g[i]?.let { os -> pctOf(os.sumOf { it.surge ?: 0L }, os.sumOf { it.fare })?.toFloat() } }, height = 160.dp, format = { pct1(it.toDouble()) })
            Note("Доля надбавки за спрос в оплате пассажира по интервалу завершения заказа. Только заказы, снятые автопилотом: ${surged.size}.")
        }
        Note("Учитываются только часы, когда шла смена. Деньги относятся к интервалу завершения заказа, минуты поездки делятся между интервалами. " +
            "Прочерк — данных нет, это не ноль. Тип дня — по началу смены.")

        Heading("Неделя по часам", Modifier.padding(top = 14.dp))
        val heat = s.heat(now)
        if (heat.all { it.perHour == null }) Note("Карта заполнится, когда накопятся смены с известным временем всех заказов.")
        else {
            Heatmap(listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"), BUCKETS, heat.map { it.perHour })
            Note("Доход после удержаний за час работы в каждом интервале, ₽. Зеленее — выгоднее. День — календарный: ночь с пятницы на субботу после полуночи идёт в субботу. " +
                "Считаются только часы на линии, включая ожидание и подачу, без подтверждённых перерывов; клетки меньше чем с получасом работы пустые. Фильтр дней сверху на карту не влияет.")
            val top = heat.filter { it.perHour != null && it.workedSec >= 3 * 3600 }.sortedByDescending { it.perHour }.take(3)
            if (top.isNotEmpty()) Note("Лучшие интервалы с хотя бы 3 часами наблюдений: " +
                top.joinToString(", ") { listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")[it.idx / 8] + " " + BUCKETS[it.idx % 8] + " — " + rub(it.perHour!!) + "/ч" } + ".")
        }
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
    var goalD by remember(st) { mutableStateOf(rubField(st.goalWeekday)) }; var goalE by remember(st) { mutableStateOf(rubField(st.goalWeekend)) }
    var buy by remember(st) { mutableStateOf(rubField(st.buyCost)) }; var fuel by remember(st) { mutableStateOf(rubField(st.fuel)) }
    var pb by remember(st) { mutableStateOf(st.parkBoughtPct.toString()) }; var pn by remember(st) { mutableStateOf(st.parkNormalPct.toString()) }
    var night by remember(st) { mutableStateOf(st.nightStartHour.toString()) }; var hours by remember(st) { mutableStateOf(st.shiftHours.toString()) }
    var cars by remember(st) { mutableStateOf(st.cars.joinToString(", ")) }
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
    val aiSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) msg = runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(Store.state.value.aiExport(System.currentTimeMillis()).toByteArray()) }
            "Файл для ИИ сохранён. Отправьте его в чат ChatGPT или Claude целиком."
        }.getOrElse { "Не удалось сохранить: $it" }
    }
    val copies by Store.backups.collectAsState()
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    val chosen=copies.firstOrNull { it.id==selected }
    var exportId by rememberSaveable { mutableStateOf<Long?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null) scope.launch {
            msg=runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) {
                val text=exportId?.let(Store::archived) ?: Store.fullJson()
                Store.parseBackup(text)
                requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use { it.write(text.toByteArray()) }
            }; "Файл копии сохранён." }.getOrElse { "Не удалось экспортировать копию." }
        }
    }
    var pending by remember { mutableStateOf<State?>(null) }
    var legacy by remember { mutableStateOf(false) }
    fun preview(read:()->String) {
        scope.launch {
            runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) {
                val text=read()
                Store.parseBackup(text) to (JSONObject(text.removePrefix("\uFEFF")).optInt("format")==1)
            } }.onSuccess { (data,old) -> pending=data; legacy=old }
                .onFailure { msg="Файл повреждён или несовместим. Текущая статистика сохранена." }
        }
    }
    val restorer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) preview { requireNotNull(ctx.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() } }
    }
    pending?.let { b ->
        fun about(x: State) = "${x.shifts.size} смен, ${x.orders.size} заказов, ${x.entries.size} финансовых записей, ${x.loose.size} несвязанных деталей; цели ${rub(x.settings.goalWeekday)} / ${rub(x.settings.goalWeekend)}" + (x.shifts.maxByOrNull { it.start }?.let { ", последняя смена ${date(it.start)}" } ?: "")
        AlertDialog(
            onDismissRequest = { pending = null }, containerColor = PANEL, titleContentColor = INK, textContentColor = INK,
            title = { Text("Восстановить из копии?", fontFamily = SERIF) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("В файле: ${about(b)}.")
                    Text("Сейчас в приложении: ${about(s)}.")
                    Text(if(legacy) "Старый формат: структура проверена, контрольной суммы в файле нет." else "Контрольная сумма и структура проверены.")
                    Text("Текущая статистика будет сохранена отдельной копией, затем заменена данными файла.", color=WARN)
                    if (b.shifts.size < s.shifts.size || b.orders.size < s.orders.size) Text("В файле меньше данных, чем сейчас в приложении — проверьте, что это нужная копия.", color = BAD)
                }
            },
            confirmButton = { TextButton({
                pending=null
                scope.launch {
                    msg=runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { Store.restore(b) }; "Восстановлено: ${about(b)}." }
                        .getOrElse { "Восстановление не выполнено. Проверьте копию и свободное место." }
                }
            }) { Text("Заменить данные", color = GOLD) } },
            dismissButton = { TextButton({ pending = null }) { Text("Отмена", color = DIM) } },
        )
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Работа и личные цели")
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
            val workMode by AutoService.working.collectAsState()
            if (!workMode) Note("В тестовом режиме Telegram приостановлен. Очередь сохранена.") else {
                Note("Отправка отчётов включается в рабочем режиме. Для привязки нажмите «Подключить», затем следуйте подсказке.")
                SecretField("Токен бота (от @BotFather)", token, { token = it.trim() }, Modifier.fillMaxWidth())
                Note("Токен — это пароль от бота. Не показывайте его на скриншотах; если он засветился, перевыпустите в @BotFather командой /revoke.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Подключить") { scope.launch(Dispatchers.IO) { Telegram.connect(ctx, token) } }
                    Secondary("Отправить выгрузку в Telegram") { Telegram.sendExport(); msg = "Файлы поставлены в очередь отправки." }
                }
                if (tg.isNotEmpty()) Note(tg)
                Note("Отправьте /menu в личном чате с ботом. Кнопки откроют текущую смену, историю заказов и статистику.")
            }
            Heading("Данные", Modifier.padding(top = 10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Secondary("Загрузить отчёт парка (CSV)") { picker.launch("*/*") }
            }
            Heading("Резервные копии")
            fun describe(c:BackupInfo):String {
                val reason=when(c.kind) { "shift" -> "после смены"; "daily" -> "суточная"; "before" -> "до восстановления"; else -> "ручная" }
                return "${dateIso(c.at)} · $reason · смен ${c.shifts}, заказов ${c.orders} · ${c.bytes} байт"
            }
            Note(copies.firstOrNull()?.let { "Последняя копия: ${describe(it)}" } ?: "Локальных копий пока нет.")
            var expanded by remember { mutableStateOf(false) }
            Box {
                Secondary(chosen?.let(::describe) ?: "Текущая статистика") { expanded=true }
                DropdownMenu(expanded,{expanded=false}) {
                    DropdownMenuItem({Text("Текущая статистика")},{selected=null;expanded=false})
                    copies.forEach { c -> DropdownMenuItem({Text(describe(c))},{selected=c.id;expanded=false}) }
                }
            }
            Secondary("Создать копию") { scope.launch {
                runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { Store.createBackup() } }
                    .onSuccess { selected=it;msg="Копия создана." }.onFailure { msg="Не удалось сохранить копию." }
            } }
            Secondary("Экспортировать файл") {
                exportId=chosen?.id
                saver.launch("rabstvo-yandexa-history-${dateIso(System.currentTimeMillis()).take(10)}.json")
            }
            Secondary("Восстановить из файла") { restorer.launch(arrayOf("*/*")) }
            chosen?.let { c -> Secondary("Восстановить выбранную копию") { preview { Store.archived(c.id) } } }
            Store.lastSafety(ctx)?.let { f -> Secondary("Открыть прежнюю копию до восстановления") { preview { f.readText() } } }
            Note("Локально хранятся 30 последних автоматических копий. Для хранения вне планшета экспортируйте файл.")
            Note("Отчёт парка уточняет реальное время заказов по номеру, добавляет прошлые смены, чаевые и оплаченные отмены. Повторная загрузка ничего не дублирует.")
            Heading("Экспорт для ИИ", Modifier.padding(top = 10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Secondary("Сохранить файл для ИИ") { aiSaver.launch("rabstvo-yandexa-for-ai.md") }
                if (!Telegram.disabled) Secondary("Отправить в Telegram") { Telegram.sendAiExport(); msg = "Файл для ИИ поставлен в очередь отправки." }
            }
            Note("Один файл со всеми сменами, заказами и расходами в рублях и с пояснением полей — его можно целиком отдать ChatGPT или Claude для анализа. В Telegram — также командой /ai.")
            Heading("Яндекс Про: помощник", Modifier.padding(top = 10.dp))
            val assessment by AutoService.preview.collectAsState()
            val outcome by AutoService.lastResult.collectAsState()
            LaunchedEffect(Unit) { AutoService.loadMode(ctx) }
            val working by AutoService.working.collectAsState()
            Heading(if(working) "РАБОЧИЙ · сохранение заказов" else "ТЕСТОВЫЙ · без записи")
            Secondary(if(working) "Переключить в тестовый режим" else "Включить рабочий режим") {
                AutoService.setMode(ctx,!working)
            }
            if(working && outcome==PilotStop.DATE && assessment!=null) {
                val candidate=requireNotNull(assessment)
                var date by remember(candidate) { mutableStateOf("") }
                Field("Дата карточки, ГГГГ-ММ-ДД",date,{date=it},number=false)
                val parsed=runCatching { java.time.LocalDate.parse(date.trim()) }.getOrNull()
                Note("Подтверждённая сегодняшняя дата действует для следующих поездок этой рабочей смены, начатых после подтверждения.")
                if(parsed!=null) Secondary("Подтвердить дату и сохранить") { AutoService.confirmDate(candidate,parsed) }
            }
            if(assessment==null) outcome?.let { Note(it.reason) }
            assessment?.let { result ->
                Note(outcome?.reason ?: "Предварительные данные")
                if(result.review!=null) Note(result.review.display()) else {
                result.issues.forEach { Note(it) }
                result.fields().forEach { Note(it.display()) }
                }
            }
            val auto by AutoService.running.collectAsState()
            Note(if (auto) "Служба включена: кнопка «Рассчитать рабство» видна поверх приложений." else "Служба выключена.", color = if (auto) GOOD else DIM)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Secondary(if (auto) "Выключить в настройках Android" else "Включить в настройках Android") {
                    ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            Note("Требуется Android 11 или новее. Выберите подходящий момент для сбора. Запись требует единственной смены, охватывающей весь заказ. На главном экране нажмите плавающую кнопку. Повторное нажатие останавливает сбор. После успешного сбора помощник вернётся на главный экран. При остановке вернитесь вручную.")
            var sequence by remember { mutableStateOf<String?>(null) }
            Secondary("Последовательность последнего запуска") {
                sequence = ctx.getSharedPreferences("pilot_trace", android.content.Context.MODE_PRIVATE)
                    .getString("last", null) ?: "Завершённых запусков с подробной диагностикой пока нет."
            }
            sequence?.let {
                AlertDialog(onDismissRequest = { sequence = null }, title = { Text("Последний запуск помощника") },
                    text = { Text(it, Modifier.verticalScroll(rememberScrollState())) },
                    confirmButton = { TextButton({ sequence = null }) { Text("Закрыть") } })
            }
            var preview by remember { mutableStateOf<String?>(null) }
            Secondary("Проверить диагностику помощника") {
                preview = if (Telegram.disabled) PilotStop.diagnostic(outcome?.name) else PilotStop.diagnostic(ctx.getSharedPreferences("pilot_status", android.content.Context.MODE_PRIVATE).getString("last", null))
                if (preview == null) msg = "Нет сохранённого результата помощника."
            }
            preview?.let { diagnostic ->
                AlertDialog(onDismissRequest = { preview = null }, title = { Text("Диагностика помощника") },
                    text = { Text(diagnostic) },
                    confirmButton = { if (!Telegram.disabled) TextButton({ Telegram.send(diagnostic); preview = null }) { Text("Отправить в Telegram") } },
                    dismissButton = { TextButton({ preview = null }) { Text("Закрыть") } })
            }
            Note("Включение: «Включить в настройках Android» → «Установленные» (или «Скачанные») приложения → «Рабство Яндекса — помощник». " +
                "Если переключатель серый: «Настройки → Приложения → Рабство Яндекса → ⋮ → Разрешить ограниченные настройки».")
            Heading("Диагностика", Modifier.padding(top = 10.dp))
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
        Store.updateShift(shift.id,reportEnd=true) { it.copy(end = t, odoEnd = odo.toIntOrNull() ?: it.odoEnd, breaks = it.breaks.map { b -> if (b.to == null) b.copy(to = t) else b }) }
        close()
    }, close) {
        Text("Чистыми ${rub(st.net)} из ${rub(shift.goal)} · ${st.orders} заказов · ${hm(st.elapsedSec)}")
        Field("Окончание, ЧЧ:ММ", end, { end = it }, number = false)
        Field("Топливо фактически, ₽ (пусто — оставить план ${rub(st.fuel)})", fuel, { fuel = it })
        Field("Одометр на конец, км (необязательно)", odo, { odo = it })
        if (!Telegram.disabled) Note("В рабочем режиме итог смены попадёт в очередь Telegram.")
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
    val ctx = LocalContext.current
    val o = d.order
    val det = d.loose?.d
    var fare by remember { mutableStateOf(rubField(o?.fare)) }; var service by remember { mutableStateOf(rubField(o?.service)) }
    var park by remember { mutableStateOf(rubField(o?.park)) }; var other by remember { mutableStateOf(rubField(o?.other)) }
    var payout by remember { mutableStateOf(rubField(o?.payout)) }; var tips by remember { mutableStateOf(rubField(o?.tips?.takeIf { it > 0 })) }
    var number by remember { mutableStateOf(o?.number ?: det?.number ?: "") }
    var tariff by remember { mutableStateOf(o?.tariff ?: det?.tariff ?: "") }
    var pay by remember { mutableStateOf(o?.payment ?: det?.payment ?: "") }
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
        Store.mutate(reportOrders=true) { s ->
            val saved = (o ?: Order(Store.newId(), d.shiftId, 0, 0, 0, 0, 0, source = "manual")).copy(
                fare = f!!, service = sv, park = pk, other = ot, payout = p!!, tips = kopOf(tips),
                number = number.trim().ifEmpty { null }, tariff = tariff.trim().ifEmpty { null }, payment = pay.trim().ifEmpty { null }, meters = kmv.replace(',', '.').toDoubleOrNull()?.let { (it * 1000).toInt() }, durationSec = durSec,
                endAt = t ?: o?.endAt, timeSource = if (t != null && t != o?.endAt) TimeSource.MANUAL else o?.timeSource ?: TimeSource.UNKNOWN,
                checked = !mismatch, edited = true,   // человек посмотрел; если суммы всё равно не сходятся — пометка остаётся
            )
            if(saved.number != null && s.orders.any { it.id != saved.id && it.number?.trim() == saved.number }) {
                android.widget.Toast.makeText(ctx, "Заказ уже учтён", android.widget.Toast.LENGTH_SHORT).show()
                return@mutate s
            }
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
        // Исправление распознавания в одно касание: известные тарифы и способы оплаты — кнопками.
        val known = (listOf("Эконом", "Комфорт", "Комфорт+", "Бизнес") + Store.state.value.orders.mapNotNull { it.tariff }).distinct()
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { known.forEach { t -> Chip(t, tariff == t) { tariff = t } } }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Безналичные", "Наличные", "Корпоративный").forEach { m -> Chip(m, pay == m) { pay = if (pay == m) "" else m } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Field("Пробег, км", kmv, { kmv = it }, Modifier.weight(1f)); Field("Длительность, мм:сс", dur, { dur = it }, Modifier.weight(1f), number = false) }
        Field("Время завершения, ЧЧ:ММ (пусто — неизвестно)", end, { end = it }, number = false)
        if (o?.repaired == true) Note("Запятая в одной из сумм восстановлена распознаванием по контрольной сумме.")
    }
}
