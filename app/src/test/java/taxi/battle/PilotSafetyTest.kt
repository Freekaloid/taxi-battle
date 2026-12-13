package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class PilotSafetyTest {
    private fun line(text: String, x: Int, y: Int) = OcrLine(text,x,y,x+80,y+30)
    private val profile = line("Профиль",1800,1030)
    private val home = PilotFrame(listOf(line("Заказы",120,1030), line("Деньги",700,1030),
        line("Чаты",1300,1030), profile, line("Выйти на линию",200,450)),2000,1200)
    private val run = PilotRun().apply { begin(100) }
    private fun check(now: Long = 101, api: Int = 34, pkg: String? = "ru.yandex.taximeter",
                      connected: Boolean = true, shift: Boolean = true) = run.check(now,api,connected,shift,pkg)
    private fun rejects(code: PilotStop, action: () -> Unit) {
        assertEquals(code, assertThrows(Halt::class.java) { action() }.causeCode)
    }

    @Test fun otherOrUnknownWindowStopsRun() {
        for (pkg in listOf(null,"ru.yandex.taximeter.extra")) rejects(PilotStop.WINDOW) { check(pkg=pkg) }
    }
    @Test fun deadlineIncludesLastMillisecond() {
        check(now=60099)
        rejects(PilotStop.TIME) { check(now=60100) }
    }
    @Test fun cancelInvalidatesPendingAction() {
        run.end()
        rejects(PilotStop.USER) { check() }
    }
    @Test fun repeatedStartCannotExtendDeadline() {
        assertFalse(run.begin(60_000))
        rejects(PilotStop.TIME) { check(now=60101) }
    }
    @Test fun apiAndServiceAndShiftRequired() {
        rejects(PilotStop.API) { check(api=29) }
        rejects(PilotStop.SERVICE) { check(connected=false) }
        rejects(PilotStop.SHIFT) { check(shift=false) }
    }
    @Test fun diagnosticsUseOnlyAllowlistedReason() {
        assertNull(PilotStop.diagnostic("SCREEN\naddress=example"))
        assertEquals("Помощник Яндекс Про · Изменилось активное окно", PilotStop.diagnostic("WINDOW"))
    }
}
