package taxi.battle

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class CollectedOrderTest {
    private val jan = LocalDate.of(2027,1,1)
    private val midnight = jan.atStartOfDay().toInstant(ZoneOffset.ofHours(3)).toEpochMilli()
    private val shift = Shift(1,null,"test",midnight-HOUR,midnight+HOUR,midnight+HOUR,false,0,0,0)
    private val number = "12345678"
    private val card = PilotCard(readCardHeader("1 января · 00:01"),Timeline(86300,86305,86350,60,120,null),
        number,Details(number,"Эконом",1000,60),Cost(10000,1000,100,400,8500,true),null,CardExtra())
    private val candidate = PilotAssessment(card,null,null,emptyList(),review=RouteReview(emptyMap(),true,true,true,true))
    private fun resolve(c: PilotAssessment=candidate,s: State=State(shifts=listOf(shift)))=c.resolve(s,midnight+DAY)

    @Test fun headerOnEitherSideOfNewYear() {
        for(h in listOf("1 января · 00:01","31 декабря · 23:59")) {
            val o=resolve(candidate.copy(card=card.copy(header=readCardHeader(h)))).order!!
            assertEquals(midnight-100000L,o.createdAt)
            assertEquals(midnight+120000L,o.endAt)
        }
    }
    @Test fun calendarContextAndOpenShift() {
        val s=State(shifts=listOf(shift.copy(end=null)))
        assertEquals(PilotStop.DATE,resolve(candidate,s).code)
        assertEquals(PilotStop.SAVED,resolve(candidate.copy(historyDate=jan),s).code)
        assertEquals(PilotStop.DATE,resolve(candidate.copy(historyDate=jan.plusDays(1)),s).code)
        assertEquals(jan,historyDay(listOf("Сегодня","00:01"),midnight+1000))
    }
    @Test fun confirmedCalendarOnlyCoversSubsequentTripsInSameLiveShift() {
        val live = shift.copy(end=null)
        val state = State(shifts=listOf(live))
        val now = midnight+180000L
        val anchor = candidate.resolve(state,now,jan).order!!
        assertEquals(now,anchor.calendarConfirmedAt)
        val subsequent = candidate.copy(card=card.copy(number="22345678",details=card.details!!.copy(number="22345678"),
            stages=Timeline(181,182,183,184,200,null)))
        val saved = state.copy(orders=listOf(anchor))
        assertEquals(PilotStop.SAVED,subsequent.resolve(saved,now+60000L).code)
        assertEquals(PilotStop.DATE,subsequent.copy(card=subsequent.card.copy(stages=card.stages)).resolve(saved,now+60000L).code)
        assertEquals(PilotStop.DATE,subsequent.resolve(saved.copy(shifts=listOf(live.copy(id=2))),now+60000L).code)
        assertEquals(PilotStop.DATE,subsequent.resolve(saved,midnight+DAY).code)
        assertEquals(PilotStop.NO_SHIFT,subsequent.copy(historyDate=jan.minusYears(1)).resolve(saved,now+60000L).code)
    }
    @Test fun suggestsOneValidatedDateButRequiresConfirmation() {
        val s=State(shifts=listOf(shift.copy(end=null)))
        val now=midnight+180000L
        assertEquals(jan,candidate.suggestDate(s,now))
        assertEquals(PilotStop.DATE,candidate.resolve(s,now).code)
        assertEquals(PilotStop.SAVED,candidate.resolve(s,now,jan).code)
        val conflict=candidate.copy(historyDate=jan.plusDays(1))
        assertNull(conflict.suggestDate(s,now))
        assertEquals(PilotStop.DATE,conflict.resolve(s,now,jan).code)
    }
    @Test fun tabletTestShiftRejectsWorkingOrder() {
        assertEquals(PilotStop.NO_SHIFT,candidate.copy(historyDate=jan).resolve(
            State(shifts=listOf(shift.copy(id=1796562285408L))),midnight+DAY).code)
    }
    @Test fun anonymousOrLooseOrderRequiresReview() {
        val s=State(shifts=listOf(shift))
        val existing=resolve().order!!.copy(number=null,source="manual")
        assertEquals(PilotStop.REVIEW_DUP,resolve(s=s.copy(orders=listOf(existing))).code)
        assertEquals(PilotStop.REVIEW_DUP,resolve(s=s.copy(loose=listOf(Loose(1,1,midnight,card.details!!)))).code)
    }
    @Test fun partialPreviewDoesNotWrite() {
        assertEquals(PilotStop.PARTIAL,resolve(candidate.copy(review=candidate.review!!.copy(sections=false))).code)
    }
}
