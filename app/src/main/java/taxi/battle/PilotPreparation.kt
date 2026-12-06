package taxi.battle

import kotlinx.coroutines.withTimeoutOrNull

internal enum class ButtonState(val label: String) {
    READY("Готов"), PREPARING("Подготовка"), COLLECTING("Сбор · нажмите для стопа"),
    SAVED("Заказ сохранён"), DUPLICATE("Заказ уже учтён"), NO_SHIFT("Не определена смена"),
    DATE("Требуется подтверждение даты"), INCOMPLETE("Сбор не завершён"), STOPPED("Остановлено"), SUCCESS("Успешно"), ERROR("Ошибка")
}

internal data class ButtonSize(val width: Int, val height: Int)
internal fun fixedButtonSize(measure: (ButtonState) -> ButtonSize): ButtonSize {
    val sizes = ButtonState.entries.map(measure)
    return ButtonSize(sizes.maxOf { it.width }, sizes.maxOf { it.height })
}

// The preparation step returns no image. Only the protected capture can supply the frame to navigation.
internal suspend fun <T> preparedFrame(
    timeoutMs: Long = 8_000,
    checkContext: () -> Unit,
    prepare: suspend () -> Unit,
    capture: suspend () -> T
): T {
    checkContext()
    withTimeoutOrNull(timeoutMs) { prepare(); true } ?: halt(PilotStop.PREPARE_TIMEOUT)
    checkContext()
    return capture()
}
