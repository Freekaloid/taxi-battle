package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class BotReportsTest {
    private val order=Order(1,1,105000,26663,1050,4200,73087,tips=null,tariff="Комфорт+",meters=24000,
        createdAt=100000L,endAt=1896000L,durationSec=1540,serviceCommission=22494,recognized=mapOf("Дополнительные услуги" to "−41,69 ₽"),modeFee=4169,tax=4200,finalPayout=73087)
    @Test fun compactReceiptMatchesActualWorkTime() {
        val page=orderPage(order)
        for(part in listOf("Комфорт+ · 730,87 ₽","1 050 ₽","319,13 ₽ (30,4%)","24 км","25 мин 40 с","29 мин 56 с","1 465 ₽/ч","30,45 ₽/км"))
            assertTrue(part,page.text.contains(part))
        assertEquals(listOf("detail:1","shift","today","history"),page.buttons.map { it.second })
    }
    @Test fun detailShowsNestedFeesOnlyOnceInTotal() {
        val page=orderPage(order,true)
        for(part in listOf("266,63 ₽","224,94 ₽","41,69 ₽","10,50 ₽","42 ₽","Чаевые —","спрос —"))
            assertTrue(part,page.text.contains(part))
        assertTrue(orderPage(order.copy(tips=0),true).text.contains("Чаевые 0 ₽"))
    }
    @Test fun missingInputsGiveNoRateOrMadeUpPeriod() {
        val s=State(orders=listOf(order.copy(meters=null,createdAt=null)))
        val text=s.botPage("order:1",0)!!.text
        assertTrue(text.contains("—/ч")); assertTrue(text.contains("—/км"))
        assertTrue(s.botPage("closed",0)!!.text.contains("недостаточно истории"))
        assertNull(s.botPage("foreign:42",0))
    }
    @Test fun historyOpensOlderReceiptAndHandlesMissingData() {
        val state=State(orders=(1L..6L).map { order.copy(id=it,endAt=it*1000) })
        val menu=state.botPage("menu",0)!!
        val first=state.botPage(menu.buttons.single { it.first=="Заказы" }.second,0)!!
        assertEquals(listOf("order:6","order:5","order:4","order:3","order:2","history:1","menu"),first.buttons.map { it.second })
        val older=state.botPage("history:1",0)!!
        assertEquals(listOf("order:1","history:0","menu"),older.buttons.map { it.second })
        assertTrue(state.botPage(older.buttons.first().second,0)!!.text.contains("730,87 ₽"))
        assertNull(state.botPage("history:-1",0))
        assertTrue(State().botPage("history",0)!!.text.contains("Пока нет"))
    }

    @Test fun goalsDependOnPaymentAndPurchaseIsCountedOnce() {
        val store=OrderStore()
        store.startShift("auto",0,true,320000,12*HOUR,0,null)
        val state=store.state.value
        val shift=state.active!!
        assertEquals(1600000L,shift.goal)
        repeat(2) { assertEquals(-320000L,state.stats(shift,HOUR).net) }
        assertTrue(state.entries.isEmpty())
        val progress=state.shiftPage(shift,0).text
        assertTrue(progress.contains("Осталось заработать: <b>19 200 ₽"))
        assertTrue(progress.contains("Необходимый темп: <b>1 600 ₽/ч"))
        assertFalse(state.shiftPage(shift,12*HOUR).text.contains("Необходимый темп"))
        val normal=OrderStore()
        normal.startShift("auto",0,false,320000,12*HOUR,0,null)
        val original=normal.state.value.active!!
        assertEquals(1300000L,original.goal)
        assertEquals(0L,original.buyCost)
        normal.mutate { it.copy(settings=it.settings.copy(commissionGoal=1)) }
        assertEquals(original.goal,normal.state.value.active!!.goal)
    }

    @Test fun receiptUsesSavedShiftAndVerifiedAmounts() {
        val sh=Shift(1,null,"",0,null,12*HOUR,false,0,0,1300000)
        val state=State(shifts=listOf(sh),orders=listOf(order))
        val page=state.orderSummary(order,sh,HOUR)
        assertTrue(order.reportVerified)
        assertFalse(order.copy(checked=false).reportVerified)
        assertFalse(order.copy(payout=1).reportVerified)
        assertEquals(listOf("detail:1","shift:1","today"),page.buttons.map { it.second })
        assertEquals(page,state.botPage("order:1",HOUR))
        assertFalse(page.text.contains("ЗАРАБОТАНО ЗА СМЕНУ"))
        assertTrue(page.text.contains("₽/км\n\n🎯"))
        assertTrue(state.shiftPage(sh.copy(goal=100),HOUR).text.contains("Цель выполнена"))
        assertTrue(page.text.contains("▰▱▱▱▱▱▱▱▱▱"))
        assertTrue(page.text.contains("Отставание от плана: 352 ₽"))
        val bought=sh.copy(bought=true,buyCost=100000)
        val second=order.copy(id=2)
        assertFalse(state.purchaseCoveredBy(order,bought))
        val two=state.copy(orders=listOf(order,second))
        assertTrue(two.purchaseCoveredBy(second,bought))
        assertFalse(two.copy(orders=two.orders+order.copy(id=3)).purchaseCoveredBy(order.copy(id=3),bought))
        assertTrue(state.shiftPage(sh.copy(goal=73087,plannedEnd=2*HOUR),0).text.contains("Цель выполнена"))
        assertTrue(state.shiftPage(sh.copy(goal=146174,plannedEnd=2*HOUR),HOUR).text.contains("Работа по плану"))
        assertTrue(state.shiftPage(sh.copy(goal=100000,plannedEnd=2*HOUR),HOUR).text.contains("Опережение плана"))
        assertEquals(11,page.text.lines().size)
        val large=order.copy(fare=10000000,payout=9968087,finalPayout=9968087)
        val largeState=state.copy(orders=listOf(large))
        val largeShift=bought.copy(goal=16000000)
        val longPage=largeState.orderSummary(large,largeShift,HOUR,largeState.purchaseCoveredBy(large,largeShift))
        assertEquals(12,longPage.text.lines().size)
        assertTrue(longPage.text.contains("Покупка смены окупилась"))
        println(page.text)
        println("\n"+longPage.text)
        println("\n"+orderPage(order,true).text)
        println("\n"+state.shiftPage(sh.copy(end=HOUR),HOUR,"Итог смены").text)
    }
}
