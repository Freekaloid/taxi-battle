package taxi.battle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Runs in an exclusively created directory. Neither production SQLite file is opened here. */
internal fun verifyBackups(ctx:Context) {
    val directory=File(ctx.cacheDir,"backup-probe-"+UUID.randomUUID())
    check(directory.mkdir())
    val path=File(directory,"test.db").absolutePath
    val store=OrderStore(path,testReporting=true)
    val reopened=OrderStore(path,testReporting=true)
    try {
        store.init(ctx)
        val now=System.currentTimeMillis()
        val sh=Shift(1,null,"fixture",now-HOUR,null,now+HOUR,false,0,0,10000)
        store.mutate { it.copy(shifts=listOf(sh),settings=it.settings.copy(commissionGoal=1234567)) }
        check(store.backups.value.single().kind=="daily")
        val o=Order(2,1,105000,26663,1050,4200,73087,tips=null,number="99999999",meters=24000,
            tax=4200,vat=4056,finalPayout=73087,recognized=mapOf("Чаевые" to null,"Ставка" to "0%"))
        store.saveOrder(o)
        store.addEntry(1,FUEL,1234,false)
        store.mutate { it.copy(loose=listOf(Loose(7,1,now,Details("77777777","Эконом",0,0,null)))) }
        val live=store.state.value
        store.dailyCheck(now)
        check(store.backups.value.size==1)
        store.dailyCheck(now+DAY)
        store.dailyCheck(now+DAY)
        check(store.backups.value.size==2)
        val manual=store.createBackup()
        val text=store.archived(manual)
        val spec=store.backups.value.first()
        check(spec.orders==1 && spec.shifts==1 && spec.bytes==text.toByteArray().size.toLong())
        check(store.parseBackup(text)==live)
        val wrapper=JSONObject(text)
        val raw=wrapper.getString("history")
        val old=JSONObject(raw).apply { remove("loose") }.toString()
        check(store.parseBackup(old)==live.copy(loose=emptyList()))
        fun reject(input:String) { check(runCatching { store.parseBackup(input) }.isFailure); check(store.state.value==live) }
        reject(wrapper.put("history",raw+" ").toString())
        reject(JSONObject(old).put("format",88).toString())
        reject(JSONObject(old).put("orders",JSONObject()).toString())
        reject(JSONObject(old).apply { getJSONArray("orders").getJSONObject(0).put("shiftId",999L) }.toString())
        reject(JSONObject(old).apply { getJSONArray("orders").put(getJSONArray("orders").getJSONObject(0)) }.toString())
        reject(JSONObject(old).apply { getJSONArray("orders").getJSONObject(0).put("tax","42") }.toString())
        reject(old+"trailing")
        val other=live.copy(orders=listOf(o.copy(id=22,number="88888888",card="x".repeat(2200000))))
        val queued=store.peek()!!.first
        SQLiteDatabase.openDatabase(path,null,SQLiteDatabase.OPEN_READWRITE).use { sql ->
            sql.execSQL("CREATE TRIGGER reject_restore BEFORE INSERT ON orders WHEN NEW.id=22 BEGIN SELECT RAISE(ABORT,'test'); END")
        }
        check(runCatching { store.restore(other) }.isFailure)
        check(store.state.value==live && store.parseBackup(store.archived(store.backups.value.first().id))==live)
        SQLiteDatabase.openDatabase(path,null,SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("DROP TRIGGER reject_restore") }
        // Exercise both the archive and the primary document reader above the cursor window limit.
        val small=other.copy(orders=listOf(other.orders.single().copy(card=null)))
        store.restore(small)
        store.restore(small)
        check(store.state.value==small && store.peek()!!.first==queued)
        store.sent(queued)
        check(store.peek()==null)
        val largeText=store.fullJson(other)
        check(store.parseBackup(largeText)==other)
        store.restore(other)
        val largeId=store.createBackup()
        check(store.parseBackup(store.archived(largeId))==other)
        store.close()
        store.init(ctx)
        check(store.state.value==other)
        store.restore(live)
        repeat(33) {
            store.updateShift(1,reportEnd=false) { it.copy(end=now) }
            store.updateShift(1,reportEnd=false) { it.copy(end=null) }
        }
        check(store.backups.value.count { it.kind!="manual" }==30)
        check(store.parseBackup(store.archived(manual))==live)
        store.close()
        reopened.init(ctx)
        check(reopened.state.value==live && reopened.peek()==null && reopened.backups.value.count { it.kind!="manual" }==30)
        check(reopened.parseBackup(reopened.archived(largeId))==other)
    } finally {
        store.close(); reopened.close(); directory.deleteRecursively()
    }
}
