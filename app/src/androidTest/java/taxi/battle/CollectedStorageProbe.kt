package taxi.battle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** Exercise production persistence using an exclusively created disposable database. */
internal fun verifyCollectedStorage(ctx: Context, token: UUID, verifyRestart: Boolean) {
    val directory = java.io.File(ctx.cacheDir,"pilot-db-" + token)
    if (!verifyRestart) check(directory.mkdir()) else check(directory.isDirectory)
    val path = java.io.File(directory,"test.db").absolutePath
    val store = OrderStore(path)
    val reopened = OrderStore(path)
    val workers = Executors.newFixedThreadPool(2)
    try {
        store.init(ctx)
        if (verifyRestart) {
            val state = store.state.value
            val o = state.orders.single()
            check(o.finalPayout==73087L && o.tax==4200L && o.serviceCommission==22494L && o.tips==null)
            check(o.recognized.containsKey("Чаевые") && o.recognized["Чаевые"]==null)
            check(state.entries.isEmpty() && store.peek()==null && state.stats(state.shifts.single(),o.endAt!!).income==73087L)
            return
        }
        val day = LocalDate.of(2026,12,5)
        val midnight = day.atStartOfDay().toInstant(ZoneOffset.ofHours(3)).toEpochMilli()
        val shift = Shift(1,null,"test",midnight,midnight+DAY,midnight+DAY,false,0,0,0)
        val now = midnight+2*DAY
        val number = "99999999"
        val card = PilotCard(readCardHeader("5 декабря · 20:30"),Timeline(73576,73581,73789,73832,75372,73801),number,
            Details(number,"Комфорт+",24000,1540,"Безналичные"),Cost(105000,26663,1050,4200,73087,true),null,
            CardExtra(vat=4056,commission=22494,modeFee=4169),tax=4200)
        val fields = mapOf("Итого" to "730,87 ₽","Чаевые" to null,"Комиссии сервиса" to "−224,94 ₽","Удержание налогов" to "−42 ₽")
        val candidate = PilotAssessment(card,null,null,emptyList(),review=RouteReview(fields,true,true,true,true))
        check(store.saveCollected(candidate,now)==PilotStop.NO_SHIFT)
        store.mutate { it.copy(shifts=listOf(shift,shift.copy(id=2,start=shift.start-365*DAY,end=shift.end!!-365*DAY))) }
        check(store.saveCollected(candidate,now)==PilotStop.DATE)
        store.mutate { it.copy(shifts=listOf(shift,shift.copy(id=2))) }
        check(store.saveCollected(candidate,now,day)==PilotStop.MANY_SHIFTS)
        store.mutate { it.copy(shifts=listOf(shift.copy(end=null))) }
        check(store.saveCollected(candidate,now)==PilotStop.DATE)
        check(store.saveCollected(candidate,now,day.plusDays(1))==PilotStop.DATE)
        val start = CountDownLatch(1)
        val results = List(2) { workers.submit<PilotStop> { start.await(); store.saveCollected(candidate,now,day) } }
        start.countDown()
        check(results.map { it.get() }.toSet()==setOf(PilotStop.SAVED,PilotStop.DUPLICATE))
        val s = store.state.value
        val o = s.orders.single()
        check(o.recognized==fields && o.tips==null && o.meters==24000 && o.departedAt==midnight+73581000L)
        check(o.fare==105000L && o.service==26663L && o.park==1050L && o.other==4200L && o.vat==4056L && o.modeFee==4169L)
        check(o.payment=="Безналичные" && o.durationSec==1540 && o.pickupSec==213L && o.waitSec==43L)
        val stats = s.stats(s.shifts.single(),now)
        check(stats.orders==1 && stats.income==73087L && stats.meters==24000L && stats.gross==105000L)
        check(s.entries.isEmpty() && store.peek()==null && s.ingest(1,Parsed(null,card.details),now,{42L}).state.orders.size==1)
        SQLiteDatabase.openDatabase(path,null,SQLiteDatabase.OPEN_READWRITE).use { sql ->
            sql.execSQL("CREATE TRIGGER reject_test BEFORE INSERT ON orders BEGIN SELECT RAISE(ABORT,'test'); END")
        }
        val other = candidate.copy(card=card.copy(number="88888888",details=card.details!!.copy(number="88888888")))
        check(runCatching { store.saveCollected(other,now,day) }.isFailure)
        check(store.state.value==s)
        store.close()
        reopened.init(ctx)
        check(reopened.state.value==s && reopened.peek()==null)
        check(reopened.saveCollected(candidate,now,day)==PilotStop.DUPLICATE)
    } finally {
        workers.shutdownNow()
        store.close()
        reopened.close()
        if(verifyRestart) directory.deleteRecursively()
    }
}
