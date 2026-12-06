package taxi.battle

import org.junit.Assert.*
import org.junit.Test

class PilotElementsTest {
    private val label = NavLabel.PROFILE
    private val node = NavNode(label,Bounds(1600,997,2000,1103),true,true,true,7,false,true,false)
    private val glyph = OcrLine("unreadable",1751,1067,1850,1089)
    private fun read(nodes: List<NavNode> = listOf(node), lines: List<OcrLine> = listOf(glyph),
        covers: List<Bounds> = emptyList(), text: String = label.caption) =
        resolveElement(label,nodes,7,lines,lines,covers) { text }
    @Test fun exactRussianOnly() {
        for (v in NavLabel.entries) assertTrue(sameCaption(v.caption,v.caption.lowercase()))
        assertFalse(sameCaption("Комфорт+","Комфорт"))
        assertFalse(sameCaption("Выйти на линию","Уйти с линии"))
    }
    @Test fun uniqueBoth() {
        val el = read()
        assertEquals(Evidence.BOTH,el.evidence)
        assertEquals(glyph.bounds(),el.row!!.bounds())
    }
    @Test fun nodeAloneCannotSupplyPoint() {
        val el = read(lines=emptyList())
        assertEquals(Evidence.ACCESSIBILITY,el.evidence)
        assertNull(el.row)
    }
    @Test fun absent() = assertEquals(Evidence.ABSENT,read(emptyList()).evidence)
    @Test fun ambiguous() = assertEquals(Evidence.AMBIGUOUS,read(listOf(node,node)).evidence)
    @Test fun invisible() = assertNull(read(listOf(node.copy(visible=false))).row)
    @Test fun disabled() = assertNull(read(listOf(node.copy(enabled=false))).row)
    @Test fun foreignWindow() = assertEquals(Evidence.ABSENT,read(listOf(node.copy(window=8))).evidence)
    @Test fun conflict() = assertEquals(Evidence.CONFLICT,read(text="История заказов").evidence)
    @Test fun outsideNode() = assertEquals(Evidence.CONFLICT,read(lines=listOf(glyph.copy(text="Профиль",left=400))).evidence)
    @Test fun covered() = assertEquals(Evidence.COVERED,read(covers=listOf(glyph.bounds())).evidence)
    @Test fun stableAcrossFramesRequired() {
        val el = read()
        val f = PilotFrame(listOf(el.row!!),2000,1200,elements=listOf(el))
        val moved = f.copy(elements=listOf(read(listOf(node.copy(bounds=node.bounds.copy(left=1599))))))
        assertTrue(frameDifferences(f,moved,el.row,el.row).any { it.code==TraceCode.NAV_EVIDENCE_CHANGED })
    }
    @Test fun wrongScreenAndDanger() {
        val el = read()
        val frame = PilotFrame(listOf(el.row!!),2000,1200,elements=listOf(el))
        assertEquals(PilotStop.SCREEN,assertThrows(Halt::class.java){frame.requireScreen(PilotScreen.HOME)}.causeCode)
        assertEquals(PilotStop.WORK,assertThrows(Halt::class.java){
            frame.copy(original=listOf(glyph.copy(text="Входящий заказ"))).requireScreen(PilotScreen.HOME)
        }.causeCode)
    }
}
