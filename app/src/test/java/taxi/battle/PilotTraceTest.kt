package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class PilotTraceTest {
    private val metrics = LookMetrics(100, 2100, 300, 10, 1600, 7, 7)
    private val target = OcrLine("Профиль", 1800, 1030, 1880, 1060)
    private val other = OcrLine("private passenger sample", 30, 50, 90, 110)
    private val home = PilotFrame(listOf(target.copy(text="Заказы", left=100,right=180),
        target.copy(text="Деньги",left=700,right=780), target.copy(text="Чаты",left=1300,right=1380),
        target, other, other.copy(text="Выйти на линию")), 2000,1200)
    private fun differences(fresh: PilotFrame, b: OcrLine = target) = frameDifferences(home,fresh,target,b)
    private fun event(code: TraceCode) = TraceEvent(code,100,Phase.COMPARE,Target.PROFILE,PilotScreen.HOME)

    @Test fun age1999() = assertTrue(metrics.copy(end=2099).failures().isEmpty())
    @Test fun age2000AndStableRevision() = assertTrue(metrics.failures().isEmpty())
    @Test fun age2001() = assertEquals(listOf(TraceCode.FRAME_STALE), metrics.copy(end=2101).failures())
    @Test fun revisionAlone() = assertEquals(listOf(TraceCode.REVISION_CHANGED), metrics.copy(revEnd=8).failures())
    @Test fun revisionAndAgeTogether() = assertEquals(listOf(TraceCode.REVISION_CHANGED,TraceCode.FRAME_STALE),
        metrics.copy(end=2101,revEnd=8).failures())
    @Test fun ownOverlay() {
        assertEquals(Source.OWN, sourceOf("taxi.battle","taxi.battle"))
        assertEquals(true, overlayMatch(7,7))
        assertEquals(false,overlayMatch(7,8))
        assertNull(overlayMatch(-1,-1))
    }
    @Test fun yandexSource() = assertEquals(Source.YANDEX,sourceOf("ru.yandex.taximeter","taxi.battle"))
    @Test fun unknownAndForeignSources() {
        assertEquals(Source.UNKNOWN,sourceOf(null,"taxi.battle"))
        assertEquals(Source.OTHER,sourceOf("private.package","taxi.battle"))
    }
    @Test fun overlayResize() {
        val delta = Bounds(85,31,280,86) - Bounds(100,40,280,86)
        assertEquals(Bounds(-15,-9,0,0),delta)
    }
    @Test fun onePixelOfTarget() {
        val b = target.copy(right=target.right+1)
        val diff = differences(home.copy(lines=home.lines.map { if(it==target)b else it }),b)
        assertEquals(listOf(Difference(TraceCode.TARGET_BOUNDS_CHANGED,b.bounds(),Bounds(0,0,1,0))),diff)
    }
    @Test fun otherGeometry() {
        val fresh = home.copy(lines=home.lines.map { if(it==other) it.copy(top=it.top+1) else it })
        assertEquals(Bounds(0,1,0,0),differences(fresh).single().delta)
    }
    @Test fun lineOrder() = assertEquals(listOf(Difference(TraceCode.LINE_ORDER_CHANGED)),
        differences(home.copy(lines=home.lines.reversed())))
    @Test fun changedOtherText() = assertEquals(listOf(Difference(TraceCode.OTHER_TEXT_CHANGED)),
        differences(home.copy(lines=home.lines.map { if(it==other) it.copy(text="secret") else it })))
    @Test fun changedCountAndSize() {
        val codes = differences(home.copy(w=2001,lines=home.lines-other)).map { it.code }
        assertTrue(codes.containsAll(listOf(TraceCode.FRAME_SIZE_CHANGED,TraceCode.LINE_COUNT_CHANGED)))
    }
    @Test fun changedTargetText() {
        val b = target.copy(text="ПРОФИЛЬ")
        assertTrue(differences(home.copy(lines=home.lines.map { if(it==target)b else it }),b)
            .any { it.code==TraceCode.TARGET_TEXT_CHANGED })
    }
    private fun checkMissing(fresh: PilotFrame, reason: TraceCode) {
        val seen = mutableListOf<TraceCode>()
        val halt = assertThrows(Halt::class.java) {
            home.verifiedTarget(fresh,PilotScreen.HOME,{ f -> f.lines.count { it.norm == target.norm } },
                { seen += it.code }) { it.label("Профиль") }
        }
        assertEquals(PilotStop.SCREEN,halt.causeCode)
        assertTrue(reason in seen)
    }
    @Test fun missingTarget() = checkMissing(home.copy(lines=home.lines-target),TraceCode.TARGET_MISSING)
    @Test fun ambiguousTarget() = checkMissing(home.copy(lines=home.lines+target),TraceCode.TARGET_AMBIGUOUS)
    @Test fun rejectedGesture() = assertEquals(TraceCode.GESTURE_REJECTED,gestureOutcome(false,Callback.NONE))
    @Test fun cancelledGesture() = assertEquals(TraceCode.GESTURE_CANCELLED,gestureOutcome(true,Callback.CANCELLED))
    @Test fun callbackTimeout() = assertEquals(TraceCode.GESTURE_CALLBACK_TIMEOUT,gestureOutcome(true,Callback.NONE))
    @Test fun completedGestureStillRequiresDestination() {
        assertEquals(TraceCode.GESTURE_COMPLETED,gestureOutcome(true,Callback.COMPLETED))
        val sequence = mutableListOf(event(TraceCode.GESTURE_COMPLETED))
        val stop = assertThrows(Halt::class.java) {
            home.observeScreen(PilotScreen.PROFILE,FrameSide.AFTER) { diff ->
                sequence += event(diff.code).copy(phase=Phase.AFTER_GESTURE,side=diff.side,observed=diff.observed)
            }
        }
        assertEquals(PilotStop.SCREEN,stop.causeCode)
        assertEquals(Observation.UNCONFIRMED,sequence.last().observed)
        assertEquals(FrameSide.AFTER,sequence.last().side)
    }
    @Test fun historyBoundAndPrivacy() {
        val trace = PilotTrace()
        repeat(513) { trace.add(event(TraceCode.ACCESSIBILITY).copy(source=sourceOf("private.package","taxi.battle"))) }
        differences(home.copy(lines=home.lines-other)).forEach { trace.add(event(it.code)) }
        val text = trace.render()
        assertFalse(text.contains(other.text))
        assertFalse(text.contains("private.package"))
        assertEquals(513,text.lines().size)
        assertTrue(text.contains("Пропущено ранних событий: 3"))
    }
}
