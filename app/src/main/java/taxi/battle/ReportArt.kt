package taxi.battle

import android.graphics.*
import java.io.ByteArrayOutputStream

/** Values are presentation data supplied by the report. The renderer never reads Store. */
internal object ReportArt {
    const val width = 1080
    const val bg = 0xff101418.toInt()
    const val panel = 0xff1b222a.toInt()
    const val line = 0xff303841.toInt()
    const val ink = 0xffeef1f4.toInt()
    const val dim = 0xffa6afb9.toInt()
    const val gold = 0xffedc66c.toInt()
    const val green = 0xff71d5a1.toInt()
    const val red = 0xffe17c7c.toInt()
    const val orange = 0xffe9a15b.toInt()

    data class Metric(val label: String, val value: String, val tone: Int = ink)
    data class Bar(val label: String, val value: String, val amount: Double?, val tone: Int = green)
    data class Point(val x: Double, val y: Double)
    data class Card(val title: String, val stamp: String, val blocks: List<Block>, val footer: String)
    sealed interface Block
    data class Hero(val label: String, val amount: String, val tone: Int, val note: String) : Block
    data class Grid(val cells: List<Metric>) : Block
    data class ListRows(val title: String, val rows: List<Metric>) : Block
    data class Bars(val title: String, val rows: List<Bar>) : Block
    data class Gauge(val title: String, val value: String, val fraction: Double?, val note: String, val split: Boolean = false) : Block
    data class Plot(val title: String, val points: List<Point>, val plan: List<Point>,
        val start: String, val end: String, val columns: Boolean = false) : Block

    private fun height(b: Block) = when(b) {
        is Hero -> 207
        is Grid -> ((b.cells.size+1)/2)*112
        is ListRows -> 88+b.rows.size*53
        is Bars -> 86+b.rows.size*58
        is Gauge -> 158
        is Plot -> 310
    }

    fun png(card: Card): ByteArray {
        val h = 132 + card.blocks.sumOf { height(it)+16 } + 54
        val bitmap = Bitmap.createBitmap(width,h,Bitmap.Config.ARGB_8888)
        return try {
            val draw = Sheet(Canvas(bitmap))
            draw.header(card)
            var top = 132
            for (block in card.blocks) {
                draw.block(block,top,height(block))
                top += height(block)+16
            }
            draw.text(card.footer,40,top+24,25,dim,max=1000)
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private class Sheet(val c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(s: String,x: Int,y: Int,size: Int,color: Int,bold: Boolean=false,max: Int=960,right: Boolean=false) {
            p.style=Paint.Style.FILL
            p.color=color
            p.typeface=if(bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            p.textAlign=if(right) Paint.Align.RIGHT else Paint.Align.LEFT
            p.textSize=size.toFloat()
            val measured=p.measureText(s)
            if(measured>max) p.textSize*=max/measured
            c.drawText(s,x.toFloat(),y.toFloat(),p)
        }
        fun box(x:Int,y:Int,r:Int,b:Int,color:Int,radius:Int=0) {
            p.style=Paint.Style.FILL
            p.color=color
            c.drawRoundRect(x.toFloat(),y.toFloat(),r.toFloat(),b.toFloat(),radius.toFloat(),radius.toFloat(),p)
        }
        fun stroke(x:Float,y:Float,r:Float,b:Float,color:Int,width:Float,dotted:Boolean=false) {
            p.color=color
            p.strokeWidth=width
            p.pathEffect=if(dotted) DashPathEffect(floatArrayOf(12f,8f),0f) else null
            c.drawLine(x,y,r,b,p)
            p.pathEffect=null
        }
        fun header(card: Card) {
            c.drawColor(bg)
            box(40,25,96,79,panel,12)
            box(48,48,88,64,gold,5)
            val roof=Path().apply { moveTo(52f,49f);lineTo(58f,36f);lineTo(79f,36f);lineTo(85f,49f);close() }
            p.color=gold;c.drawPath(roof,p)
            box(58,40,79,48,panel,2)
            box(51,60,57,68,gold,2);box(79,60,85,68,gold,2)
            text("РАБСТВО ЯНДЕКСА",115,65,33,ink,true)
            text(card.stamp,1040,62,28,dim,right=true,max=400)
            text(card.title,40,111,30,gold,true)
        }
        fun block(b:Block,y:Int,h:Int) {
            box(40,y,1040,y+h,line,22)
            box(42,y+2,1038,y+h-2,panel,21)
            when(b) {
                is Hero -> {
                    text(b.label,72,y+52,30,dim)
                    text(b.amount,68,y+145,90,b.tone,true)
                    text(b.note,72,y+188,29,dim)
                }
                is Grid -> b.cells.forEachIndexed { i,m ->
                    val x=72+i%2*498;val t=y+i/2*112
                    if(i%2==1) box(x-30,t+18,x-28,t+96,line)
                    if(i>=2) box(x,t,x+440,t+2,line)
                    text(m.label,x,t+39,27,dim,max=444)
                    text(m.value,x,t+88,45,m.tone,true,max=444)
                }
                is ListRows -> {
                    text(b.title,72,y+53,37,ink,true)
                    b.rows.forEachIndexed { i,m ->
                        val t=y+102+i*53
                        text(m.label,72,t,30,dim,max=525)
                        text(m.value,1008,t,32,m.tone,true,max=400,right=true)
                    }
                }
                is Gauge -> {
                    text(b.title,72,y+46,32,ink,true,max=560)
                    text(b.value,1008,y+46,33,gold,true,max=365,right=true)
                    box(72,y+68,1008,y+86,if(b.split) red else line,8)
                    b.fraction?.let { f -> val w=(936*f.coerceIn(0.0,1.0)).toInt()
                        if(w>0) box(72,y+68,72+w,y+86,if(b.split) green else gold,8)
                    }
                    text(b.note,72,y+130,30,dim)
                }
                is Bars -> {
                    text(b.title,72,y+54,37,ink,true)
                    val scale=b.rows.maxOfOrNull { kotlin.math.abs(it.amount ?: 0.0) } ?: 0.0
                    b.rows.forEachIndexed { i,r ->
                        val t=y+100+i*58
                        text(r.label,72,t,28,dim,max=355)
                        box(444,t-18,760,t-4,line,6)
                        if(r.amount!=null && scale>0) {
                            val w=(316*kotlin.math.abs(r.amount)/scale).toInt()
                            if(w>0) box(444,t-18,444+w,t-4,r.tone,6)
                        }
                        text(r.value,1008,t,29,r.tone,true,max=227,right=true)
                    }
                }
                is Plot -> plot(b,y)
            }
        }
        fun plot(b:Plot,y:Int) {
            text(b.title,72,y+48,36,ink,true,max=630)
            text("Факт   /   Цель",1008,y+48,27,gold,right=true)
            if(b.points.isEmpty()){text("Недостаточно данных",72,y+165,36,dim);return}
            val series=b.points+b.plan
            val lo=minOf(0.0,series.minOf { it.y });val hi=maxOf(lo+1,series.maxOf { it.y })
            val minX=series.minOf { it.x };val span=(series.maxOf { it.x }-minX).coerceAtLeast(1.0)
            fun x(v:Double)=(180+790*(v-minX)/span).toFloat()
            fun py(v:Double)=(y+240-150*(v-lo)/(hi-lo)).toFloat()
            for(v in listOf(lo,0.0,hi).distinct()) {
                stroke(164f,py(v),998f,py(v),line,2f)
                text(rub(Math.round(v)),149,py(v).toInt()+8,23,dim,max=96,right=true)
            }
            if(b.columns) for(pt in b.points) {
                val cx=x(pt.x).toInt()
                val half=minOf(25,300/b.points.size)
                box(cx-half,minOf(py(0.0),py(pt.y)).toInt(),cx+maxOf(1,half),maxOf(py(0.0),py(pt.y)).toInt(),if(pt.y<0) red else green,4)
            } else b.points.zipWithNext().forEach { (a,z) ->
                stroke(x(a.x),py(a.y),x(z.x),py(a.y),if(a.y<0) red else green,5f)
                stroke(x(z.x),py(a.y),x(z.x),py(z.y),if(z.y<0) red else green,5f)
            }
            b.plan.zipWithNext().forEach { (a,z)->stroke(x(a.x),py(a.y),x(z.x),py(z.y),gold,4f,true) }
            text(b.start,164,y+285,26,dim)
            text(b.end,998,y+285,26,dim,right=true)
        }
    }
}
