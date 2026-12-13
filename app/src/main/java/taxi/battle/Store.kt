package taxi.battle

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

// ponytail: SQLite как хранилище документов (строка = JSON-объект с числовым id) вместо Room.
// Запись построчная и транзакционная, схема меняется без миграций таблиц; всё состояние держится в памяти
// (тысячи заказов в год). Переходить на Room с типизированными колонками — когда понадобятся выборки в SQL.
object Store : OrderStore()

open class OrderStore(private val databaseName: String = "taxi.db", private val testReporting: Boolean = false) {
    val state = MutableStateFlow(State())
    /** Текст последнего распознанного скриншота — для разбора ошибок распознавания. */
    val lastOcr = MutableStateFlow("")
    private var db: SQLiteDatabase? = null
    private var working: () -> Boolean = { testReporting }
    private lateinit var archive: BackupArchive
    val backups = MutableStateFlow<List<BackupInfo>>(emptyList())
    private val seq = AtomicLong(0)

    fun newId(): Long = seq.updateAndGet { max(it + 1, System.currentTimeMillis()) }

    @Synchronized fun init(ctx: Context) {
        if (db != null) return
        val d = object : SQLiteOpenHelper(ctx.applicationContext, databaseName, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                for (t in listOf("shifts", "orders", "entries", "loose")) db.execSQL("CREATE TABLE $t (id INTEGER PRIMARY KEY, json TEXT NOT NULL)")
                db.execSQL("CREATE TABLE kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
                db.execSQL("CREATE TABLE outbox (id INTEGER PRIMARY KEY AUTOINCREMENT, json TEXT NOT NULL)")
            }
            override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
        }.writableDatabase
        d.execSQL("CREATE TABLE IF NOT EXISTS telegram_events (event TEXT PRIMARY KEY NOT NULL)")
        if(databaseName=="taxi.db") {
            val mode=ctx.getSharedPreferences("pilot_mode", Context.MODE_PRIVATE)
            working={ mode.getBoolean("working",false) }
        }
        val archiveFile=if(databaseName=="taxi.db") File(ctx.noBackupFilesDir,"history-backups.db") else File(databaseName+".backups")
        archive=BackupArchive(d,archiveFile)
        db = d
        val settings = d.rawQuery("SELECT v FROM kv WHERE k='settings'", null).use { if (it.moveToNext()) settings(JSONObject(it.getString(0))) else Settings() }
        state.value = State(settings, rows(d,"shifts", ::shift).sortedBy { it.start }, rows(d,"orders", ::order), rows(d,"entries", ::entry), rows(d,"loose", ::loose))
        seq.set(state.value.run { (shifts.map { it.id } + orders.map { it.id } + entries.map { it.id } + loose.map { it.id }).maxOrNull() ?: 0 })

        // Перенос истории из версии 0.1 (shifts.json). Файл не удаляется, а переименовывается.
        val legacy = File(ctx.applicationContext.filesDir, "shifts.json")
        if (databaseName == "taxi.db" && legacy.exists() && state.value.shifts.isEmpty()) runCatching {
            val a = JSONArray(legacy.readText())
            val old = List(a.length()) { i ->
                val s = a.getJSONObject(i); val os = s.getJSONArray("orders")
                LegacyShift(s.getLong("start"), s.optLongOrNull("end"), s.getBoolean("bought"), List(os.length()) { j ->
                    val o = os.getJSONObject(j)
                    LegacyOrder(o.getLong("time"), o.getDouble("fare"), o.getDouble("service"), o.getDouble("park"), o.getDouble("other"), o.getDouble("total"),
                        o.getBoolean("checked"), o.optStringOrNull("number"), o.optStringOrNull("tariff"), if (o.isNull("km")) null else o.getDouble("km"), o.optIntOrNull("dur"))
                })
            }
            mutate { it.migrateLegacy(old, ::newId) }
            legacy.renameTo(File(legacy.path + ".migrated"))
        }.onFailure { lastOcr.value = "Не удалось перенести старую историю: $it" }
        dailyCheck()
        if(databaseName=="taxi.db") DailyBackupJob.schedule(ctx.applicationContext)
    }

    private fun <T> rows(db: SQLiteDatabase, table: String, decode: (JSONObject) -> T): List<T> =
        db.rawQuery("SELECT id,CASE WHEN length(CAST(json AS BLOB))<=524288 THEN json END FROM $table ORDER BY id",null).use { cursor ->
            buildList {
                while(cursor.moveToNext()) {
                    val text=if(cursor.isNull(1)) largeDocument(db,table,cursor.getLong(0)) else cursor.getString(1)
                    add(decode(JSONObject(text)))
                }
            }
        }

    private fun largeDocument(db:SQLiteDatabase,table:String,id:Long):String {
        val out=java.io.ByteArrayOutputStream()
        do {
            val chunk=db.rawQuery("SELECT substr(CAST(json AS BLOB),?,65536) FROM $table WHERE id=?",
                arrayOf((out.size()+1).toString(),id.toString())).use { check(it.moveToFirst()); it.getBlob(0) }
            out.write(chunk)
        } while(chunk.size==65536)
        return out.toString("UTF-8")
    }

    internal fun close() { db?.close(); db = null }

    /** Единственный путь изменения данных: считает новое состояние и построчно пишет разницу в одной транзакции. */
    @Synchronized fun mutate(reportOrders: Boolean=false, reportEnd: Boolean=false, f: (State) -> State): State =
        change(reportOrders,reportEnd,false,f)

    private fun change(reportOrders:Boolean,reportEnd:Boolean,restoring:Boolean,f:(State)->State):State {
        val old = state.value
        val new = f(old)
        if (new == old) return old
        val d = db ?: return new.also { state.value = it }
        d.beginTransaction()
        try {
            fun <T> sync(t: String, a: List<T>, b: List<T>, id: (T) -> Long, json: (T) -> JSONObject) {
                if (a === b) return
                val before = a.associateBy(id)
                val after = b.associateBy(id)
                for ((k, v) in after) if (before[k] != v) {
                    val row = ContentValues().apply { put("id", k); put("json", json(v).toString()) }
                    check(d.insertWithOnConflict(t, null, row, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
                }
                for (k in before.keys - after.keys) check(d.delete(t, "id=?", arrayOf(k.toString()))==1)
            }
            sync("shifts", old.shifts, new.shifts, { it.id }, ::json)
            sync("orders", old.orders, new.orders, { it.id }, ::json)
            sync("entries", old.entries, new.entries, { it.id }, ::json)
            sync("loose", old.loose, new.loose, { it.id }, ::json)
            if(working() && reportOrders) {
                val known=old.orders.associateBy { it.id }
                for(o in new.orders) {
                    val previous=known[o.id]
                    if(previous==null) orderEvent(d,new,o,System.currentTimeMillis())
                }
            }
            if(working() && reportEnd) {
                val ended=old.active?.let { active -> new.shifts.singleOrNull { it.id==active.id && it.end!=null } }
                if(ended!=null) event(d,"end:${ended.id}",new.shiftPage(ended,ended.end!!,"Итог смены"))
            }
            if (old.settings != new.settings) check(d.insertWithOnConflict("kv", null, ContentValues().apply { put("k", "settings"); put("v", json(new.settings).toString()) }, SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
            val now=System.currentTimeMillis()
            if(restoring) {
                // Imported facts have already happened. Leave pending deliveries and all existing receipts intact.
                fun receipt(key:String) = d.execSQL("INSERT OR IGNORE INTO telegram_events(event) VALUES(?)",arrayOf(key))
                new.orders.forEach { receipt("order:${it.id}") }
                new.shifts.filter { it.end!=null }.forEach { receipt("end:${it.id}") }
                new.active?.let { receipt("interval:${it.id}:${(now-it.start)/(3*HOUR)}") }
            }
            if(new.copy(recent=null)!=old.copy(recent=null)) archive.automatic(d,new,now,true,
                !restoring && old.shifts.any { sh -> sh.end==null && new.shifts.any { it.id==sh.id && it.end!=null } }) { fullJson(new) }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
        backups.value=archive.list(d)
        state.value = new
        return new
    }

    @Synchronized internal fun saveCollected(candidate: PilotAssessment, now: Long, date: java.time.LocalDate? = null): PilotStop {
        val database = checkNotNull(db)
        database.beginTransaction()
        val decision: SaveDecision
        val updated: State
        try {
            val current = state.value.copy(shifts = rows(database,"shifts",::shift).sortedBy { it.start },
                orders = rows(database,"orders",::order), loose = rows(database,"loose",::loose))
            decision = candidate.resolve(current,now,date)
            val added = decision.order?.copy(id = newId())
            updated = if (added == null) current else {
                val row = ContentValues().apply { put("id",added.id); put("json",json(added).toString()) }
                database.insertOrThrow("orders",null,row)
                current.copy(orders = current.orders + added).also { saved ->
                    if(working()) orderEvent(database,saved,added,now)
                }
            }
            if(added!=null) archive.automatic(database,updated,now,true,false) { fullJson(updated) }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        backups.value=archive.list(database)
        state.value = updated
        return decision.code
    }

    // ---------- Очередь отправки в Telegram: переживает отсутствие сети и перезапуск ----------

    private fun orderEvent(d:SQLiteDatabase,s:State,o:Order,now:Long) {
        if(!o.reportVerified) return
        val shift=s.shifts.singleOrNull { it.id==o.shiftId } ?: return
        val milestone="purchase:${shift.id}"
        val covered=s.purchaseCoveredBy(o,shift) && !d.rawQuery(
            "SELECT 1 FROM telegram_events WHERE event=?",arrayOf(milestone)).use { it.moveToFirst() }
        if(event(d,"order:${o.id}",s.orderSummary(o,shift,now,covered).withOrigin(o.id)) && covered) {
            d.execSQL("INSERT INTO telegram_events(event) VALUES(?)",arrayOf(milestone))
        }
    }

    private fun event(d:SQLiteDatabase,key:String,page:BotPage):Boolean {
        val inserted=d.insertWithOnConflict("telegram_events",null,ContentValues().apply { put("event",key) },SQLiteDatabase.CONFLICT_IGNORE)
        if(inserted!=-1L) d.insertOrThrow("outbox",null,ContentValues().apply { put("json",page.message().put("event",key).toString()) })
        return inserted!=-1L
    }

    @Synchronized internal fun periodic(now:Long) {
        val d=db ?: return
        val s=state.value
        val sh=s.active ?: return
        if(!working() || sh.id==1796562285408L) return
        val slot=(now-sh.start)/(3*HOUR)
        if(slot<1) return
        val key="interval:${sh.id}:$slot"
        if(d.rawQuery("SELECT 1 FROM telegram_events WHERE event=?",arrayOf(key)).use { it.moveToFirst() }) return
        d.beginTransaction()
        try {
            event(d,key,s.shiftPage(sh,now,"С начала смены · ${clock(now)}"))
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }

    @Synchronized fun enqueue(msg: JSONObject) { db?.insert("outbox", null, ContentValues().apply { put("json", msg.toString()) }) }
    @Synchronized fun peek(): Pair<Long, JSONObject>? = db?.rawQuery("SELECT id, json FROM outbox ORDER BY id LIMIT 1", null)?.use { if (it.moveToNext()) it.getLong(0) to JSONObject(it.getString(1)) else null }
    @Synchronized fun sent(id: Long) { db?.delete("outbox", "id=?", arrayOf(id.toString())) }

    // ---------- Действия со сменой ----------

    fun startShift(car: String, start: Long, bought: Boolean, buyCost: Long, plannedEnd: Long, plannedFuel: Long, odo: Int?) = mutate { s ->
        val st = s.settings
        val draft = Shift(
            id = newId(), number = if (start >= st.experimentStart) s.nextShiftNumber() else null, car = car, start = start, plannedEnd = plannedEnd,
            bought = bought, buyCost = if(bought) buyCost else 0, plannedFuel = plannedFuel, goal = st.goalFor(bought), odoStart = odo,
        )
        val norm = s.histNorm(draft)   // фиксируется на момент начала смены
        s.copy(shifts = (s.shifts + draft.copy(histNorm = norm?.first, histNormN = norm?.second ?: 0)).sortedBy { it.start })
    }

    fun updateShift(id: Long, reportEnd:Boolean=false, f: (Shift) -> Shift) = mutate(reportEnd=reportEnd) { s -> s.copy(shifts = s.shifts.map { if (it.id == id) f(it) else it }.sortedBy { it.start }) }

    fun toggleBreak(now: Long) = state.value.active?.let { a ->
        updateShift(a.id) { if (it.onBreak) it.copy(breaks = it.breaks.dropLast(1) + it.breaks.last().copy(to = now)) else it.copy(breaks = it.breaks + Break(now, null)) }
    }

    fun addEntry(shiftId: Long, kind: String, amount: Long, income: Boolean) = mutate { it.copy(entries = it.entries + Entry(newId(), shiftId, kind, amount, income, System.currentTimeMillis())) }
    fun saveOrder(o: Order) = mutate(reportOrders=true) { s -> if (s.orders.any { it.id == o.id }) s.copy(orders = s.orders.map { if (it.id == o.id) o else it }) else s.copy(orders = s.orders + o) }
    fun deleteOrder(id: Long) = mutate { s -> s.copy(orders = s.orders.filter { it.id != id }) }
    fun dropLoose(id: Long) = mutate { s -> s.copy(loose = s.loose.filter { it.id != id }) }

    // ---------- JSON ----------

    private fun JSONObject.optLongOrNull(k: String) = if (isNull(k)) null else getLong(k)
    private fun JSONObject.optIntOrNull(k: String) = if (isNull(k)) null else getInt(k)
    private fun JSONObject.optStringOrNull(k: String) = if (isNull(k)) null else getString(k)
    private fun JSONObject.optDoubleOrNull(k: String) = if (isNull(k)) null else getDouble(k)
    private fun JSONObject.set(k: String, v: Any?) = put(k, v ?: JSONObject.NULL)

    fun json(o: Order): JSONObject = JSONObject().set("id", o.id).set("shiftId", o.shiftId).set("fare", o.fare).set("service", o.service).set("park", o.park)
        .set("other", o.other).set("payout", o.payout).set("tips", o.tips).set("number", o.number).set("tariff", o.tariff).set("payment", o.payment)
        .set("durationSec", o.durationSec).set("meters", o.meters).set("endAt", o.endAt).set("timeSource", o.timeSource.name).set("shotAt", o.shotAt)
        .set("checked", o.checked).set("repaired", o.repaired).set("edited", o.edited).set("source", o.source)
        .set("surge", o.surge).set("commissionPct", o.commissionPct).set("commissionBasePct", o.commissionBasePct).set("modeFee", o.modeFee)
        .set("vat", o.vat).set("priorityPts", o.priorityPts).set("loyaltyPts", o.loyaltyPts).set("card", o.card)
        .set("createdAt", o.createdAt).set("arrivedAt", o.arrivedAt).set("pickedAt", o.pickedAt).set("etaAt", o.etaAt).set("departedAt", o.departedAt)
        .set("tax",o.tax).set("serviceCommission",o.serviceCommission).set("finalPayout",o.finalPayout)
        .set("statedLoyaltySaving",o.statedLoyaltySaving).set("calendarConfirmedAt",o.calendarConfirmedAt)
        .set("recognized", JSONObject().apply { for ((key,value) in o.recognized) set(key,value) })

    private fun order(j: JSONObject) = Order(
        j.getLong("id"), j.getLong("shiftId"), j.getLong("fare"), j.getLong("service"), j.getLong("park"), j.getLong("other"), j.getLong("payout"), j.optLongOrNull("tips"),
        j.optStringOrNull("number"), j.optStringOrNull("tariff"), j.optStringOrNull("payment"), j.optIntOrNull("durationSec"), j.optIntOrNull("meters"),
        j.optLongOrNull("endAt"), TimeSource.valueOf(j.optString("timeSource", "UNKNOWN")), j.optLongOrNull("shotAt"),
        j.optBoolean("checked", true), j.optBoolean("repaired"), j.optBoolean("edited"), j.optString("source", "screenshot"),
        j.optLongOrNull("surge"), j.optDoubleOrNull("commissionPct"), j.optDoubleOrNull("commissionBasePct"), j.optLongOrNull("modeFee"),
        j.optLongOrNull("vat"), j.optIntOrNull("priorityPts"), j.optIntOrNull("loyaltyPts"), j.optStringOrNull("card"),
        j.optLongOrNull("createdAt"), j.optLongOrNull("arrivedAt"), j.optLongOrNull("pickedAt"), j.optLongOrNull("etaAt"), j.optLongOrNull("departedAt"),
        j.optJSONObject("recognized")?.let { fields -> fields.keys().asSequence().associateWith { fields.optStringOrNull(it) } }.orEmpty(),
        j.optLongOrNull("tax"),j.optLongOrNull("serviceCommission"),j.optLongOrNull("finalPayout"),j.optLongOrNull("statedLoyaltySaving"),j.optLongOrNull("calendarConfirmedAt"),
    )

    fun json(s: Shift): JSONObject = JSONObject().set("id", s.id).set("number", s.number).set("car", s.car).set("start", s.start).set("end", s.end)
        .set("plannedEnd", s.plannedEnd).set("bought", s.bought).set("buyCost", s.buyCost).set("plannedFuel", s.plannedFuel).set("goal", s.goal)
        .set("histNorm", s.histNorm).set("histNormN", s.histNormN).set("odoStart", s.odoStart).set("odoEnd", s.odoEnd).set("imported", s.imported)
        .set("breaks", JSONArray(s.breaks.map { JSONObject().set("from", it.from).set("to", it.to) }))
        .apply { if (s.test) put("test",true) }

    private fun shift(j: JSONObject) = Shift(
        j.getLong("id"), j.optIntOrNull("number"), j.getString("car"), j.getLong("start"), j.optLongOrNull("end"), j.getLong("plannedEnd"), j.getBoolean("bought"),
        j.getLong("buyCost"), j.getLong("plannedFuel"), j.getLong("goal"), j.optLongOrNull("histNorm"), j.optInt("histNormN"), j.optIntOrNull("odoStart"), j.optIntOrNull("odoEnd"),
        j.optJSONArray("breaks")?.let { a -> List(a.length()) { i -> a.getJSONObject(i).let { Break(it.getLong("from"), it.optLongOrNull("to")) } } } ?: emptyList(),
        j.optBoolean("imported"), j.optBoolean("test"),
    )

    fun json(e: Entry): JSONObject = JSONObject().set("id", e.id).set("shiftId", e.shiftId).set("kind", e.kind).set("amount", e.amount).set("income", e.income).set("at", e.at)
    private fun entry(j: JSONObject) = Entry(j.getLong("id"), j.getLong("shiftId"), j.getString("kind"), j.getLong("amount"), j.getBoolean("income"), j.getLong("at"))

    private fun json(l: Loose): JSONObject = JSONObject().set("id", l.id).set("shiftId", l.shiftId).set("at", l.at).set("number", l.d.number).set("tariff", l.d.tariff)
        .set("meters", l.d.meters).set("durationSec", l.d.durationSec).set("payment", l.d.payment)
    private fun loose(j: JSONObject) = Loose(j.getLong("id"), j.getLong("shiftId"), j.getLong("at"),
        Details(j.getString("number"), j.optStringOrNull("tariff"), j.optIntOrNull("meters"), j.optIntOrNull("durationSec"), j.optStringOrNull("payment")))

    private fun json(s: Settings): JSONObject = JSONObject().set("commissionGoal", s.commissionGoal).set("boughtGoal", s.boughtGoal).set("buyCost", s.buyCost).set("fuel", s.fuel)
        .set("parkBoughtPct", s.parkBoughtPct).set("parkNormalPct", s.parkNormalPct).set("nightStartHour", s.nightStartHour).set("shiftHours", s.shiftHours)
        .set("cars", JSONArray(s.cars)).set("experimentStart", s.experimentStart)

    private fun settings(j: JSONObject) = Settings().let { d ->
        Settings(
            j.optLong("commissionGoal", d.commissionGoal), j.optLong("boughtGoal", d.boughtGoal), j.optLong("buyCost", d.buyCost), j.optLong("fuel", d.fuel),
            j.optDouble("parkBoughtPct", d.parkBoughtPct), j.optDouble("parkNormalPct", d.parkNormalPct), j.optInt("nightStartHour", d.nightStartHour), j.optInt("shiftHours", d.shiftHours),
            j.optJSONArray("cars")?.let { a -> List(a.length()) { a.getString(it) } }?.takeIf { it.isNotEmpty() } ?: d.cars, j.optLong("experimentStart", d.experimentStart),
        )
    }

    /** Полная история одним файлом — резервная копия и анализ вне приложения. Токен Telegram сюда не попадает. */
    private fun history(s:State): String = JSONObject()
        .put("app", "rabstvo-yandexa").put("format", 1)
        .put("exported_at_msk", dateIso(System.currentTimeMillis())).put("money_unit", "kopecks").put("settings", json(s.settings))
        .put("shifts", JSONArray(s.shifts.map(::json))).put("orders", JSONArray(s.orders.map(::json))).put("entries", JSONArray(s.entries.map(::json)))
        .put("loose", JSONArray(s.loose.map(::json))).toString(1)

    fun fullJson(s:State=state.value):String {
        val history=history(s)
        return JSONObject().put("app","rabstvo-yandexa").put("format",2)
            .put("sha256",backupDigest(history)).put("history",history).toString()
    }

    fun parseBackup(text:String):State {
        val top=strictBackup(text)
        require(top.opt("app")=="rabstvo-yandexa") { "Файл другого приложения" }
        val version=top.opt("format")
        val legacy=version==1L
        require(legacy || version==2L) { "Несовместимая версия копии" }
        val j=if(legacy) top else {
            val payload=top.get("history") as String
            require(backupDigest(payload)==top.get("sha256")) { "Не совпала контрольная сумма" }
            strictBackup(payload)
        }
        require(j.opt("format")==1L && j.opt("app")=="rabstvo-yandexa" && j.opt("money_unit")=="kopecks")
        fun <T> array(key:String,decode:(JSONObject)->T,encode:(T)->JSONObject):List<T> {
            val a=j.getJSONArray(key)
            return List(a.length()) { i ->
                val row=a.getJSONObject(i)
                decode(row).also { checkBackupTypes(row,encode(it),legacy) }
            }
        }
        val raw=j.getJSONObject("settings")
        val settings=settings(raw)
        val expected=json(settings)
        if (!raw.has("commissionGoal") && !raw.has("boughtGoal") && raw.has("goalWeekday") && raw.has("goalWeekend")) {
            expected.remove("commissionGoal")
            expected.remove("boughtGoal")
            expected.put("goalWeekday",0L).put("goalWeekend",0L)
        }
        checkBackupTypes(raw,expected,false)
        val state=State(settings,array("shifts",::shift,::json).sortedBy { it.start },array("orders",::order,::json),
            array("entries",::entry,::json),if(legacy && !j.has("loose")) emptyList() else array("loose",::loose,::json))
        fun unique(ids:List<Long>) = ids.all { it in 1 until Long.MAX_VALUE } && ids.distinct().size==ids.size
        val ids=state.shifts.map { it.id }.toSet()
        require(unique(state.shifts.map { it.id }) && unique(state.orders.map { it.id }) &&
            unique(state.entries.map { it.id }) && unique(state.loose.map { it.id })) { "Повтор или ошибка идентификатора" }
        require(state.orders.all { it.shiftId in ids } && state.entries.all { it.shiftId in ids } &&
            state.loose.all { it.shiftId in ids }) { "Запись ссылается на отсутствующую смену" }
        val numbers=state.orders.mapNotNull { it.number } + state.loose.map { it.d.number }
        require(numbers.map { it.trim() }.distinct().size==numbers.size) { "Повтор номера заказа" }
        require(settings.nightStartHour in 0..23 && settings.shiftHours in 1..24)
        require(state.shifts.all { it.end==null || it.end>=it.start })
        return state
    }

    @Synchronized fun dailyCheck(now:Long=System.currentTimeMillis()) {
        val d=checkNotNull(db)
        d.beginTransaction()
        try {
            archive.automatic(d,state.value,now,false,false) { fullJson() }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
        backups.value=archive.list(d)
    }

    @Synchronized fun createBackup():Long = snapshot("manual")

    private fun snapshot(kind:String):Long {
        val d=checkNotNull(db)
        d.beginTransaction()
        val id:Long
        try {
            id=archive.insert(d,state.value,System.currentTimeMillis(),kind,fullJson())
            check(parseBackup(archive.read(d,id))==state.value.copy(recent=null))
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
        backups.value=archive.list(d)
        return id
    }

    @Synchronized fun archived(id:Long)=archive.read(checkNotNull(db),id)

    @Synchronized fun restore(backup:State) {
        val validated=parseBackup(fullJson(backup))
        snapshot("before")
        change(false,false,true) { validated }
        seq.set(maxOf(seq.get(), backup.run { (shifts.map { it.id } + orders.map { it.id } + entries.map { it.id } + loose.map { it.id }).maxOrNull() ?: 0 }))
    }
    fun lastSafety(ctx:Context):File?=ctx.filesDir.listFiles { f -> f.name.startsWith("before-restore-") }?.maxByOrNull { it.name }
}
