package taxi.battle

import org.json.JSONArray
import org.json.JSONObject

/** Persist the display values at the event time so delayed delivery cannot pick up a later shift. */
internal fun ReportArt.Card.snapshot():JSONObject {
    fun metrics(rows:List<ReportArt.Metric>)=JSONArray(rows.map { listOf(it.label,it.value,it.tone) })
    fun pts(rows:List<ReportArt.Point>)=JSONArray(rows.map { listOf(it.x,it.y) })
    val out=JSONArray()
    for(b in blocks)out.put(when(b){
        is ReportArt.Hero -> JSONArray(listOf("hero",b.label,b.amount,b.tone,b.note))
        is ReportArt.Grid -> JSONArray(listOf("grid",metrics(b.cells)))
        is ReportArt.ListRows -> JSONArray(listOf("rows",b.title,metrics(b.rows)))
        is ReportArt.Gauge -> JSONArray(listOf("gauge",b.title,b.value,b.fraction,b.note,b.split))
        is ReportArt.Bars -> JSONArray(listOf("bars",b.title,JSONArray(b.rows.map { listOf(it.label,it.value,it.amount,it.tone) })))
        is ReportArt.Plot -> JSONArray(listOf("plot",b.title,pts(b.points),pts(b.plan),b.start,b.end,b.columns))
    })
    return JSONObject().put("v",1).put("title",title).put("stamp",stamp).put("blocks",out).put("footer",footer)
}

internal fun JSONObject.reportCard():ReportArt.Card {
    require(getInt("v")==1)
    fun <T> rows(a:JSONArray,f:(JSONArray)->T)=List(a.length()){ f(a.getJSONArray(it)) }
    fun metrics(a:JSONArray)=rows(a){ReportArt.Metric(it.getString(0),it.getString(1),it.getInt(2))}
    fun pts(a:JSONArray)=rows(a){ReportArt.Point(it.getDouble(0),it.getDouble(1))}
    fun number(a:JSONArray,i:Int)=if(a.isNull(i)) null else a.getDouble(i)
    val blocks=rows(getJSONArray("blocks")){ a-> when(a.getString(0)){
        "hero"->ReportArt.Hero(a.getString(1),a.getString(2),a.getInt(3),a.getString(4))
        "grid"->ReportArt.Grid(metrics(a.getJSONArray(1)))
        "rows"->ReportArt.ListRows(a.getString(1),metrics(a.getJSONArray(2)))
        "gauge"->ReportArt.Gauge(a.getString(1),a.getString(2),number(a,3),a.getString(4),a.getBoolean(5))
        "bars"->ReportArt.Bars(a.getString(1),rows(a.getJSONArray(2)){ReportArt.Bar(it.getString(0),it.getString(1),number(it,2),it.getInt(3))})
        "plot"->ReportArt.Plot(a.getString(1),pts(a.getJSONArray(2)),pts(a.getJSONArray(3)),a.getString(4),a.getString(5),a.getBoolean(6))
        else->error("Unsupported report block")
    }}
    return ReportArt.Card(getString("title"),getString("stamp"),blocks,getString("footer"))
}
