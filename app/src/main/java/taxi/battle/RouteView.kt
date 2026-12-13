package taxi.battle

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

// Lives only on the service stack. Never serialize captions or node paths into diagnostics.
internal data class RouteItem(val path: List<Int>, val box: Bounds, val caption: String,
    val clickable: Boolean, val scrollable: Boolean, val forward: Boolean, val backward: Boolean = false) {
    val parts = caption.lines().map(String::trim).filter(String::isNotEmpty)
    val title get() = parts.firstOrNull().orEmpty()
    val cy get() = (box.top+box.bottom)/2
    fun inside(parent: RouteItem) = path.size > parent.path.size && path.take(parent.path.size)==parent.path
}

internal class RouteView(val items: List<RouteItem>, val w: Int, val h: Int) {
    // Only controls covering the point or swipe corridor can intercept this action.
    fun blocksPath(x:Int, top:Int, bottom:Int) = items.any { item ->
        val b=item.box
        x >= b.left && x < b.right && top < b.bottom && bottom >= b.top &&
            (PilotFrame.dangerous(item.caption) || item.parts.any { it in statusControls })
    }
    /** Управление текущим заказом в любом месте экрана. Внутри карточки истории те же слова — подписи этапов, их не считаем. */
    val busy get() = (if (screen == PilotScreen.CARD) cardPanel else null).let { card ->
        items.any { PilotFrame.dangerous(it.caption) && (card == null || !it.inside(card)) }
    }
    fun unique(label: String) = items.filter { sameCaption(it.caption,label) }.singleOrNull()
    val profile get() = items.filter { row -> row.parts.any { sameCaption(it,"Профиль") } && row.cy > h*.75 }.singleOrNull()
    val orders get() = unique("Заказы")?.takeIf { it.box.left < w*.25 && it.cy > h*.75 }
    val profilePanel get() = items.filter { it.scrollable && it.box.right-it.box.left > w*.7 && it.box.bottom-it.box.top > h*.4 }.singleOrNull()
    fun historyTarget(): RouteItem? {
        if (screen != PilotScreen.PROFILE) halt(PilotStop.PROFILE_CHANGED)
        val panel = requireNotNull(profilePanel)
        val matches = items.filter { it.inside(panel) && sameCaption(it.caption,"История заказов") }
        if (matches.size > 1) halt(PilotStop.HISTORY_AMBIGUOUS)
        return matches.singleOrNull()
    }
    fun profileContent(panel: RouteItem) = items.filter { it.inside(panel) }.map { it.caption to it.box }
    fun profileScrollStop(panel: RouteItem, scrolls: Int, unchanged: Boolean): PilotStop? = when {
        panel.backward && !panel.forward -> PilotStop.HISTORY_MISSING
        unchanged -> PilotStop.PROFILE_STALLED
        scrolls >= 6 -> PilotStop.HISTORY_MISSING
        else -> null
    }
    val cardPanel get() = items.filter { it.scrollable && it.box.left < w*.1 && it.box.right in (w*.35).toInt()..(w*.65).toInt() }.singleOrNull()
    private val timedRows get() = items.filter { it.clickable && it.parts.any { part -> CLOCK.containsMatchIn(part) } }
    val completed get() = timedRows.filter { row ->
        row.parts.count { it.equals("Завершён",true) || it.equals("Завершен",true) } == 1 &&
            row.parts.none { it.contains("отмен",true) || it.contains("активн",true) }
    }.sortedBy { it.box.top }.let { rows -> rows.firstOrNull()?.takeIf { first -> rows.count { it.box.top==first.box.top }==1 } }
    val confirmedCompletedCard get() = screen == PilotScreen.CARD && cardPanel?.let { panel ->
        items.any { it.inside(panel) && it.parts.any { part -> part.equals("Завершён",true) || part.equals("Завершен",true) } }
    } == true
    val screen: PilotScreen? get() = when {
        // В истории Яндекс Про видны нижние вкладки «Заказы» и «Профиль», поэтому история проверяется первой.
        completed != null && profilePanel != null -> PilotScreen.HISTORY
        profile!=null && orders!=null -> if (profilePanel!=null) PilotScreen.PROFILE else PilotScreen.HOME
        cardPanel?.let { panel -> items.any { it.inside(panel) && (it.title in cardSigns || readCardHeader(it.title)!=null) } }==true -> PilotScreen.CARD
        else -> null
    }
    companion object {
        private val statusControls=setOf("Выйти на линию","Уйти с линии","Выйти с линии")
        private val CLOCK = Regex("""\b\d{1,2}:\d{2}\b""")
        val sections = listOf("Оплата от пассажира","Комиссия и услуги сервиса","Комиссия парка","Другие удержания","Чаевые","Итого","Длительность поездки")
        val cardSigns = sections + listOf("Завершен","Завершён","Ваш доход","Расчёт стоимости","Детали заказа","Тариф","Пробег","Номер заказа","Создан","Выполнено","Способ оплаты","Ожидаемое время подачи","На месте","В пути","Выехал","Удержание налогов","Оплата картой","Цена","Заказ","Комиссии сервиса","Дополнительные услуги")
    }
}

@Suppress("DEPRECATION")
internal fun readRoute(root: AccessibilityNodeInfo?, window: Int): RouteView {
    if(root==null) halt(PilotStop.WINDOW)
    val screen = Rect().also(root::getBoundsInScreen)
    val rows = mutableListOf<RouteItem>()
    var count=0
    fun visit(n: AccessibilityNodeInfo, path: List<Int>) {
        try {
            if(n.windowId!=window || n.packageName?.toString()!=AutoService.YP) halt(PilotStop.WINDOW)
            if(++count>1600 || path.size>64) halt(PilotStop.TREE_LIMIT)
            if(n.isVisibleToUser) {
                val text=n.text?.toString().orEmpty()
                val desc=n.contentDescription?.toString().orEmpty()
                val rect=Rect().also(n::getBoundsInScreen)
                if(n.isEnabled && rect.intersect(screen)) {
                    val caption=listOf(text,desc).filter(String::isNotBlank).distinct().joinToString("\n").trim()
                    if(caption.isNotEmpty() || n.isScrollable || n.isClickable)
                        rows += RouteItem(path,Bounds(rect.left,rect.top,rect.right,rect.bottom),caption,n.isClickable,n.isScrollable,
                            n.actionList.any { it.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD },
                            n.actionList.any { it.id==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD })
                }
            }
            for(i in 0 until n.childCount) n.getChild(i)?.let { visit(it,path+i) }
        } finally { n.recycle() }
    }
    visit(root,emptyList())
    return RouteView(rows,screen.right,screen.bottom)
}

@Suppress("DEPRECATION")
internal fun nativeAction(root: AccessibilityNodeInfo?, window: Int, item: RouteItem, action: Int, confirmBounds: (Bounds) -> Unit = {}): Boolean {
    var n=root ?: halt(PilotStop.WINDOW)
    try {
        for(i in item.path) {
            val child=n.getChild(i) ?: halt(PilotStop.MOVED)
            n.recycle()
            n=child
        }
        val r=Rect().also(n::getBoundsInScreen)
        val label=listOfNotNull(n.text?.toString(),n.contentDescription?.toString()).filter(String::isNotBlank).distinct().joinToString("\n").trim()
        if(n.windowId!=window || n.packageName?.toString()!=AutoService.YP || !n.isVisibleToUser || !n.isEnabled ||
            label!=item.caption || r.isEmpty) halt(PilotStop.MOVED)
        confirmBounds(Bounds(r.left,r.top,r.right,r.bottom))
        return n.performAction(action)
    } finally { n.recycle() }
}
