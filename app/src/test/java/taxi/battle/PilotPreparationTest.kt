package taxi.battle

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PilotPreparationTest {
    @Test fun fixedSizeIncludesEveryLabel() {
        val measured = mutableSetOf<ButtonState>()
        val size = fixedButtonSize {
            measured += it
            ButtonSize(it.label.length, if (it == ButtonState.ERROR) 2 else 1)
        }
        assertEquals(ButtonState.entries.toSet(), measured)
        assertEquals(ButtonSize(ButtonState.entries.maxOf { it.label.length }, 2), size)
    }

    @Test fun noCaptureOrNavigationWhilePreparing() = runBlocking {
        val warm = CompletableDeferred<Unit>()
        var captured = false
        var navigated = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            preparedFrame(checkContext = {}, prepare = { warm.await() }) { captured = true }
            navigated = true
        }
        assertFalse(captured || navigated)
        warm.complete(Unit)
        job.join()
        assertTrue(captured && navigated)
    }

    @Test fun cancelWhilePreparing() = runBlocking {
        var captured = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            preparedFrame(checkContext = {}, prepare = { awaitCancellation() }) { captured = true }
        }
        job.cancelAndJoin()
        assertFalse(captured)
    }

    @Test fun localDeadline() {
        val failure = assertThrows(Halt::class.java) {
            runBlocking { preparedFrame(30, {}, { awaitCancellation() }) { error("unexpected capture") } }
        }
        assertEquals(PilotStop.PREPARE_TIMEOUT, failure.causeCode)
    }

    @Test fun initErrorStopsCapture() {
        assertEquals(PilotStop.OCR_INIT, assertThrows(Halt::class.java) {
            runBlocking { preparedFrame(checkContext = {}, prepare = { halt(PilotStop.OCR_INIT) }) { error("unexpected capture") } }
        }.causeCode)
    }

    private fun contextLost(shift: Boolean, pkg: String?, expected: PilotStop) {
        val run = PilotRun().apply { begin(0) }
        var warmed = false
        val stop = assertThrows(Halt::class.java) {
            runBlocking {
                preparedFrame(checkContext = {
                    run.check(500,34,true,!warmed || shift,if (warmed) pkg else "ru.yandex.taximeter")
                }, prepare = { warmed = true }) { error("unexpected capture") }
            }
        }
        assertEquals(expected, stop.causeCode)
    }
    @Test fun windowLost() = contextLost(true,null,PilotStop.WINDOW)
    @Test fun shiftClosed() = contextLost(false,"ru.yandex.taximeter",PilotStop.SHIFT)

    @Test fun dangerInPreparation() {
        assertEquals(PilotStop.WORK, assertThrows(Halt::class.java) {
            runBlocking {
                preparedFrame(checkContext = {}, prepare = {
                    if (PilotFrame.dangerous("Входящий заказ")) halt(PilotStop.WORK)
                }) { error("unexpected capture") }
            }
        }.causeCode)
    }

    @Test fun freshCaptureFollowsRecheck() = runBlocking {
        val steps = mutableListOf<String>()
        val frame = Any()
        val actual = preparedFrame(checkContext = { steps += "check" }, prepare = { steps += "prepare" }) {
            steps += "capture"
            frame
        }
        assertSame(frame,actual)
        assertEquals(listOf("check","prepare","check","capture"),steps)
    }

    @Test fun protectedAgeAndRevisionStillApply() {
        val metrics = LookMetrics(100,2100,10,20,1900,6,6)
        assertTrue(metrics.failures().isEmpty())
        assertEquals(listOf(TraceCode.REVISION_CHANGED,TraceCode.FRAME_STALE),
            metrics.copy(end=2101,revEnd=7).failures())
    }
}
