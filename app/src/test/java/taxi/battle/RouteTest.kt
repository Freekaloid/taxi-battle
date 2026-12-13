package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class RouteTest {
    private val page=RouteItem(listOf(0),Bounds(0,0,2000,1104),"",false,true,true)
    private fun row(i:Int, s:String)=RouteItem(listOf(0,i),Bounds(0,200+i*50,2000,250+i*50),s,true,false,false)
    @Test fun signedMoneyKeepsZeroAndRejectsPercentages() {
        assertEquals(-105050L,signedKopecks("−1\u202f050,50\u00a0₽"))
        assertEquals(0L,signedKopecks("0 ₽"))
        assertNull(signedKopecks("21,42%"))
        assertNull(signedKopecks("1 ₽ / 2 ₽"))
    }
    @Test fun uppermostExplicitlyCompleted() {
        val cancelled=row(1,"10:10\nОтменён")
        val done=row(2,"10:05\nЗавершён")
        val older=row(3,"09:40\nЗавершён")
        val v=RouteView(listOf(page,older,cancelled,done),2000,1200)
        assertEquals(PilotScreen.HISTORY,v.screen)
        assertEquals(done,v.completed)
        assertNull(RouteView(listOf(page,cancelled),2000,1200).completed)
    }
    @Test fun historyWithBottomTabsStaysHistory() {
        val heading=row(1,"Все заказы").copy(box=Bounds(800,80,1200,160))
        val done=row(2,"12:10\nСевастопольский проспект, 26с1\nЗавершён")
        val tabs=listOf(row(3,"Профиль").copy(box=Bounds(1600,1000,1900,1100)),
            row(4,"Заказы").copy(box=Bounds(10,1000,300,1100)))
        assertEquals(PilotScreen.HISTORY,RouteView(listOf(page,heading,done)+tabs,2000,1200).screen)
    }
    @Test fun visibleTextParsesMergedCaptionAndAmount() {
        val card=RouteCard()
        fun line(text:String,y:Int)=OcrLine(text,60,y,900,y+30)
        card.ingestVisibleText(listOf(
            line("Ваш доход 544,32 ₽",400),
            line("Оплата от пассажира 782 ₽",500),
            line("Комиссия и услуги сервиса −120,50 ₽",600),
            line("Итого 544,32 ₽",700)))
        val fields=card.assess(State(),0).review!!.fields
        assertEquals(54432L, signedKopecks("544,32 ₽"))
        assertEquals("544,32 ₽",fields["Ваш доход"])
        assertEquals("782 ₽",fields["Оплата от пассажира"])
        assertEquals("−120,50 ₽",fields["Комиссия и услуги сервиса"])
        assertEquals("544,32 ₽",fields["Итого"])
    }
    @Test fun ambiguousCompletedRowDoesNotClick() {
        val done=row(2,"10:05\nЗавершён")
        assertNull(RouteView(listOf(page,done,done.copy(path=listOf(0,3))),2000,1200).completed)
    }
    @Test fun dangerOnlyBlocksItsOwnRegion() {
        val accept=row(1,"Принять заказ").copy(box=Bounds(100,300,500,450))
        val view=RouteView(listOf(accept),2000,1200)
        assertFalse(view.blocksPath(1800,1020,1020))
        assertTrue(view.blocksPath(300,400,400))
        assertTrue(view.blocksPath(300,180,600))
    }
    @Test fun orderControlAnywhereStopsTheRun() {
        val accept=row(1,"Принять заказ").copy(box=Bounds(100,300,500,450))
        assertTrue(RouteView(listOf(accept),2000,1200).busy)
        assertFalse(RouteView(listOf(page,row(2,"10:05\nЗавершён")),2000,1200).busy)
        // В открытой карточке истории те же слова — подписи этапов, а не кнопки.
        val panel=RouteItem(listOf(0),Bounds(0,0,1000,1104),"",false,true,true)
        fun line(i:Int,s:String)=RouteItem(listOf(0,i),Bounds(0,100+i*60,1000,150+i*60),s,false,false,false)
        val card=RouteView(listOf(panel,line(0,"Детали заказа"),line(1,"Ожидание пассажира")),2000,1200)
        assertEquals(PilotScreen.CARD,card.screen)
        assertFalse(card.busy)
        assertTrue(RouteView(card.items+RouteItem(listOf(1),Bounds(1200,900,1800,1000),"Принять",true,false,false),2000,1200).busy)
    }
    @Test fun ordinaryDriverStatusDoesNotStop() {
        assertFalse(PilotFrame.dangerous("Вы на линии"))
        assertTrue(PilotFrame.dangerous("Новый заказ"))
    }
    @Test fun cardTotalsNeedLabelledRows() {
        val card=RouteCard()
        val panel=page.copy(box=Bounds(0,240,1000,1104))
        fun field(i:Int,label:String,value:String)=row(i,label+"\n"+value).copy(box=Bounds(30,300+i*60,900,360+i*60))
        val view=RouteView(listOf(panel,field(1,"Оплата от пассажира","100 ₽"),field(2,"Комиссия и услуги сервиса","10 ₽"),
            field(3,"Комиссия парка","5 ₽"),field(4,"Другие удержания","-5\u00a0₽"),field(5,"Итого","85 ₽"),
            field(6,"Номер заказа","123456")),2000,1200)
        card.ingest(view)
        val a=card.assess(State(),0)
        assertEquals(8000L,a.card.cost?.total)
        assertNull(a.card.tips)
        assertFalse(a.review!!.finances)
        assertEquals("123456",a.card.number)
        assertNull(a.shift)
        assertTrue(a.issues.isNotEmpty())
    }

    @Test fun profileStopsAtTargetEndOrSixthScroll() {
        val history = row(1,"История заказов")
        val tabs = listOf(row(4,"Профиль").copy(box=Bounds(1600,1000,1900,1100)),
            row(5,"Заказы").copy(box=Bounds(10,1000,300,1100)))
        fun profile(vararg nodes: RouteItem) = RouteView(listOf(page)+tabs+nodes,2000,1200)
        val v=profile()
        assertNull(v.historyTarget())
        for (n in 0..5) assertNull(v.profileScrollStop(page,n,false))
        assertEquals(PilotStop.HISTORY_MISSING,v.profileScrollStop(page,6,false))
        assertEquals(PilotStop.PROFILE_STALLED,v.profileScrollStop(page,1,true))
        assertEquals(PilotStop.HISTORY_MISSING,v.profileScrollStop(page.copy(forward=false,backward=true),1,false))
        assertEquals(history,profile(history).historyTarget())
        fun failure(view:RouteView) = (runCatching { view.historyTarget() }.exceptionOrNull() as Halt).causeCode
        assertEquals(PilotStop.HISTORY_AMBIGUOUS,failure(profile(history,row(2,"История заказов"))))
        assertEquals(PilotStop.PROFILE_CHANGED,failure(RouteView(emptyList(),2000,1200)))
    }

    @Test fun decemberReceiptKeepsPriceAndNestedFeesSeparate() {
        val panel=page.copy(box=Bounds(0,0,1000,1104))
        val card=RouteCard()
        val fields=mapOf("Оплата от пассажира" to "562 ₽","Цена" to "559 ₽",
            "Комиссия и услуги сервиса" to "−49,68 ₽","Комиссии сервиса" to "0,00 ₽",
            "Дополнительные услуги" to "−49,68 ₽","Комиссия парка" to "−25,29 ₽",
            "Другие удержания" to "−22,48 ₽","Удержание налогов" to "−22,48 ₽","Итого" to "464,55 ₽",
            "Ваш доход" to "464,55 ₽","Тариф" to "Комфорт+","Пробег" to "5 км","Номер заказа" to "123456",
            "Создан" to "16:23:41","Выехал" to "16:23:49","На месте" to "16:27:05","В пути" to "16:30:51",
            "Выполнено" to "16:43:53","Длительность поездки" to "13:02")
        fun ingest(caption:String) = card.ingest(RouteView(listOf(panel,row(1,caption)),2000,1200))
        ingest("9 декабря 2026 · 16:28")
        fields.forEach { (k,v) -> ingest(k+"\n"+v) }
        val start=java.time.Instant.parse("2026-12-09T12:00:00Z").toEpochMilli()
        val now=start+7200000
        val state=State(shifts=listOf(Shift(1,1,"",start,now,now,false,0,0,0)))
        fun order():Order {
            val decision=card.assess(state,now,RouteView.sections.toSet(),true).resolve(state,now)
            assertEquals(PilotStop.SAVED,decision.code)
            return requireNotNull(decision.order)
        }
        val o=order()
        assertEquals(55900L,o.cardPrice); assertEquals(56200L,o.fare)
        assertEquals(4968L,o.service); assertEquals(4968L,o.additionalServices)
        assertEquals(0L,o.serviceCommission); assertNull(o.modeFee); assertNull(o.confirmedModeFee)
        assertEquals(2529L,o.park); assertEquals(2248L,o.tax); assertNull(o.tips)
        assertEquals(9745L,o.service+o.park+o.other); assertEquals(46455L,o.finalPayout)
        assertEquals(5000,o.meters); assertEquals(782,o.durationSec)
        assertEquals(204L,o.pickupSec); assertEquals(226L,o.waitSec)
        assertEquals(1212L,(o.endAt!!-o.createdAt!!)/1000)
        assertEquals("Комфорт+",o.tariff)
        val receipt=orderPage(o.copy(modeFee=4968),true).text
        for (token in listOf("Цена 559 ₽","Пассажир 562 ₽","Режим дохода —","1 379,85 ₽/ч","92,91 ₽/км"))
            assertTrue(token,receipt.contains(token))
        ingest("Режим дохода\n−12,34 ₽")
        assertEquals(1234L,order().modeFee)
        assertEquals(46455L,order().finalPayout)
    }
}
