package taxi.battle

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.security.MessageDigest
import kotlinx.coroutines.*

data class BackupInfo(val id:Long,val at:Long,val kind:String,val shifts:Int,val orders:Int,val bytes:Long)

// An independent private archive, attached so a shift and its snapshot commit together.
// Chunks keep large histories below the Android CursorWindow limit.
internal class BackupArchive(db:SQLiteDatabase,file:File) {
    init {
        db.execSQL("ATTACH DATABASE ? AS archive",arrayOf(file.absolutePath))
        db.execSQL("CREATE TABLE IF NOT EXISTS archive.copies(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER, kind TEXT, shifts INTEGER, orders INTEGER, bytes INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS archive.parts(copy_id INTEGER, n INTEGER, data BLOB, PRIMARY KEY(copy_id,n))")
        db.execSQL("CREATE TABLE IF NOT EXISTS archive.schedule(id INTEGER PRIMARY KEY, day TEXT, dirty INTEGER)")
        db.execSQL("INSERT OR IGNORE INTO archive.schedule VALUES(1,'',0)")
    }

    fun automatic(db:SQLiteDatabase,state:State,now:Long,changed:Boolean,closed:Boolean,encode:()->String) {
        val today=dateIso(now).take(10)
        val (last,dirty)=db.rawQuery("SELECT day,dirty FROM archive.schedule WHERE id=1",null).use {
            check(it.moveToFirst()); it.getString(0) to (it.getInt(1)!=0)
        }
        if(!closed && !(today!=last && (changed || dirty))) {
            if(changed && !dirty) db.execSQL("UPDATE archive.schedule SET dirty=1 WHERE id=1")
            return
        }
        insert(db,state,now,if(closed) "shift" else "daily",encode())
        db.execSQL("UPDATE archive.schedule SET day=?,dirty=0 WHERE id=1",arrayOf(today))
    }

    fun insert(db:SQLiteDatabase,state:State,now:Long,kind:String,text:String):Long {
        val bytes=text.toByteArray(Charsets.UTF_8)
        val id=db.compileStatement("INSERT INTO archive.copies(at,kind,shifts,orders,bytes) VALUES(?,?,?,?,?)").use {
            it.bindLong(1,now); it.bindString(2,kind); it.bindLong(3,state.shifts.size.toLong()); it.bindLong(4,state.orders.size.toLong())
            it.bindLong(5,bytes.size.toLong()); it.executeInsert()
        }
        db.compileStatement("INSERT INTO archive.parts VALUES(?,?,?)").use { part ->
            for(start in bytes.indices step 65536) {
                part.bindLong(1,id); part.bindLong(2,start/65536L)
                part.bindBlob(3,bytes.copyOfRange(start,minOf(start+65536,bytes.size))); part.executeInsert()
            }
        }
        if(kind!="manual") {
            val expired="SELECT id FROM archive.copies WHERE kind!='manual' ORDER BY id DESC LIMIT -1 OFFSET 30"
            db.execSQL("DELETE FROM archive.parts WHERE copy_id IN ($expired)")
            db.execSQL("DELETE FROM archive.copies WHERE id IN ($expired)")
        }
        return id
    }

    fun list(db:SQLiteDatabase)=db.rawQuery("SELECT id,at,kind,shifts,orders,bytes FROM archive.copies ORDER BY id DESC",null).use { c ->
        buildList { while(c.moveToNext()) add(BackupInfo(c.getLong(0),c.getLong(1),c.getString(2),c.getInt(3),c.getInt(4),c.getLong(5))) }
    }

    fun read(db:SQLiteDatabase,id:Long):String {
        val out=ByteArrayOutputStream()
        db.rawQuery("SELECT data FROM archive.parts WHERE copy_id=? ORDER BY n",arrayOf(id.toString())).use { c ->
            while(c.moveToNext()) out.write(c.getBlob(0))
        }
        require(out.size()>0) { "Копия недоступна" }
        return out.toString("UTF-8")
    }
}

internal fun backupDigest(text:String):String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }

// Android JSONObject accepts several malformed JSON forms. Validate the incoming document strictly.
internal fun strictBackup(text:String):JSONObject = JsonReader(StringReader(text.removePrefix("\uFEFF"))).use { reader ->
    fun value(depth:Int):Any {
        require(depth<=16) { "Слишком большая вложенность" }
        return when(reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while(reader.hasNext()) { val key=reader.nextName(); require(!has(key)) { "Повтор поля JSON" }; put(key,value(depth+1)) }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray(); while(reader.hasNext()) put(value(depth+1)); reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) } }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Некорректный JSON")
        }
    }
    val root=value(0) as? JSONObject ?: error("Ожидается объект JSON")
    require(reader.peek()==JsonToken.END_DOCUMENT) { "Лишние данные в конце файла" }
    root
}

internal fun checkBackupTypes(raw:Any, decoded:Any, legacy:Boolean) {
    when(decoded) {
        is JSONObject -> {
            require(raw is JSONObject)
            if(!legacy) require(raw.length()==decoded.length())
            for(key in raw.keys()) { require(decoded.has(key)); checkBackupTypes(raw.get(key),decoded.get(key),legacy) }
        }
        is JSONArray -> {
            require(raw is JSONArray && raw.length()==decoded.length())
            for(i in 0 until raw.length()) checkBackupTypes(raw.get(i),decoded.get(i),legacy)
        }
        is Int,is Long -> require((raw is Int || raw is Long) && (raw as Number).toLong()==(decoded as Number).toLong())
        is Double -> require(raw is Number && raw.toDouble()==decoded)
        else -> require(raw===JSONObject.NULL && decoded===JSONObject.NULL || raw.javaClass==decoded.javaClass && raw==decoded)
    }
}

class DailyBackupJob:JobService() {
    private var task:Job?=null
    override fun onStartJob(params:JobParameters):Boolean {
        task=CoroutineScope(Dispatchers.IO).launch {
            val retry=runCatching { Store.init(this@DailyBackupJob); Store.dailyCheck() }.isFailure
            if(isActive) jobFinished(params,retry)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean { task?.cancel(); return true }
    companion object {
        fun schedule(ctx:Context) {
            val jobs=ctx.getSystemService(JobScheduler::class.java)
            if(jobs.getPendingJob(505)==null) jobs.schedule(JobInfo.Builder(505,ComponentName(ctx,DailyBackupJob::class.java))
                .setPeriodic(24*HOUR).setPersisted(true).build())
        }
    }
}
