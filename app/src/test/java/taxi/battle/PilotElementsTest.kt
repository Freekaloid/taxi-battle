package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class PilotElementsTest {
    @Test fun exactRussianOnly() {
        assertTrue(sameCaption("История заказов"," история заказов "))
        assertFalse(sameCaption("Комфорт+","Комфорт"))
        assertFalse(sameCaption("Выйти на линию","Уйти с линии"))
    }
}
