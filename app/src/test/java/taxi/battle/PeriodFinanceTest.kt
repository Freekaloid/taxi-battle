package taxi.battle

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PeriodFinanceTest {
    private val start = java.time.Instant.parse("2026-12-08T20:00:00Z").toEpochMilli()
    private val shift = Shift(1,1,"",start,start+3*HOUR,start+3*HOUR,false,0,5000,10000)
    private val first = Order(1,1,105000,26663,1050,4200,73087,meters=24000,
        createdAt=start,endAt=start+1796000,durationSec=1500,tax=4200)
    private val second = Order(2,1,56200,4968,2529,2248,46455,meters=5000,
        createdAt=start+HOUR,endAt=start+HOUR+1212000,durationSec=782,tax=2248)
    private val state = State(shifts=listOf(shift),orders=listOf(first,second))

    @Test fun receiptsUseWeightedTotalsAndKeepExpensesSeparate() {
        val s=state.copy(entries=listOf(Entry(3,1,FUEL,3100,false,start),Entry(4,1,"Аренда",2000,false,start)))
        val p=s.finance(s.shifts,shift.end!!)
        assertEquals(161200L,p.gross); assertEquals(119542L,p.payout); assertEquals(41658L,p.held)
        assertEquals(29000L,p.meters); assertEquals(3008L,p.work); assertEquals(59771L,p.avgPay)
        assertEquals(4122L,p.perKm); assertEquals(143069L,p.perWorkHour)
        assertEquals(5100L,p.costs); assertEquals(114442L,p.net); assertNull(p.odo)
        assertEquals(39847L,p.hourly)
    }
    @Test fun missingWorkAndDistanceDoNotBecomeZero() {
        val s=state.copy(orders=listOf(first,second.copy(createdAt=null,meters=null)))
        val p=s.finance(s.shifts,shift.end!!)
        assertNull(p.work); assertNull(p.perWorkHour); assertNull(p.meters); assertNull(p.perKm)
        assertNull(second.copy(meters=0).tripKmRate)
        assertEquals(0L,first.copy(payout=0).workRate)
    }
    @Test fun periodsFollowMoscowShiftStartAndBucketsFollowOrderEnd() {
        val now=shift.end!!
        assertEquals(state.shifts,FinancePeriod.YESTERDAY.select(state,now))
        assertTrue(FinancePeriod.TODAY.select(state,now).isEmpty())
        val day=LocalDate.parse("2026-12-08")
        assertEquals(state.shifts,FinancePeriod.CUSTOM.select(state,now,day,day))
        val s=state.copy(orders=listOf(first,second.copy(endAt=start+HOUR)))
        val b=s.buckets(null,now)
        assertEquals(1,b[0].orders); assertEquals(56200L,b[0].avgCheck)
        assertEquals(105000L,b[7].gross); assertEquals(29000L,b.sumOf { it.meters ?: 0L })
        assertEquals(10800L,b.sumOf { it.workedSec }); assertEquals(2,b.sumOf { it.orders })
        assertNull(state.histNorm(shift)); assertNull(shift.copy(histNorm=10000,histNormN=1).historicalBaseline)
    }
}
