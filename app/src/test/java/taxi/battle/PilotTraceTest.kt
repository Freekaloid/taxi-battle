package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class PilotTraceTest {
    private val target = OcrLine("Профиль", 1800, 1030, 1880, 1060)
    private val other = OcrLine("private passenger sample", 30, 50, 90, 110)
    private val home = PilotFrame(listOf(target.copy(text="Заказы", left=100,right=180),
        target.copy(text="Деньги",left=700,right=780), target.copy(text="Чаты",left=1300,right=1380),
        target, other, other.copy(text="Выйти на линию")), 2000,1200)
    private fun event(code: TraceCode) = TraceEvent(code,100,Phase.COMPARE,Target.PROFILE,PilotScreen.HOME)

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
    @Test fun gestureOutcomes() {
        assertEquals(TraceCode.GESTURE_REJECTED,gestureOutcome(false,Callback.NONE))
        assertEquals(TraceCode.GESTURE_CANCELLED,gestureOutcome(true,Callback.CANCELLED))
        assertEquals(TraceCode.GESTURE_CALLBACK_TIMEOUT,gestureOutcome(true,Callback.NONE))
        assertEquals(TraceCode.GESTURE_COMPLETED,gestureOutcome(true,Callback.COMPLETED))
    }
    @Test fun historyBoundAndPrivacy() {
        val trace = PilotTrace()
        repeat(515) { trace.add(event(TraceCode.ACCESSIBILITY).copy(source=sourceOf("private.package","taxi.battle"))) }
        val text = trace.render()
        assertFalse(text.contains("private.package"))
        assertEquals(513,text.lines().size)
        assertTrue(text.contains("Пропущено ранних событий: 3"))
    }
}
