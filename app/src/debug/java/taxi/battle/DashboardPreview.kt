package taxi.battle

import androidx.compose.runtime.Composable
import androidx.activity.compose.setContent

class DashboardPreviewActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TaxiTheme { DashboardPreview() } }
    }
}

@Composable
internal fun DashboardPreview() {
    val start=14*HOUR-3*HOUR
    val now=start+332*60_000
    val shift=Shift(1,1,"",start,null,start+12*HOUR,false,0,103000,1100000,histNorm=440000,histNormN=4)
    val orders=(0..13).map { i ->
        val fare=if(i==13) 66000L else if(i==12) 105000L else if(i==0) 94000L else 60000L
        val pay=when(i){13->46455L;12->73087L;11->38240L;10->48818L;else->48040L}
        val meters=when(i){13->5000;12->24000;11->8000;else->8182}
        Order(i+1L,1,fare,fare-pay,0,0,pay,tariff="Комфорт+",meters=meters,
            endAt=start+(if(i>=11) listOf(254,297,324)[i-11] else 22*(i+1))*60_000L)
    }
    val history=(1..4).map { day ->
        val oldStart=start-day*DAY
        Shift(100L+day,null,"",oldStart,oldStart+8*HOUR,oldStart+8*HOUR,false,0,0,shift.goal)
    }
    val historicalOrders=history.flatMap { old -> (1..5).map { hour ->
        Order(old.id*10+hour,old.id,88000,0,0,0,88000,endAt=old.start+hour*HOUR)
    } }
    DashboardShell(shift,now,0,{}, {},headerActions={Note("Предпросмотр")}) {
        ActiveDashboard(State(shifts=history+shift,orders=historicalOrders+orders),shift,now,{}) {}
    }
}
