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
    @Test fun ambiguousCompletedRowDoesNotClick() {
        val done=row(2,"10:05\nЗавершён")
        assertNull(RouteView(listOf(page,done,done.copy(path=listOf(0,3))),2000,1200).completed)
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
}
