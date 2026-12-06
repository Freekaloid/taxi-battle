package taxi.battle

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PilotPreviewTest {
    private val date = LocalDate.of(2026,12,4)
    private val midnight = date.toEpochDay()*DAY-MSK_OFFSET
    private val t = Timeline(36000,36010,36200,36300,37000,null)
    private val shift = Shift(11,1,"",midnight,null,midnight+20*HOUR,false,0,0,1)
    private val state = State(shifts=listOf(shift))
    private val card = PilotCard(readCardHeader("4 декабря 2026 · 10:00 · Комфорт"),t,"123456",
        Details("123456","Комфорт",1200,700),Cost(10000,1500,100,400,8000,true),0,CardExtra())
    private val now = midnight+12*HOUR
    private fun assess(c: PilotCard=card, s: State=state) = c.assess(s,now)

    @Test fun missingYearCannotBeFilledFromToday() {
        val a = assess(card.copy(header=readCardHeader("4 декабря · 10:00")))
        assertNull(a.shift)
        assertTrue(a.issues.isNotEmpty())
        assertNull(readCardHeader("улица 4 декабря · 10:00"))
        assertNull(readCardHeader("31.02.2026 · 10:00")?.date)
    }
    @Test fun absentTimeDoesNotUseActiveShiftOrScreenshot() {
        val a = assess(card.copy(stages=null))
        assertNull(a.epochs)
        assertNull(a.shift)
        assertTrue(a.issues.isNotEmpty())
    }
    @Test fun oldOrderBelongsOnlyToHistoricalShift() {
        val old = shift.copy(end=now)
        val current = shift.copy(id=22,start=now+DAY)
        val a = card.assess(State(shifts=listOf(old,current)),now+2*DAY)
        assertEquals(old,a.shift)
        assertTrue(a.issues.isEmpty())
        assertNull(card.assess(State(shifts=listOf(current)),now+2*DAY).shift)
    }
    @Test fun outsideBoundariesEvenByOneMillisecondIsRejected() {
        assertNull(assess(s=State(shifts=listOf(shift.copy(end=midnight+t.done*1000L-1)))).shift)
        assertNull(assess(s=State(shifts=listOf(shift.copy(start=midnight+t.created*1000L+1)))).shift)
    }
    @Test fun exactBoundariesAndFinishSemantics() {
        val exact=shift.copy(start=midnight+t.created*1000L,end=midnight+t.done*1000L)
        val a=assess(s=State(shifts=listOf(exact)))
        assertTrue(a.issues.isEmpty())
        val o=a.order(42)
        assertEquals(exact.end,o.endAt)
        assertEquals(exact.start,o.createdAt)
        assertNull(o.shotAt)
        assertEquals(700,o.durationSec)
    }
    @Test fun staleUnclosedShiftCannotAbsorbLaterOrder() {
        val stale=shift.copy(start=midnight-3*DAY,plannedEnd=midnight-2*DAY)
        assertNull(assess(s=State(shifts=listOf(stale))).shift)
    }
    @Test fun rolloverUsesExplicitStartDate() {
        val c=card.copy(header=readCardHeader("04.12.2026 · 23:59"),
            stages=Timeline(86340,86350,10,50,400,null))
        assertEquals(midnight+DAY+400000,c.times()?.get("done"))
        assertNull(c.copy(header=card.header).times())
    }
    @Test fun overlapDoesNotPickLastMatch() {
        val a=assess(s=State(shifts=listOf(shift,shift.copy(id=12))))
        assertNull(a.shift)
        assertTrue(a.issues.any { "несколько" in it })
    }
    @Test fun numberMustBeLinkedToOrderLabel() {
        val line=OcrLine("123456",10,10,70,30)
        assertTrue(labelledNumbers(listOf(line)).isEmpty())
        assertEquals(setOf("123456"),labelledNumbers(listOf(line,line.copy(text="Номер заказа",top=32,bottom=52))))
        assertTrue(assess(card.copy(number=null)).issues.isNotEmpty())
    }
    @Test fun duplicateBlocksWriteAndReport() {
        val existing=assess().order(4)
        val a=assess(s=state.copy(orders=listOf(existing)))
        assertTrue(a.issues.isNotEmpty())
        finishPilot(false,a,{error("duplicate write")},{error("duplicate report")})
    }
    @Test fun incompleteFinancialFieldsStayMissing() {
        val a=assess(card.copy(cost=null,tips=null))
        assertTrue(a.issues.isNotEmpty())
        assertNull(a.fields().single { it.name=="Выплата без чаевых" }.value)
        assertNull(a.fields().single { it.name=="Чаевые" }.value)
    }
    @Test fun dryRunSkipsDatabaseWriterEvenWithReadyOrder() {
        val a=assess()
        assertTrue(a.issues.isEmpty())
        finishPilot(true,a,{error("SQLite write")},{error("unexpected report")})
    }
    @Test fun dryRunNeverEnqueuesAndDebugBotIgnoresOtherProducers() {
        val a=assess()
        var queued=false
        finishPilot(true,a,{a.order(1)},{queued=true})
        assertFalse(queued)
        assertTrue(BuildConfig.DEBUG)
        Telegram.send("test")
        Telegram.sendFile("test.txt","test")
        Telegram.sendPhoto("test.png") { error("must not render") }
    }
    @Test fun liveReportOnlyAfterSuccessfulCommit() {
        val a=assess()
        val calls=mutableListOf<String>()
        finishPilot(false,a,{calls+="save"; a.order(42)},{calls+="report";assertEquals(42L,it.id)})
        assertEquals(listOf("save","report"),calls)
        assertThrows(IllegalStateException::class.java) {
            finishPilot(false,a,{error("commit failed")},{fail("sent after failure")})
        }
    }
    @Test fun shuffledTimelineLabelsAreNotTrusted() {
        val labels=listOf("Создан","Выехал","На месте","В пути","Выполнено")
        val times=listOf("10:00:00","10:00:10","10:03:20","10:05:00","10:16:40")
        val lines=labels.indices.flatMap { i -> listOf(OcrLine(labels[i],50,i*50,150,i*50+20),OcrLine(times[i],800,i*50,900,i*50+20)) }
        assertEquals(t,verifiedTimeline(lines,2000))
        assertNull(verifiedTimeline(lines.map { if(it.text=="Выполнено") it.copy(text="Создан") else it },2000))
    }
}
