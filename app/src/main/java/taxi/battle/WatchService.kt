package taxi.battle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
import android.provider.MediaStore.MediaColumns
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** После перезагрузки планшета возвращает службу, если смена не закрыта. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Store.init(ctx)
        if (Store.state.value.active != null) ctx.startForegroundService(Intent(ctx, WatchService::class.java))
    }
}

/** Живёт, пока идёт смена: ловит новые скриншоты, распознаёт, держит уведомление со статистикой. */
class WatchService : Service() {
    private val scope = MainScope()
    // ponytail: латинская модель ML Kit — кириллицу не читает, поэтому разбор идёт по числам и латинским двойникам
    // (см. Core.parse). Нужны новые тарифы или «Наличные» — добавлять двойники или менять движок на Tesseract с rus.
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private val seen = HashSet<Long>()
    private var since = 0L
    private var batch = 0
    private var batchJob: Job? = null
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = scan()
    }

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Telegram.start(this)
        since = System.currentTimeMillis() / 1000
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Смена", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, 1, notification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        contentResolver.registerContentObserver(EXTERNAL_CONTENT_URI, true, observer)
        scope.launch {
            Store.state.collectLatest {
                if (it.active == null) stopSelf()
                else while (true) { nm.notify(1, notification()); delay(60_000) }   // доход в час меняется со временем
            }
        }
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(observer)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val s = Store.state.value
        val now = System.currentTimeMillis()
        val shift = s.active
        val st = shift?.let { s.stats(it, now) }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(if (shift != null && st != null) "Смена${shift.number?.let { " №$it" } ?: ""}: ${pct1(st.net * 100.0 / shift.goal)} цели" else "Рабство Яндекса")
            .setContentText(st?.let { "${rub(it.income)} · ${it.perHour?.let { r -> rub(r) + "/ч" } ?: "темп —"} · ${it.orders} зак. · чистыми ${rub(it.net)}" } ?: "")
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    private fun scan() {
        val sel = "${MediaColumns.DATE_ADDED} >= ? AND (${MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaColumns.DISPLAY_NAME} LIKE ?)"
        runCatching {
            contentResolver.query(
                EXTERNAL_CONTENT_URI, arrayOf(MediaColumns._ID, MediaColumns.DATE_ADDED),
                sel, arrayOf(since.toString(), "%creenshot%", "%creenshot%"), "${MediaColumns.DATE_ADDED} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (seen.add(id)) process(ContentUris.withAppendedId(EXTERNAL_CONTENT_URI, id), c.getLong(1) * 1000)
                }
            }
        }.onFailure { Store.lastOcr.value = "Нет доступа к скриншотам: $it" }
    }

    private fun process(uri: Uri, shotAt: Long) {
        val image = runCatching { InputImage.fromFilePath(this, uri) }
            .getOrElse { Store.lastOcr.value = "Не прочитал файл: $it"; return }
        recognizer.process(image)
            .addOnSuccessListener { text ->
                val lines = text.textBlocks.flatMap { it.lines }
                    .sortedBy { it.boundingBox?.centerY() ?: 0 }.map { it.text }
                val p = parse(lines)
                Store.lastOcr.value = "${clock(shotAt)}\n" + lines.joinToString("\n") + "\n→ $p"
                android.util.Log.i("TaxiBattle", "$uri: ${lines.joinToString(" | ")} → $p")
                if (p.unreadable) Toast.makeText(this, "Не разобрал экран стоимости — внесите заказ вручную", Toast.LENGTH_LONG).show()
                if (p.cost == null && p.details == null) return@addOnSuccessListener
                val shiftId = Store.state.value.active?.id ?: return@addOnSuccessListener
                val now = System.currentTimeMillis()
                var before: ShiftStats? = null
                var done: Order? = null
                val s = Store.mutate { st ->
                    before = st.shifts.firstOrNull { it.id == shiftId }?.let { st.stats(it, now) }
                    st.ingest(shiftId, p, shotAt, Store::newId).also { done = it.completed }.state
                }
                val shift = s.shifts.firstOrNull { it.id == shiftId } ?: return@addOnSuccessListener
                val o = done
                if (o == null) {
                    if (p.cost != null) Toast.makeText(this, "Сумма принята: ${rub(p.cost.total)}. Жду экран деталей заказа.", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                val st = s.stats(shift, now)
                Toast.makeText(this, "Заказ ${st.orders}: ${rub(o.payout)} · чистыми ${rub(st.net)}" + (st.perHour?.let { " · ${rub(it)}/ч" } ?: ""), Toast.LENGTH_LONG).show()
                if (o.endAt != null) Telegram.send(s.orderReport(shift, o, now, before))
                else {
                    // Заказы задним числом идут пачкой: один сводный отчёт после паузы, а не сообщение на каждый.
                    batch++
                    batchJob?.cancel()
                    batchJob = scope.launch {
                        delay(45_000)
                        val cur = Store.state.value
                        cur.shifts.firstOrNull { it.id == shiftId }?.let { Telegram.send(cur.batchReport(it, batch, System.currentTimeMillis())) }
                        batch = 0
                    }
                }
            }
            .addOnFailureListener { Store.lastOcr.value = "Ошибка распознавания: $it" }
    }

    private companion object { const val CHANNEL = "shift" }
}
