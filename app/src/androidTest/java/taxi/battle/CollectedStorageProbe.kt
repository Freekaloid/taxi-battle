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
    val store = OrderStore(path,testReporting=true)
    val reopened = OrderStore(path,testReporting=true)
    val workers = Executors.newFixedThreadPool(2)
    try {
        store.init(ctx)
        if (verifyRestart) {
            val state = store.state.value
            val o = state.orders.single()
            check(o.finalPayout==73087L && o.tax==4200L && o.serviceCommission==22494L && o.tips==null)
            check(o.recognized.containsKey("Чаевые") && o.recognized["Чаевые"]==null)
            check(state.entries.isEmpty() && state.stats(state.shifts.single(),o.endAt!!).income==73087L)
            val owner="42"
            val calls=mutableListOf<Pair<String,Map<String,String>>>()
            val fake:(String,Map<String,String>)->Unit={ method,params -> calls.add(method to params) }
            check(sendNext(store) { deliverPage(it,owner,fake) })
            check(calls.single().first=="sendMessage" && calls.single().second.getValue("text").contains("730,87"))
            check(!sendNext(store) { error("Repeated send") })
            fun query(id:String,action:String)=org.json.JSONObject().put("id","callback").put("data",action)
                .put("from",org.json.JSONObject().put("id",id))
                .put("message",org.json.JSONObject().put("message_id",1).put("chat",org.json.JSONObject().put("type","private").put("id",owner)))
            val privateMessage=query(owner,"").getJSONObject("message").put("from",org.json.JSONObject().put("id",owner))
                .put("text","/start synthetic")
            check(pairingOwner(privateMessage,"synthetic",null)==owner)
            check(pairingOwner(privateMessage,"wrong",null)==null)
            check(pairingOwner(privateMessage,"synthetic","other")==null)
            privateMessage.getJSONObject("chat").put("type","group")
            check(pairingOwner(privateMessage,"synthetic",null)==null)
            val rendered=mutableListOf<BotPage>()
            fun press(id:String,action:String) {
                val callback=query(id,action)
                callback.getJSONObject("message").put("photo",org.json.JSONArray())
                callbackPage(callback,owner,state,o.endAt!!,{ page,msgId,photo ->
                    check(msgId==1L && photo)
                    val m=page.message()
                    val art=m.getJSONObject("picture").reportCard()
                    check(art==page.picture)
                    check(ReportArt.png(art).size>1000)
                    rendered+=page
                },{check(it=="callback")})
            }
            press("99","detail:${o.id}")
            check(rendered.isEmpty())
            val home=state.orderSummary(o,state.shifts.single(),o.endAt!!).withOrigin(o.id)
            for((_,action) in home.buttons) {
                press(owner,action)
                val page=rendered.last()
                press(owner,page.buttons.single { it.second=="order:${o.id}" }.second)
                check(rendered.last().caption==home.caption)
            }
            for(period in listOf("days7","days30","month","all")) press(owner,period)
            val sh=state.shifts.single()
            store.periodic(sh.start+3*HOUR-1)
            check(store.peek()==null)
            repeat(2) { store.periodic(sh.start+3*HOUR) }
            check(sendNext(store) { check(it.getString("event")=="interval:${sh.id}:1") })
            reopened.init(ctx)
            reopened.periodic(sh.start+3*HOUR)
            check(reopened.peek()==null)
            reopened.updateShift(sh.id,reportEnd=true) { it.copy(end=sh.start+4*HOUR) }
            check(sendNext(reopened) { check(it.getString("event")=="end:${sh.id}") })
            reopened.periodic(sh.start+6*HOUR)
            check(reopened.peek()==null)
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
        check(s.entries.isEmpty() && store.peek()!=null && s.ingest(1,Parsed(null,card.details),now,{42L}).state.orders.size==1)
        SQLiteDatabase.openDatabase(path,null,SQLiteDatabase.OPEN_READWRITE).use { sql ->
            sql.execSQL("CREATE TRIGGER reject_test BEFORE INSERT ON orders BEGIN SELECT RAISE(ABORT,'test'); END")
        }
        val other = candidate.copy(card=card.copy(number="88888888",details=card.details!!.copy(number="88888888")))
        check(runCatching { store.saveCollected(other,now,day) }.isFailure)
        check(store.state.value==s)
        store.close()
        reopened.init(ctx)
        check(reopened.state.value==s && reopened.peek()!=null)
        check(runCatching { sendNext(reopened) { throw java.io.IOException("offline") } }.isFailure)
        check(reopened.peek()!=null)
        // A message Telegram can never accept is dropped instead of blocking the queue.
        var dropped=0
        check(sendNext(reopened,{ dropped++ }) { error("Telegram HTTP 400") } && dropped==1 && reopened.peek()==null)
        check(reopened.saveCollected(candidate,now,day)==PilotStop.DUPLICATE)
    } finally {
        workers.shutdownNow()
        store.close()
        reopened.close()
        if(verifyRestart) directory.deleteRecursively()
    }
}
