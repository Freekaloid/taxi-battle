package taxi.battle

import kotlinx.coroutines.withTimeoutOrNull

internal enum class ButtonState(val label: String) {
    READY("Готов"), PREPARING("Подготовка"), COLLECTING("Сбор · нажмите для стопа"),
    SAVED("Сохранено"), DUPLICATE("Уже учтён"), NO_SHIFT("Нет смены"),
    DATE("Нужна дата"), INCOMPLETE("Не удалось собрать"), STOPPED("Остановлено"), SUCCESS("Успешно"), ERROR("Ошибка")
}

internal data class ButtonSize(val width: Int, val height: Int)
internal fun fixedButtonSize(measure: (ButtonState) -> ButtonSize): ButtonSize {
    val sizes = ButtonState.entries.map(measure)
    return ButtonSize(sizes.maxOf { it.width }, sizes.maxOf { it.height })
}

