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

}
