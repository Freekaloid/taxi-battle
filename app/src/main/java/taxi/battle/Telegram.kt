package taxi.battle

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Бот живёт внутри приложения: сообщения уходят через очередь на диске (повтор при появлении сети),
 * команды читаются длинным опросом. Сервера нет, поэтому бот отвечает, только пока приложение запущено.
 * Токен хранится в закрытых настройках приложения и не попадает ни в отчёты, ни в экспорт.
 */
object Telegram {
    val status = MutableStateFlow("")
    private val wake = Semaphore(0)
    private var started = false
    private lateinit var app: Context

    fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("telegram", Context.MODE_PRIVATE)
    private val token get() = prefs(app).getString("token", "").orEmpty()
    private val chat get() = prefs(app).getString("chat", "").orEmpty()

    @Synchronized fun start(ctx: Context) {
        if (BuildConfig.DEBUG || started) return
        started = true
        app = ctx.applicationContext
        thread(isDaemon = true, name = "tg-out") { while (true) { runCatching { weekly() }; runCatching { drain() }; wake.tryAcquire(30, TimeUnit.SECONDS); wake.drainPermits() } }
        thread(isDaemon = true, name = "tg-in") { while (true) { if (runCatching { poll() }.isFailure) Thread.sleep(15_000) } }
    }

    fun send(html: String) {
        if (BuildConfig.DEBUG) return
        Store.enqueue(JSONObject().put("text", html)); wake.release()
    }

    fun sendFile(name: String, content: String) {
        if (BuildConfig.DEBUG) return
        val f = File(app.cacheDir, "out-${System.nanoTime()}-$name").apply { writeText(content) }
        Store.enqueue(JSONObject().put("file", f.path).put("name", name)); wake.release()
    }

    /** Четыре таблицы и полная история одним JSON. */
    fun sendExport() {
        val s = Store.state.value
        sendFile("orders.csv", "﻿" + s.ordersCsv()); sendFile("shifts.csv", "﻿" + s.shiftsCsv())
        sendFile("expenses.csv", "﻿" + s.expensesCsv()); sendFile("vehicles.csv", "﻿" + s.vehiclesCsv())
        sendFile("rabstvo-yandexa-history.json", Store.fullJson(s))
    }

    /** Картинка с подписью (до 1024 символов). Рисуется в фоне, чтобы не тормозить экран. */
    fun sendPhoto(name: String, caption: String = "", render: () -> ByteArray) = if (BuildConfig.DEBUG) null else thread(name = "tg-png") {
        runCatching {
            val f = File(app.cacheDir, "out-${System.nanoTime()}-$name").apply { writeBytes(render()) }
            Store.enqueue(JSONObject().put("file", f.path).put("name", name).put("photo", true).put("caption", caption.take(1024))); wake.release()
        }.onFailure { status.value = "Telegram: не удалось нарисовать картинку — $it" }
    }

    fun sendShiftCard(s: State, sh: Shift) = sendPhoto("shift.png") { Charts.shift(s, sh, System.currentTimeMillis()) }
    fun sendWeek(start: Long) {
        val s = Store.state.value
        send(s.weekReport(start))
        if (s.week(start).shifts.isNotEmpty()) sendPhoto("week.png") { Charts.week(s, start) }
    }

    /** Итоги недели — сами, в воскресенье после 21:00, один раз за неделю (пока приложение запущено). */
    private fun weekly() {
        val now = System.currentTimeMillis()
        if (mskDow(now) != 6 || mskHour(now) < 21) return
        val start = weekStart(now)
        val p = prefs(app)
        if (p.getLong("weekSent", 0) == start) return
        p.edit().putLong("weekSent", start).apply()
        if (Store.state.value.week(start).shifts.isNotEmpty()) sendWeek(start)
    }

    /** Один файл для анализа в ChatGPT или Claude. */
    fun sendAiExport() = sendFile("rabstvo-yandexa-for-ai.md", Store.state.value.aiExport(System.currentTimeMillis()))

    private fun drain() {
        if (token.isEmpty() || chat.isEmpty()) return
        while (true) {
            val (id, m) = Store.peek() ?: return
            if (m.has("file")) {
                val f = File(m.getString("file"))
                if (f.exists()) {
                    if (m.optBoolean("photo")) upload(m.getString("name"), f.readBytes(), "sendPhoto", "photo", m.optString("caption"))
                    else upload(m.getString("name"), f.readBytes())
                    f.delete()
                }
            } else call("sendMessage", "chat_id" to chat, "text" to m.getString("text"), "parse_mode" to "HTML")
            Store.sent(id)      // удаляется из очереди только после успешной отправки
            status.value = ""
        }
    }

    private fun poll() {
        if (token.isEmpty() || chat.isEmpty()) { Thread.sleep(5_000); return }
        val p = prefs(app)
        val res = JSONObject(call("getUpdates", "timeout" to "25", "offset" to p.getLong("offset", 0).toString(), timeoutMs = 35_000)).getJSONArray("result")
        for (i in 0 until res.length()) {
            val u = res.getJSONObject(i)
            p.edit().putLong("offset", u.getLong("update_id") + 1).apply()
            val msg = u.optJSONObject("message") ?: continue
            if (msg.optJSONObject("chat")?.optLong("id")?.toString() != chat) continue   // чужим чатам не отвечаем
            command(msg.optString("text").trim().substringBefore('@').lowercase())
        }
    }

    private fun command(cmd: String) {
        val s = Store.state.value
        val now = System.currentTimeMillis()
        val cur = s.active
        val last = cur ?: s.shifts.lastOrNull()
        when (cmd) {
            "/status" -> send(cur?.let { s.statusReport(it, now) } ?: "Смена не идёт.")
            "/last" -> send(last?.let { sh -> s.ordersOf(sh).lastOrNull { it.hasDetails }?.let { s.orderReport(sh, it, sh.end ?: now, null) } } ?: "Заказов пока нет.")
            "/report" -> send(last?.let { if (it.end != null) s.finalReport(it) else s.statusReport(it, now) } ?: "Смен пока нет.")
            "/history" -> send(s.historyReport())
            "/compare" -> send(s.compareReport(now))
            "/export" -> sendExport()
            "/ai" -> sendAiExport()
            "/chart" -> last?.let { sendShiftCard(s, it) } ?: send("Смен пока нет.")
            "/heat" -> sendPhoto("heat.png", "🗓 Неделя по часам: ₽ после удержаний за час работы") { Charts.heat(s, now) }
            "/week" -> sendWeek(weekStart(now))
            else -> send("Команды: /status — текущая смена, /chart — график смены, /last — последний заказ, /report — отчёт, /week — итоги недели, " +
                "/heat — карта по часам, /history — история, /compare — сравнение, /export — выгрузка данных, /ai — файл для анализа в ChatGPT")
        }
    }

    /** Блокирует поток. Сохраняет токен, находит чат по последнему сообщению боту и шлёт проверочное сообщение. */
    fun connect(ctx: Context, newToken: String) {
        if (BuildConfig.DEBUG) return
        val p = prefs(ctx)
        status.value = "Подключаюсь…"
        status.value = runCatching {
            var c = p.getString("chat", "").orEmpty().takeIf { p.getString("token", "") == newToken }.orEmpty()
            if (c.isEmpty()) {
                val updates = JSONObject(call("getUpdates", token = newToken)).getJSONArray("result")
                c = (updates.length() - 1 downTo 0).firstNotNullOfOrNull { i ->
                    updates.getJSONObject(i).optJSONObject("message")?.optJSONObject("chat")?.optLong("id")?.takeIf { it != 0L }
                }?.toString() ?: return@runCatching "Токен принят. Теперь напишите боту любое сообщение в Telegram и нажмите ещё раз."
            }
            call("sendMessage", "chat_id" to c, "text" to "Рабство Яндекса подключён. Команды: /status /chart /last /report /week /heat /history /compare /export /ai", token = newToken)
            p.edit().putString("token", newToken).putString("chat", c).apply()
            wake.release()
            "Telegram подключён, проверочное сообщение отправлено."
        }.getOrElse { "Telegram: ошибка — " + hide(it.toString(), newToken) }
    }

    private fun call(method: String, vararg params: Pair<String, String>, token: String = this.token, timeoutMs: Int = 15_000): String {
        val c = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = timeoutMs; c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.use { o -> o.write(params.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }.toByteArray()) }
        return body(c)
    }

    private fun upload(name: String, bytes: ByteArray, method: String = "sendDocument", field: String = "document", caption: String = "") {
        val b = "----taxi" + System.nanoTime()
        val c = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 60_000; c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
        c.outputStream.use { o ->
            o.write("--$b\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n$chat\r\n".toByteArray())
            if (caption.isNotEmpty()) {
                o.write("--$b\r\nContent-Disposition: form-data; name=\"caption\"\r\n\r\n$caption\r\n".toByteArray())
                o.write("--$b\r\nContent-Disposition: form-data; name=\"parse_mode\"\r\n\r\nHTML\r\n".toByteArray())
            }
            o.write("--$b\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"$name\"\r\nContent-Type: ${if (field == "photo") "image/png" else "application/octet-stream"}\r\n\r\n".toByteArray())
            o.write(bytes); o.write("\r\n--$b--\r\n".toByteArray())
        }
        body(c)
    }

    /** Токен не должен попасть в текст ошибки на экране: адрес запроса его содержит. */
    private fun hide(text: String, t: String) = if (t.isEmpty()) text else text.replace(t, "•••")

    private fun body(c: HttpURLConnection): String {
        if (c.responseCode != 200) {
            val err = c.errorStream?.bufferedReader()?.readText()?.take(200)?.let { hide(it, token) }
            status.value = "Telegram: не отправлено — HTTP ${c.responseCode} $err"
            error("HTTP ${c.responseCode} $err")
        }
        return c.inputStream.bufferedReader().readText()
    }
}
