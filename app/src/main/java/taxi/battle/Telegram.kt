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
internal fun BotPage.markup(): JSONObject {
    val rows=org.json.JSONArray()
    val layout = buttons.take(fullWidthRows).map { listOf(it) } + buttons.drop(fullWidthRows).chunked(2)
    layout.forEach { row ->
        rows.put(org.json.JSONArray(row.map { (name,data) -> JSONObject().put("text",name).put("callback_data",data) }))
    }
    return JSONObject().put("inline_keyboard",rows)
}
internal fun BotPage.message() = JSONObject().put("text",text).put("reply_markup",markup().toString()).also { msg ->
    picture?.let { msg.put("picture",it.snapshot()).put("caption",caption) }
}
internal fun BotPage.withOrigin(id:Long?):BotPage {
    if(id==null)return this
    val back="order:$id"
    val links=buttons.map { (label,action)->label to (if(action==back) action else "$action|$id") }
    return copy(buttons=if(buttons.any { it.second==back || it.second=="detail:$id" }) links else links+("← К заказу" to back))
}

/** Сетевой сбой оставляет сообщение в очереди. Любая другая ошибка повторится на каждой попытке, поэтому такое сообщение пропускается. */
internal fun sendNext(store:OrderStore,dropped:(Exception)->Unit={},deliver:(JSONObject)->Unit):Boolean {
    val (id,message)=store.peek() ?: return false
    try { deliver(message) } catch(e:java.io.IOException) { throw e } catch(e:Exception) { dropped(e) }
    store.sent(id)
    return true
}

internal fun deliverPage(message:JSONObject,chat:String,post:(String,Map<String,String>)->Unit) {
    val params=mutableMapOf("chat_id" to chat,"text" to message.getString("text"),"parse_mode" to "HTML")
    if(message.has("reply_markup")) params["reply_markup"]=message.getString("reply_markup")
    post("sendMessage",params)
}

internal fun privateOwner(msg:JSONObject?,owner:String):Boolean {
    val chat=msg?.optJSONObject("chat") ?: return false
    return owner.isNotBlank() && chat.optString("type")=="private" && chat.optString("id")==owner
}

internal fun pairingOwner(msg:JSONObject,challenge:String,existingOwner:String?):String? {
    val id=msg.optJSONObject("from")?.optString("id") ?: return null
    if(!privateOwner(msg,id) || msg.optString("text")!="/start $challenge") return null
    return id.takeIf { existingOwner==null || existingOwner==id }
}

internal fun callbackPage(query:JSONObject,owner:String,state:State,now:Long,
    display:(BotPage,Long,Boolean)->Unit,answer:(String)->Unit) {
    val msg=query.optJSONObject("message") ?: return
    if(!privateOwner(msg,owner) || query.optJSONObject("from")?.optString("id")!=owner)return
    val data=query.optString("data")
    val page=state.botPage(data.substringBefore('|'),now) ?: return
    answer(query.getString("id"))
    val origin=data.substringAfter('|',"").toLongOrNull() ?: data.takeIf { it.startsWith("detail:") || it.startsWith("order:") }?.substringAfter(':')?.toLongOrNull()
    display(page.withOrigin(origin),msg.getLong("message_id"),msg.has("photo"))
}
private class UneditableMessage:Exception()
private class RejectedPhoto:Exception()
private fun postEdit(params:Map<String,String>,post:(String,Map<String,String>)->Unit):Boolean = try {
    post("editMessageText",params)
    true
} catch(_:UneditableMessage) { false }

object Telegram {
    val disabled get() = !::app.isInitialized || !app.getSharedPreferences("pilot_mode",Context.MODE_PRIVATE).getBoolean("working",false)
    private val verified get() = prefs(app).getBoolean("ownerVerified",false)
    private var challenge = ""
    private var expires = 0L
    val status = MutableStateFlow("")
    private val wake = Semaphore(0)
    private var started = false
    private lateinit var app: Context

    fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("telegram", Context.MODE_PRIVATE)
    private val token get() = prefs(app).getString("token", "").orEmpty()
    private val chat get() = prefs(app).getString("chat", "").orEmpty()

    @Synchronized fun start(ctx: Context) {
        if (started) return
        started = true
        app = ctx.applicationContext
        thread(isDaemon = true, name = "tg-out") { while (true) { runCatching { if(!disabled) Store.periodic(System.currentTimeMillis()) }; runCatching { drain() }.onFailure { status.value="Отправка отложена. Очередь сохранена." }; wake.tryAcquire(30, TimeUnit.SECONDS); wake.drainPermits() } }
        thread(isDaemon = true, name = "tg-in") { while (true) { if (runCatching { poll() }.isFailure) Thread.sleep(15_000) } }
    }

    fun send(html: String) {
        if (disabled) return
        Store.enqueue(JSONObject().put("text", html)); wake.release()
    }

    fun sendFile(name: String, content: String) {
        if (disabled) return
        val f = File(app.cacheDir, "out-${System.nanoTime()}-$name").apply { writeText(content) }
        Store.enqueue(JSONObject().put("file", f.path).put("name", name)); wake.release()
    }

    /** Четыре таблицы и полная история одним JSON. */
    fun sendExport() {
        val s = Store.state.value
        sendFile("orders.csv", "\uFEFF" + s.ordersCsv()); sendFile("shifts.csv", "\uFEFF" + s.shiftsCsv())
        sendFile("expenses.csv", "\uFEFF" + s.expensesCsv()); sendFile("vehicles.csv", "\uFEFF" + s.vehiclesCsv())
        sendFile("rabstvo-yandexa-history.json", Store.fullJson(s))
    }

    /** Картинка с подписью (до 1024 символов). Рисуется в фоне, чтобы не тормозить экран. */
    fun sendPhoto(name: String, caption: String = "", render: () -> ByteArray) = if (disabled) null else thread(name = "tg-png") {
        runCatching {
            val f = File(app.cacheDir, "out-${System.nanoTime()}-$name").apply { writeBytes(render()) }
            Store.enqueue(JSONObject().put("file", f.path).put("name", name).put("photo", true).put("caption", caption.take(1024))); wake.release()
        }.onFailure { status.value = "Telegram: не удалось подготовить изображение." }
    }

    fun sendShiftCard(s: State, sh: Shift) = sendPhoto("shift.png") { Charts.shift(s, sh, System.currentTimeMillis()) }

    /** Один файл для анализа в ChatGPT или Claude. */
    fun sendAiExport() = sendFile("rabstvo-yandexa-for-ai.md", Store.state.value.aiExport(System.currentTimeMillis()))

    private fun drain() {
        if (disabled || !verified || token.isEmpty() || chat.isEmpty()) return
        while (!disabled && verified) {
            val delivered=sendNext(Store,{ status.value="Telegram не принял одно сообщение, оно пропущено." }) { m ->
                val key=m.optString("event")
                if(key.startsWith("interval:") && key.substringAfter(':').substringBefore(':').toLongOrNull()!=Store.state.value.active?.id)
                    return@sendNext
                if(m.has("file")) {
                    val file=File(m.getString("file"))
                    if(file.exists()) {
                        if(m.optBoolean("photo")) upload(m.getString("name"),file.readBytes(),"sendPhoto","photo",m.optString("caption"))
                        else upload(m.getString("name"),file.readBytes())
                        file.delete()
                    }
                } else deliverReport(m)
            }
            if(!delivered) return
            status.value = ""
        }
    }

    private val graphics get() = prefs(app).getBoolean("graphics",true)

    private fun deliverReport(m:JSONObject,id:Long?=null,wasPhoto:Boolean=false) {
        val picture=m.optJSONObject("picture")
        val markup=m.optString("reply_markup")
        val bytes=if(graphics && picture!=null) runCatching { ReportArt.png(picture.reportCard()) }.getOrNull() else null
        if(bytes!=null) {
            val caption=m.optString("caption")
            try {
                if(id!=null) {
                    val media=JSONObject().put("type","photo").put("media","attach://photo").put("caption",caption)
                    upload("report.png",bytes,"editMessageMedia","photo",extra=mapOf("message_id" to id.toString(),"media" to media.toString(),"reply_markup" to markup))
                } else upload("report.png",bytes,"sendPhoto","photo",caption,mapOf("reply_markup" to markup))
                return
            } catch(_:UneditableMessage) {
                upload("report.png",bytes,"sendPhoto","photo",caption,mapOf("reply_markup" to markup))
                return
            } catch(_:RejectedPhoto) { /* Telegram explicitly rejected the image. */ }
        }
        if(id!=null) {
            val text=m.getString("text")
            if(wasPhoto && text.length<=1024) {
                try { post("editMessageCaption",mapOf("chat_id" to chat,"message_id" to id.toString(),"caption" to text,"parse_mode" to "HTML","reply_markup" to markup));return }
                catch(_:UneditableMessage) { }
            } else if(!wasPhoto && postEdit(mapOf("chat_id" to chat,"message_id" to id.toString(),"text" to text,"parse_mode" to "HTML","reply_markup" to markup),::post)) return
        }
        deliverPage(m,chat,::post)
    }

    private fun handleButton(q:JSONObject) {
        callbackPage(q,chat,Store.state.value,System.currentTimeMillis(),
            { page,id,photo -> deliverReport(page.message(),id,photo) },
            { id -> post("answerCallbackQuery",mapOf("callback_query_id" to id)) })
    }
    private fun poll() {
        if (disabled || !verified || token.isEmpty() || chat.isEmpty()) { Thread.sleep(5_000); return }
        val p = prefs(app)
        val res = JSONObject(call("getUpdates", "timeout" to "25", "offset" to p.getLong("offset", 0).toString(), timeoutMs = 35_000)).getJSONArray("result")
        for (i in 0 until res.length()) {
            val u = res.getJSONObject(i)
            if(disabled || !verified) return
            val callback=u.optJSONObject("callback_query")
            val msg=u.optJSONObject("message")
            // Сетевой сбой — повтор с того же обновления; иначе обновление пропускается, чтобы не зациклить опрос.
            try {
                if(callback!=null) handleButton(callback)
                else if(privateOwner(msg,chat) && msg?.optJSONObject("from")?.optString("id")==chat)
                    command(msg.optString("text").trim().substringBefore('@').lowercase())
            } catch(e:java.io.IOException) { throw e } catch(_:Exception) { }
            p.edit().putLong("offset", u.getLong("update_id") + 1).commit()
        }
    }

    private fun command(cmd: String) {
        val s = Store.state.value
        val now = System.currentTimeMillis()
        val cur = s.active
        val last = cur ?: s.shifts.lastOrNull()
        when (cmd) {
            "/status", "/report" -> Store.enqueue((if(cmd=="/report" && last!=null) s.shiftPage(last,now) else s.botPage("shift",now)!!).message())
            "/last" -> Store.enqueue((s.orders.maxByOrNull { it.sortKey }?.let { s.botPage("order:"+it.id,System.currentTimeMillis()) } ?: BotPage("Заказов пока нет.",emptyList())).message())
            "/start","/menu" -> Store.enqueue(s.botPage("menu",now)!!.message())
            "/history" -> Store.enqueue(s.botPage("history",now)!!.message())
            "/stats","/compare","/week" -> Store.enqueue(s.botPage(if(cmd=="/week") "week" else "today",now)!!.message())
            "/export" -> sendExport()
            "/ai" -> sendAiExport()
            "/chart" -> last?.let { sendShiftCard(s, it) } ?: send("Смен пока нет.")
            "/heat" -> sendPhoto("heat.png", "🗓 Неделя по часам: ₽ после удержаний за час работы") { Charts.heat(s, now) }
            else -> send("Откройте /menu для просмотра смены, заказов и статистики. Файлы доступны через /export.")
        }
        wake.release()
    }

    // The local challenge must be echoed from a private chat by that same user.
    @Synchronized fun connect(ctx:Context,newToken:String) {
        if(disabled) { status.value="Сначала включите рабочий режим."; return }
        val p=prefs(ctx)
        if(!newToken.matches(Regex("""\d+:[A-Za-z0-9_-]+"""))) { status.value="Проверьте токен бота."; return }
        if(verified && token==newToken) { status.value="Привязка владельца подтверждена."; return }
        val now=android.os.SystemClock.elapsedRealtime()
        if(challenge.isEmpty() || now>=expires) {
            challenge=java.util.UUID.randomUUID().toString().replace("-","").take(12)
            expires=now+600000
            status.value="В личном чате с ботом отправьте /start $challenge и снова нажмите «Подключить» в течение 10 минут."
            return
        }
        status.value=runCatching {
            val updates=JSONObject(call("getUpdates",token=newToken)).getJSONArray("result")
            for(i in 0 until updates.length()) {
                val u=updates.getJSONObject(i)
                val msg=u.optJSONObject("message") ?: continue
                val id=pairingOwner(msg,challenge,chat.takeIf { verified }) ?: continue
                check(p.edit().putString("token",newToken).putString("chat",id).putBoolean("ownerVerified",true)
                    .putLong("offset",u.getLong("update_id")+1).commit())
                challenge=""
                wake.release()
                return@runCatching "Личный чат владельца подтверждён."
            }
            "Команда пока не найдена. Отправьте /start $challenge в личный чат бота."
        }.getOrElse { "Не удалось проверить привязку. Проверьте сеть и токен." }
    }

    private fun post(method:String,params:Map<String,String>) {
        if(disabled || !verified) throw java.io.IOException("Telegram paused")
        call(method,*params.toList().toTypedArray())
    }

    private fun call(method: String, vararg params: Pair<String, String>, token: String = this.token, timeoutMs: Int = 15_000): String {
        val c = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = timeoutMs; c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.use { o -> o.write(params.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }.toByteArray()) }
        return body(c)
    }

    private fun upload(name: String, bytes: ByteArray, method: String = "sendDocument", field: String = "document", caption: String = "", extra: Map<String,String> = emptyMap()):String {
        if(disabled || !verified) throw java.io.IOException("Telegram paused")
        val b = "----taxi" + System.nanoTime()
        val c = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 60_000; c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
        c.outputStream.use { o ->
            o.write("--$b\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n$chat\r\n".toByteArray())
            for((k,v) in extra) o.write("--$b\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n".toByteArray())
            if (caption.isNotEmpty()) {
                o.write("--$b\r\nContent-Disposition: form-data; name=\"caption\"\r\n\r\n$caption\r\n".toByteArray())
                o.write("--$b\r\nContent-Disposition: form-data; name=\"parse_mode\"\r\n\r\nHTML\r\n".toByteArray())
            }
            o.write("--$b\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"$name\"\r\nContent-Type: ${if (field == "photo") "image/png" else "application/octet-stream"}\r\n\r\n".toByteArray())
            o.write(bytes); o.write("\r\n--$b--\r\n".toByteArray())
        }
        return body(c)
    }

    private fun body(c: HttpURLConnection): String {
        try {
            if(c.responseCode!=200) {
                val description=c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if(c.responseCode==400 && (description.contains("message to edit not found") || description.contains("message can't be edited"))) throw UneditableMessage()
                if(c.responseCode==400 && (description.contains("PHOTO_INVALID") || description.contains("IMAGE_PROCESS_FAILED") || description.contains("PHOTO_EXT_INVALID"))) throw RejectedPhoto()
                if(c.responseCode==400 && description.contains("message is not modified")) return "{}"
                if(c.responseCode==400 && description.contains("query is too old")) return "{}"
                if(c.responseCode==400 || c.responseCode==413) error("Telegram HTTP ${c.responseCode}")
                throw java.io.IOException("Telegram HTTP ${c.responseCode}")
            }
            return c.inputStream.bufferedReader().use { it.readText() }.also { check(JSONObject(it).optBoolean("ok")) }
        } finally { c.disconnect() }
    }
}
