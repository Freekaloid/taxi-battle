package taxi.battle

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

// Палитра и типографика из design/handoff: засечки для названий и крупных сумм, гротеск для подписей.
val BG = Color(0xFF101418)
val INK = Color(0xFFEEF1F4)
val DIM = Color(0xFFA6AFB9)
val GOLD = Color(0xFFEDC66C)
val PANEL = Color(0xFF1B222A)
val FIELD = Color(0xFF292E32)
val LINE = Color(0xFF303841)
val GOOD = Color(0xFF71D5A1)
val WARN = Color(0xFFF1BE67)
val BAD = Color(0xFFE17C7C)
val SERIF = FontFamily.SansSerif

@Composable
internal fun TaxiTheme(content: @Composable () -> Unit) {
    val colors=darkColorScheme(
        primary=GOLD,onPrimary=BG,primaryContainer=PANEL,onPrimaryContainer=GOLD,inversePrimary=GOLD,
        secondary=GOOD,onSecondary=BG,secondaryContainer=PANEL,onSecondaryContainer=INK,
        tertiary=GOLD,onTertiary=BG,tertiaryContainer=PANEL,onTertiaryContainer=INK,
        background=BG,onBackground=INK,surface=PANEL,onSurface=INK,
        surfaceVariant=PANEL,onSurfaceVariant=DIM,surfaceTint=Color.Transparent,
        surfaceDim=BG,surfaceBright=PANEL,surfaceContainerLowest=BG,surfaceContainerLow=PANEL,
        surfaceContainer=PANEL,surfaceContainerHigh=PANEL,surfaceContainerHighest=PANEL,
        inverseSurface=INK,inverseOnSurface=BG,error=BAD,onError=BG,errorContainer=PANEL,onErrorContainer=BAD,
        outline=LINE,outlineVariant=LINE)
    MaterialTheme(colorScheme=colors) {
        CompositionLocalProvider(LocalTonalElevationEnabled provides false) {
            Surface(Modifier.fillMaxSize(),color=BG,contentColor=INK,content=content)
        }
    }
}

@Composable fun Eyebrow(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), color = GOLD, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.7.sp, modifier = modifier)

@Composable fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, fontFamily = SERIF, fontSize = 27.sp, color = INK, modifier = modifier)
@Composable fun Note(text: String, modifier: Modifier = Modifier, color: Color = DIM) = Text(text, color = color, fontSize = 15.sp, modifier = modifier)

@Composable fun Metric(label: String, value: String, modifier: Modifier = Modifier, color: Color = INK, size: TextUnit = 22.sp) =
    Column(modifier) {
        Text(label, color = DIM, fontSize = 13.sp)
        Text(value, color = color, fontSize = size, fontWeight = FontWeight.Bold)
    }

@Composable fun Rule() = HorizontalDivider(color = LINE)

/** Панель с цветной полосой слева — блок плана и выделенные сведения. */
@Composable fun Panel(accent: Color = GOOD, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).background(PANEL)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent))
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }

@Composable fun Primary(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(6.dp),
        colors = ButtonDefaults.buttonColors(containerColor = GOLD, contentColor = BG)) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold) }

@Composable fun Secondary(text: String, modifier: Modifier = Modifier, color: Color = INK, onClick: () -> Unit) =
    OutlinedButton(onClick, modifier.heightIn(min = 52.dp), shape = RoundedCornerShape(6.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = FIELD, contentColor = color)) { Text(text, fontSize = 16.sp) }

@Composable fun Chip(text: String, selected: Boolean, onClick: () -> Unit) =
    Box(
        Modifier.heightIn(min = 48.dp).border(1.dp, if (selected) GOLD else LINE, RoundedCornerShape(6.dp))
            .background(if (selected) PANEL else Color.Transparent, RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (selected) GOLD else INK, fontSize = 15.sp) }

@Composable fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, number: Boolean = true) =
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default)

/** Поле для секрета (токен бота): по умолчанию звёздочки, «Показать» открывает значение. */
@Composable fun SecretField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, singleLine = true,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = { TextButton({ shown = !shown }) { Text(if (shown) "Скрыть" else "Показать", color = GOLD) } })
}

/** Строка таблицы: первая колонка шире и слева, остальные — справа. */
@Composable fun TableRow(cells: List<String>, header: Boolean = false, firstWeight: Float = 1.6f) =
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        cells.forEachIndexed { i, c ->
            Text(c, Modifier.weight(if (i == 0) firstWeight else 1f), color = if (header) DIM else INK, fontSize = if (header) 13.sp else 16.sp,
                fontWeight = if (i == 0 && !header) FontWeight.Bold else FontWeight.Normal, textAlign = if (i == 0) TextAlign.Start else TextAlign.End, maxLines = 2)
        }
    }

@Composable fun FormDialog(title: String, confirm: String, enabled: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit, extra: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = PANEL, titleContentColor = INK, textContentColor = INK,
        title = { Text(title, fontFamily = SERIF) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
        confirmButton = { TextButton(onConfirm, enabled = enabled) { Text(confirm, color = if (enabled) GOLD else DIM) } },
        dismissButton = { Row { extra(); TextButton(onDismiss) { Text("Отмена", color = DIM) } } },
    )

fun kopOf(s: String): Long? = s.replace(',', '.').replace(" ", "").toDoubleOrNull()?.let { Math.round(it * 100) }
fun rubField(k: Long?): String = k?.let { if (it % 100 == 0L) (it / 100).toString() else "%d.%02d".format(it / 100, abs(it % 100)) } ?: ""

/** «ЧЧ:ММ» → ближайший такой момент не позже [notAfter] (сегодня или вчера по Москве). */
fun timeOf(hhmm: String, notAfter: Long): Long? {
    val m = Regex("""^\s*(\d{1,2})[:. ](\d{2})\s*$""").find(hhmm) ?: return null
    val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
    if (h > 23 || mi > 59) return null
    val t = (notAfter + MSK_OFFSET) / DAY * DAY - MSK_OFFSET + h * HOUR + mi * 60_000L
    return if (t > notAfter) t - DAY else t
}

// ---------- Графики (без сторонних библиотек) ----------

private fun paint(color: Color, size: Float, right: Boolean = false, center: Boolean = false) = android.graphics.Paint().apply {
    this.color = color.toArgb(); textSize = size; isAntiAlias = true
    textAlign = if (right) android.graphics.Paint.Align.RIGHT else if (center) android.graphics.Paint.Align.CENTER else android.graphics.Paint.Align.LEFT
}

/** Линии по общей шкале; ось X — часы от начала смены. */
@Composable fun LineChart(series: List<Triple<String, Color, List<Pair<Float, Float>>>>, modifier: Modifier = Modifier, unit: String = "₽", height: Dp = 190.dp, startTime: Long? = null) {
    val maxX = series.flatMap { it.third }.maxOfOrNull { it.first }?.coerceAtLeast(1f) ?: 1f
    val maxY = series.flatMap { it.third }.maxOfOrNull { it.second }?.coerceAtLeast(1f) ?: 1f
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val left = 64.dp.toPx(); val bottom = size.height - 22.dp.toPx(); val w = size.width - left
            val ts = 12.sp.toPx()
            val divisions=if(startTime==null) 2 else 3
            val dash=androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx()))
            for (i in 0..divisions) {
                val y = bottom - bottom * i / divisions * 0.94f
                drawLine(LINE, Offset(left, y), Offset(size.width, y), 1f,pathEffect=if(startTime!=null && i>0) dash else null)
                drawContext.canvas.nativeCanvas.drawText("%,.0f".format(maxY * i / divisions).replace(',', ' ') + " $unit", left - 8.dp.toPx(), y + ts / 3, paint(DIM, ts, right = true))
            }
            val step = if (maxX > 8) 2 else 1
            for (h in 0..maxX.toInt() step step) drawContext.canvas.nativeCanvas.drawText(startTime?.let { clock(it+h*HOUR) } ?: "$h ч", left + w * h / maxX, size.height - 4.dp.toPx(), paint(DIM, ts, center = true))
            for ((index, seriesItem) in series.withIndex()) {
                val (_,color,pts)=seriesItem
                if (pts.size < 2) continue
                val path = Path()
                pts.forEachIndexed { i, (x, y) ->
                    val px = left + w * x / maxX; val py = bottom - bottom * 0.94f * y / maxY
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                if(startTime!=null && index==0) {
                    val filled=Path().apply {
                        addPath(path)
                        lineTo(left+w*pts.last().first/maxX,bottom)
                        lineTo(left+w*pts.first().first/maxX,bottom)
                        close()
                    }
                    drawPath(filled,color.copy(alpha=.18f))
                }
                drawPath(path, color, style = Stroke(2.5.dp.toPx(),pathEffect=if(startTime!=null && index>0) dash else null))
                pts.last().let { (x, y) -> drawCircle(color, 5.dp.toPx(), Offset(left + w * x / maxX, bottom - bottom * 0.94f * y / maxY)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            for ((name, color, _) in series) Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(color, RoundedCornerShape(50))); Text("  $name", color = DIM, fontSize = 13.sp)
            }
        }
    }
}

/** Столбцы с подписью значения над каждым; null — данных нет (не ноль). */
@Composable fun Bars(labels: List<String>, values: List<Float?>, modifier: Modifier = Modifier, height: Dp = 200.dp, color: (Int, Float) -> Color = { _, _ -> GOLD }, format: (Float) -> String = { "%,.0f".format(it).replace(',', ' ') }) {
    val max = values.filterNotNull().maxOfOrNull { abs(it) }?.coerceAtLeast(1f) ?: 1f
    Canvas(modifier.fillMaxWidth().height(height)) {
        val ts = 12.sp.toPx(); val bottom = size.height - 22.dp.toPx(); val top = ts + 6.dp.toPx()
        val slot = size.width / labels.size
        drawLine(LINE, Offset(0f, bottom), Offset(size.width, bottom), 1f)
        labels.forEachIndexed { i, l ->
            val cx = slot * i + slot / 2
            drawContext.canvas.nativeCanvas.drawText(l, cx, size.height - 4.dp.toPx(), paint(DIM, ts, center = true))
            val v = values[i]
            if (v == null) { drawContext.canvas.nativeCanvas.drawText("—", cx, bottom - 6.dp.toPx(), paint(DIM, ts, center = true)); return@forEachIndexed }
            val h = (bottom - top) * abs(v) / max
            drawRect(color(i, v), Offset(cx - slot * 0.3f, bottom - h), Size(slot * 0.6f, h))
            drawContext.canvas.nativeCanvas.drawText(format(v), cx, bottom - h - 5.dp.toPx(), paint(INK, ts, center = true))
        }
    }
}

/** Доля времени с пассажиром и вне поездок одной полосой. */
@Composable fun SplitBar(a: Long, b: Long, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().height(8.dp)) {
        if (a > 0) Box(Modifier.weight(a.toFloat()).fillMaxHeight().background(GOLD))
        if (b > 0) Box(Modifier.weight(b.toFloat()).fillMaxHeight().background(LINE))
    }

/**
 * Тепловая карта: строки × столбцы, значение в копейках (₽ за час). Цвет — от тёмного (минимум) к зелёному (максимум);
 * null — данных нет, клетка пустая с прочерком, а не «ноль».
 */
@Composable fun Heatmap(rows: List<String>, cols: List<String>, values: List<Long?>, modifier: Modifier = Modifier, cell: Dp = 38.dp) {
    val known = values.filterNotNull()
    val lo = known.minOrNull() ?: 0L; val hi = known.maxOrNull() ?: 0L
    Canvas(modifier.fillMaxWidth().height(cell * (rows.size + 1))) {
        val ts = 13.sp.toPx(); val left = 44.dp.toPx(); val h = cell.toPx(); val w = (size.width - left) / cols.size; val gap = 2.dp.toPx()
        cols.forEachIndexed { c, name -> drawContext.canvas.nativeCanvas.drawText(name, left + w * c + w / 2, h * 0.65f, paint(DIM, ts, center = true)) }
        rows.forEachIndexed { r, name ->
            val y = h * (r + 1)
            drawContext.canvas.nativeCanvas.drawText(name, 0f, y + h * 0.62f, paint(DIM, ts))
            for (c in cols.indices) {
                val v = values[r * cols.size + c]
                val x = left + w * c
                val f = if (v == null || hi == lo) 0.5f else (v - lo).toFloat() / (hi - lo)
                drawRect(if (v == null) FIELD else lerp(PANEL, GOOD, 0.15f + 0.85f * f), Offset(x + gap, y + gap), Size(w - 2 * gap, h - 2 * gap))
                val label = v?.let { "%,d".format((it + 50) / 100).replace(',', ' ') } ?: "—"
                drawContext.canvas.nativeCanvas.drawText(label, x + w / 2, y + h * 0.62f, paint(if (v != null && f > 0.6f) BG else if (v == null) DIM else INK, ts, center = true))
            }
        }
    }
}
