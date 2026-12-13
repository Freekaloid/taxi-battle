package taxi.battle

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock

import java.io.File

// Isolated design fixtures. This probe neither opens Store nor initializes Telegram.
internal fun renderReportExamples(ctx: Context): String {
    val g=ReportArt.green;val r=ReportArt.red;val a=ReportArt.gold
    fun metric(k:String,v:String,t:Int=ReportArt.ink)=ReportArt.Metric(k,v,t)
    fun bar(k:String,v:String,n:Double?,t:Int=g)=ReportArt.Bar(k,v,n,t)
    fun pt(h:Double,k:Long)=ReportArt.Point(h,k.toDouble())
    val empty=State()
    for(key in listOf("days7","days30","month","all")){
        val page=requireNotNull(empty.botPage(key,System.currentTimeMillis()))
        val picture=requireNotNull(page.picture)
        val message=page.message()
        check(message.getJSONObject("picture").reportCard()==picture)
        File(ctx.filesDir,"empty-$key.png").writeBytes(ReportArt.png(picture))
        File(ctx.filesDir,"empty-$key.json").writeText(message.toString())
    }
    val stamp="ДЕМО  ·  01:28"
    val order=ReportArt.Card("Комфорт   /   Заказ №1",stamp,listOf(
        ReportArt.Hero("Выплата за заказ","+1 405,73 ₽",g,"Пассажир  1 606,00 ₽"),
        ReportArt.Gauge("Распределение оплаты","12,47% удержано",1405.73/1606,"Выплата  1 405,73 ₽     /     Удержания  200,27 ₽",true),
        ReportArt.Grid(listOf(metric("Пробег","24 км"),metric("Полное время","36 мин 04 с"),metric("Выплата за час","2 339 ₽/ч"),metric("Выплата за км","58,57 ₽/км"))),
        ReportArt.Hero("Результат смены  ·  1 заказ","−1 094,27 ₽",r,"Выплата  1 405,73 ₽    /    Плановое топливо  2 500 ₽"),
        ReportArt.Gauge("Личная цель   13 000 ₽","−8,4%",-.084,"Осталось заработать  14 094 ₽"),
        ReportArt.Grid(listOf(metric("Осталось времени","10 ч 21 мин"),metric("Необходимый темп","1 361 ₽/ч",a))),
        ReportArt.ListRows("Личный план",listOf(metric("Отставание","2 876 ₽",ReportArt.orange)))
    ),"Финансовая сверка сошлась")
    val detail=ReportArt.Card("Детали заказа   /   Комфорт №1",stamp,listOf(
        ReportArt.Hero("Итоговая выплата","1 405,73 ₽",g,"Оплата пассажира  1 606,00 ₽   ·   Пробег  24 км"),
        ReportArt.Bars("Удержания   ·   200,27 ₽",listOf(bar("Сервис","63,76 ₽",63.76,r),bar("Парк","72,27 ₽",72.27,r),bar("Налог","64,24 ₽",64.24,r))),
        ReportArt.ListRows("Внутри комиссии сервиса",listOf(metric("Комиссия Яндекса","0,00 ₽"),metric("Дополнительные услуги","63,76 ₽"),metric("В том числе НДС","—"))),
        ReportArt.ListRows("Хронология заказа",listOf(metric("01   Создан","23:54:38"),metric("02   Выехал","23:54:45"),metric("03   На месте","23:59:07"),metric("04   В пути","23:59:34"),metric("05   Выполнено","00:30:42"))),
        ReportArt.Grid(listOf(metric("Подача","4 мин 29 с"),metric("Ожидание","27 с"),metric("Поездка","31 мин 07 с"),metric("Полное время","36 мин 04 с")))
    ),"Финансовая сверка   ·   1 606,00 − 200,27 = 1 405,73 ₽")
    val shift=ReportArt.Card("Анализ смены   /   14:00–20:00","ДЕМО  ·  20:00",listOf(
        ReportArt.Hero("Результат после расходов","7 840 ₽",g,"С комиссией   ·   6 ч на смене"),
        ReportArt.Gauge("Личная цель   13 000 ₽","60,3%",.603,"Опережение линейного плана  1 340 ₽"),
        ReportArt.Plot("Динамика результата",listOf(pt(0.0,-300000),pt(.3,-234000),pt(.9,-140000),pt(1.3,-55000),pt(1.8,28000),pt(2.2,110000),pt(2.6,205000),pt(3.0,282000),pt(3.3,344000),pt(3.8,444000),pt(4.4,549000),pt(5.2,635000),pt(5.9,784000),pt(6.0,784000)),listOf(pt(0.0,0),pt(6.0,650000)),"14:00","20:00"),
        ReportArt.Grid(listOf(metric("Выручка","13 500 ₽"),metric("Выплаты","10 840 ₽"),metric("Удержания","2 660 ₽"),metric("Расходы","3 000 ₽"),metric("Заказы / пробег","12  /  148 км"),metric("Средний чек","1 125 ₽"),metric("Результат за час","1 307 ₽/ч"),metric("Нужный темп","860 ₽/ч",a))),
        ReportArt.Bars("Выплаты по интервалам",listOf(bar("14:00–15:00","1 600 ₽",1600.0),bar("15:00–18:00","5 840 ₽",5840.0),bar("18:00–20:00","3 400 ₽",3400.0)))
    ),"Неполные интервалы показаны в границах смены")
    val stats=ReportArt.Card("Моя статистика   /   Последние 7 дней","ДЕМО  ·  07–13 ДЕК",listOf(
        ReportArt.Hero("Общий результат","68 420 ₽",g,"5 завершённых смен   ·   64 заказа"),
        ReportArt.Grid(listOf(metric("В среднем за смену","13 684 ₽"),metric("Средний результат за час","1 240 ₽/ч"),metric("Выполнено целей","4 из 5"),metric("Доля успешных смен","80%",a))),
        ReportArt.Plot("Результаты смен",listOf(1320000L,1630000,940000,1320000,1632000).mapIndexed { i,v -> pt(i.toDouble(),v) },listOf(1300000L,1600000,1300000,1300000,1600000).mapIndexed { i,v->pt(i.toDouble(),v) },"07 дек","13 дек",true),
        ReportArt.Bars("Выплата за час работы",listOf(970,740,1450,1120,1050,1320,1680,1380).mapIndexed { i,v ->
            bar("%02d–%02d".format(i*3,(i*3+3)%24),"${rub(v*100L)}/ч",v.toDouble())
        })
    ),"Цель индивидуальна для каждой смены")
    return listOf("order" to order,"details" to detail,"shift" to shift,"stats" to stats).joinToString("\n") { (id,card) ->
        val start=SystemClock.elapsedRealtime()
        val bytes=ReportArt.png(card)
        val ms=SystemClock.elapsedRealtime()-start
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
        check(opts.outWidth==1080 && opts.outHeight>0)
        File(ctx.filesDir,"report-$id.png").writeBytes(bytes)
        "$id ${opts.outWidth}x${opts.outHeight} ${bytes.size} bytes ${ms} ms"
    }
}
