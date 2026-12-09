package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class BotReportsTest {
    private val order=Order(1,1,105000,26663,1050,4200,73087,tips=null,tariff="Комфорт+",meters=24000,
        createdAt=100000L,endAt=1896000L,durationSec=1540,serviceCommission=22494,recognized=mapOf("Дополнительные услуги" to "−41,69 ₽"),modeFee=4169,tax=4200,finalPayout=73087)
    @Test fun compactReceiptMatchesActualWorkTime() {
        val page=orderPage(order)
        for(part in listOf("Комфорт+ · 730,87 ₽","1 050 ₽","319,13 ₽ (30,4%)","24 км","0:25:40","0:29:56","1 465 ₽/ч","30,45 ₽/км"))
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
}
