package taxi.battle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    private val min = 60_000L
    private val day0 = EXPERIMENT_START                       // 04.12.2026 00:00 МСК, пятница
    private fun at(h: Int, m: Int = 0) = day0 + h * HOUR + m * min
    private var seq = 100L
    private val id = { ++seq }

    private fun shift(start: Long, bought: Boolean = false, end: Long? = null, plannedEnd: Long = start + 12 * HOUR, sid: Long = 1, car: String = "A") =
        Shift(id = sid, number = 1, car = car, start = start, end = end, plannedEnd = plannedEnd, bought = bought, buyCost = 3_200_00, plannedFuel = 2_500_00, goal = 11_000_00)
    private fun cost(fare: Long, total: Long) = Parsed(Cost(fare, fare - total, 0, 0, total, true), null)
    private fun det(no: String, durMin: Int, km: Int = 10) = Parsed(null, Details(no, "Комфорт", km * 1000, durMin * 60, "Безналичные"))

    // ---------- Распознавание (дословный вывод ML Kit на файлах из samples/) ----------

    @Test fun costScreen() {
        val p = parse(listOf("07:53", "Расчёт стоимости", "Оплата от пассажира", "1 271 ₽", "−361,26 ₽", "-12,71 ₽", "-50,84 ₽", "Итого", "846,19 ₽"))
        assertEquals(Cost(1271_00, 361_26, 12_71, 50_84, 846_19, true), p.cost)
        assertNull(p.details)
    }

    @Test fun realScreenshotRubleSignLostKopeckRoundingAndMapLabels() {
        val p = parse("11:32 1 | 782-1KBAPTAI | 426 P V | OnnaTa oT NaCcaKMpa | -121,08P V | | KoMMCCUA M ycnyru cepBnca | -4,26 P v | -17,04 v | nOPOroMINIOBO | 2HIB | MTOro | 283,61P v".split(" | "))
        assertEquals(Cost(426_00, 121_08, 4_26, 17_04, 283_61, true), p.cost)     // 426 − 121,08 − 4,26 − 17,04 = 283,62 на экране 283,61
        val q = parse("11:37 1 | E105 | 341 P V | -20,94 Pv | HKLI N° 2 PHLIX | -15,35 P v | 11-2W12 | -13,64 Pv | 291,07 Pv | E MTOro".split(" | "))
        assertEquals(Cost(341_00, 20_94, 15_35, 13_64, 291_07, true), q.cost)
    }

    @Test fun wrongSumGoesToReviewAndLostCommaIsMarkedRepaired() {
        val bad = parse("22:08 | 777P v | OPv Mc | -7,77P v | -31,08P v | VToro | 528,26 Pv".split(" | ")).cost!!
        assertEquals(Cost(777_00, 0, 7_77, 31_08, 528_26, checked = false), bad)
        val fixed = parse(listOf("796P v", "-215,42 Pv", "-796P v", "31,84Pv", "540,78Pv")).cost!!
        assertEquals(Cost(796_00, 215_42, 7_96, 31_84, 540_78, checked = true, repaired = true), fixed)
        assertEquals(Parsed(null, null, unreadable = true), parse("08:09 | 1558P v | 1209Pv | -70,11Pv | 136699Pv".split(" | ")))
    }

    @Test fun detailsScreen() {
        val p = parse("11:37 1 | CraTyc | 3aBepuIeH | Tapuo | KoM¢opT+ | 850756 | HOMep 3aka3a | 07:47 V | 3 KM | Npoõer | Onnata | 5esHaIMYHbIe".split(" | "))
        assertEquals(Parsed(null, Details("850756", "Комфорт+", 3000, 7 * 60 + 47, "Безналичные")), p)
        assertEquals("Корпоративный", parseDetails("850885 | KOMopT+ | 36:27 v | 32 KM | OnnaTa | KopnopaTMBHbIĂ".split(" | "))!!.payment)
        assertNull(parseDetails(listOf("36 KM")))                      // пробег без номера заказа — не экран деталей
        assertEquals(Parsed(null, null), parse(listOf("11:13", "О планшете", "Версия Android", "14")))
    }

    // ---------- Склейка скриншотов ----------

    @Test fun twoScreenshotsMakeOneOrderInEitherOrder() {
        var s = State(shifts = listOf(shift(at(6))))
        val a = s.ingest(1, cost(1000_00, 700_00), at(7), id)
        assertNull(a.completed)                                         // после первого скриншота отчёта нет
        assertEquals(700_00, a.state.stats(a.state.shifts[0], at(7)).income)   // но деньги уже в итоге смены
        assertEquals(1, a.state.stats(a.state.shifts[0], at(7)).waiting)
        val b = a.state.ingest(1, det("111111", 20), at(7, 1), id)
        assertEquals("111111", b.completed!!.number)
        assertEquals(TimeSource.SCREENSHOT, b.completed!!.endAt.let { b.completed!!.timeSource })

        // обратный порядок
        s = b.state
        val c = s.ingest(1, det("222222", 15), at(8), id)
        assertNull(c.completed); assertEquals(1, c.state.loose.size)
        val d = c.state.ingest(1, cost(500_00, 400_00), at(8, 1), id)
        assertEquals("222222", d.completed!!.number)
        assertTrue(d.state.loose.isEmpty())
        assertEquals(2, d.state.orders.size)
    }

    @Test fun repeatsDoNotDuplicateAndStrayDetailsAreNotGlued() {
        var s = State(shifts = listOf(shift(at(6))))
        s = s.ingest(1, cost(1000_00, 700_00), at(7), id).state
        s = s.ingest(1, cost(1000_00, 700_00), at(7) + 5_000, id).state      // повторный скриншот стоимости
        s = s.ingest(1, det("111111", 20), at(7, 1), id).state
        s = s.ingest(1, det("111111", 20), at(9), id).state                  // тот же номер спустя два часа
        assertEquals(1, s.orders.size)

        s = s.ingest(1, cost(600_00, 500_00), at(8), id).state               // второй скриншот так и не пришёл
        val late = s.ingest(1, det("333333", 10), at(8, 30), id)             // детали через полчаса — не от этого заказа
        assertNull(late.completed)
        assertEquals(1, late.state.loose.size)
        assertFalse(late.state.orders.last().hasDetails)                     // «Ожидает данных», без нулевого пробега
        assertNull(late.state.orders.last().meters)
    }

    @Test fun reshootingAKnownOrderDoesNotDoubleTheMoney() {
        val known = Order(1, 1, 1523_00, 443_40, 15_23, 60_92, 1003_45, number = "890163", durationSec = 2346, meters = 28_000, endAt = at(7, 14), shotAt = at(7, 14))
        val s0 = State(shifts = listOf(shift(at(6))), orders = listOf(known))
        val c = Parsed(Cost(1523_00, 443_40, 15_23, 60_92, 1003_45, true), null)
        val d = Parsed(null, Details("890163", "Комфорт", 28_000, 2346))
        // спустя два часа водитель снова снял тот же заказ: сначала стоимость, потом детали
        val a = s0.ingest(1, c, at(9), id).state.ingest(1, d, at(9) + 5_000, id)
        assertEquals(1, a.state.orders.size); assertNull(a.completed)
        // и в обратном порядке
        val b = s0.ingest(1, d, at(9), id).state.ingest(1, c, at(9) + 5_000, id)
        assertEquals(1, b.state.orders.size)
        assertEquals(1003_45, b.state.stats(b.state.shifts[0], at(10)).income)
        // прежние суммы не сходились — новый проверенный скриншот их заменяет
        val bad = s0.copy(orders = listOf(known.copy(payout = 528_26, checked = false)))
        val fixed = bad.ingest(1, c, at(9), id).state.ingest(1, d, at(9) + 5_000, id).state
        assertEquals(1, fixed.orders.size); assertEquals(1003_45, fixed.orders[0].payout); assertTrue(fixed.orders[0].checked)
    }

    /** Смена 04.12: начата кнопкой в 12:38, за пять минут загружено девять старых заказов. */
    @Test fun nineOldOrdersInFiveMinutes() {
        var s = State(shifts = listOf(shift(at(12, 38), plannedEnd = at(16))))
        val durs = listOf(37, 38, 21, 29, 29, 6, 39, 19, 33)                 // 4 ч 11 мин
        val pays = listOf(1182, 847, 848, 779, 948, 283, 1004, 564, 834)     // 7 289 ₽
        var reports = 0
        durs.forEachIndexed { i, d ->
            s = s.ingest(1, cost(pays[i] * 100L + 300_00, pays[i] * 100L), at(12, 38) + i * 30_000L, id).state
            val r = s.ingest(1, det("90000$i", d, 17), at(12, 38) + i * 30_000L + 10_000, id)
            s = r.state
            if (r.completed?.endAt != null) reports++
        }
        assertEquals(9, s.orders.size)
        assertTrue(s.orders.all { it.endAt == null && it.timeSource == TimeSource.UNKNOWN })   // время загрузки — не время заказа
        assertEquals(0, reports)                                              // никаких девяти «живых» отчётов
        val wrong = s.stats(s.shifts[0], at(12, 43))
        assertTrue(wrong.timeSuspect); assertNull(wrong.perHour)              // никаких 80 000 ₽/ч
        assertNull(s.forecast(s.shifts[0], at(12, 43)))                       // и прогнозов в миллион

        // Водитель исправляет начало смены на 06:17 — заказы на месте, расчёт сходится с эталоном ТЗ.
        s = s.copy(shifts = listOf(s.shifts[0].copy(start = at(6, 17))))
        val st = s.stats(s.shifts[0], at(12, 43))
        assertEquals(9, st.orders)
        assertEquals(6 * 3600L + 26 * 60, st.elapsedSec)
        assertEquals(7_289_00, st.income)
        assertEquals(1_133_00.0, st.perHour!!.toDouble(), 100.0)
        assertEquals(2 * 3600L + 15 * 60, st.outsideSec)
        assertEquals(65.0, st.loadPct!!, 0.1)
        assertEquals(4_789_00, st.net)
        assertTrue(st.preliminary)
        val fc = s.forecast(s.shifts[0], at(12, 43))!!
        assertEquals(6_211_00, fc.leftToGoal)
        assertEquals(8_510_00.0, fc.netAtEnd.toDouble(), 200.0)
        assertEquals(77.4, fc.goalPct, 0.1)
        assertEquals(1_892_00.0, fc.needPerHour!!.toDouble(), 100.0)
        assertEquals(43.5, st.net * 100.0 / 11_000_00, 0.05)
    }

    @Test fun perKmFromSpecExample() {
        val s = State(shifts = listOf(shift(at(6, 17))), orders = listOf(Order(1, 1, 11_023_00, 0, 0, 0, 7_289_00, meters = 156_000, durationSec = 15060)))
        assertEquals(46_72L, s.stats(s.shifts[0], at(12, 43)).perKm)
        assertEquals("1 003,45 ₽", rubK(1_003_45)); assertEquals("29,11%", pct(443_40 * 100.0 / 1523_00)); assertEquals("1%", pct(1.0))
    }

    @Test fun liveOrderKeepsScreenshotTimeAndGapIsSplitIntoRideAndOutside() {
        var s = State(shifts = listOf(shift(at(10))))
        s = s.ingest(1, cost(900_00, 600_00), at(10, 30), id).state
        s = s.ingest(1, det("111111", 20), at(10, 31), id).state
        val o = s.orders[0]
        assertEquals(at(10, 30), o.endAt); assertEquals(at(10, 10), o.startAt)
        val st = s.stats(s.shifts[0], at(11))
        assertEquals(20 * 60L, st.rideSec); assertEquals(40 * 60L, st.outsideSec)
        assertEquals(600_00L, st.perHour)                                     // час смены, а не час поездки
        assertEquals(1800_00L, st.perRideHour)                                // 600 ₽ за 20 минут ≠ 1 800 ₽ в час работы
    }

    // ---------- Деньги, расходы, перерывы ----------

    @Test fun expensesBreaksAndActualFuel() {
        val sh = shift(at(8), bought = true).copy(breaks = listOf(Break(at(10), at(10, 30))), odoStart = 1000, odoEnd = 1100)
        var s = State(shifts = listOf(sh), orders = listOf(Order(1, 1, 2000_00, 100_00, 90_00, 80_00, 1730_00, tips = 50_00, meters = 60_000, durationSec = 3600, endAt = at(9, 30))))
        var st = s.stats(sh, at(12))
        assertEquals(1780_00, st.income)                                     // выплата + чаевые
        assertEquals(1780_00 - 2500_00 - 3200_00, st.net); assertTrue(st.preliminary)
        assertEquals(30 * 60L, st.breakSec)
        assertEquals(1780_00 * 3600 / (3.5 * 3600).toLong(), st.perHourNoBreaks)
        assertEquals(100, st.odoKm); assertEquals(40, st.idleKm); assertEquals(60.0, st.paidKmPct!!, 0.01)
        assertEquals(5.0, st.servicePct!!, 0.001); assertEquals(4.5, st.parkPct!!, 0.001); assertEquals(13.5, st.totalPct!!, 0.001)

        s = s.copy(entries = listOf(Entry(2, 1, FUEL, 3100_00, false, at(11)), Entry(3, 1, "Мойка", 400_00, false, at(11)), Entry(4, 1, "Компенсация за отмену", 219_00, true, at(11))))
        st = s.stats(sh.copy(end = at(12)), at(12))
        assertEquals(1, st.orders)                                           // компенсация — не поездка
        assertEquals(1780_00 + 219_00 - 3100_00 - 400_00 - 3200_00, st.net)  // фактическое топливо заменило плановое
        assertFalse(st.preliminary)
    }

    @Test fun weightedCommissionAndModePerOrder() {
        val st = Settings()
        val a = Order(1, 1, 1000_00, 270_00, 10_00, 40_00, 680_00)           // обычная комиссия: парк 1%
        val b = Order(2, 1, 3000_00, 180_00, 135_00, 120_00, 2565_00)        // купленная смена: парк 4,5%
        assertFalse(a.boughtMode(st)); assertTrue(b.boughtMode(st))
        val s = State(shifts = listOf(shift(at(6))), orders = listOf(a, b))
        assertEquals(11.25, s.stats(s.shifts[0], at(9)).servicePct!!, 0.001) // (270+180)/4000, а не среднее 27% и 6%
    }

    @Test fun boughtVersusCommissionIsEstimatedFromHistory() {
        val hist = (0 until 12).map { Order(100L + it, 9, 1000_00, 280_00, 10_00, 40_00, 670_00) } +      // обычный режим: 28% + 1%
            (0 until 12).map { Order(200L + it, 9, 1000_00, 60_00, 45_00, 40_00, 855_00) }                // купленная: 6% + 4,5%
        val cur = (0 until 20).map { Order(300L + it, 1, 1000_00, 60_00, 45_00, 40_00, 855_00) } +
            Order(400, 1, 1000_00, 280_00, 10_00, 40_00, 670_00)             // оплаченный период закончился — в сравнение не идёт
        val s = State(shifts = listOf(shift(at(6), bought = true)), orders = hist + cur)
        val mc = s.modeCompare(s.shifts[0])!!
        assertEquals(20 * 105_00L + 3200_00, mc.actual)
        assertEquals(20 * 290_00L, mc.alt)
        assertEquals(500_00, mc.saved)
        assertEquals(3200_00 * 100 / 18.5, mc.breakEvenGross!!.toDouble(), 100.0)      // ≈17 300 ₽ выручки
    }

    // ---------- Норма, сравнение, время суток ----------

    private fun history(): State {
        // Три прошлые смены по 10 часов: по заказу на 1 000 ₽ в конце каждого часа.
        val shifts = (1..3).map { d -> shift(at(8) - d * DAY, end = at(18) - d * DAY, sid = 10L + d) }
        val orders = shifts.flatMap { sh -> (1..10).map { h -> Order(sh.id * 100 + h, sh.id, 1500_00, 0, 0, 0, 1000_00, durationSec = 1800, meters = 10_000, endAt = sh.start + h * HOUR, timeSource = TimeSource.REPORT) } }
        return State(shifts = shifts, orders = orders)
    }

    @Test fun historicalNormAndSameElapsedComparison() {
        var s = history()
        val cur = shift(at(8), sid = 1)
        assertEquals(7_500_00L to 3, s.histNorm(cur))                        // (10 000 − 2 500) по трём сменам
        s = s.copy(shifts = s.shifts + cur, orders = s.orders + (1..5).map { Order(it.toLong(), 1, 1500_00, 0, 0, 0, 1200_00, durationSec = 1800, endAt = at(8) + it * HOUR) })
        assertEquals(7_500_00L to 3, s.histNorm(cur))                        // текущая смена в норму не входит
        val c = s.compare(cur, at(13))!!                                     // первые 5 часов против первых 5 часов
        assertEquals(3, c.n); assertEquals(5_000_00, c.avgIncome); assertEquals(6_000_00, c.income)
        assertEquals(1_000_00, c.diff); assertEquals(20.0, c.pct!!, 0.001)
        assertTrue(s.comment(cur, at(13), null).startsWith("🟢"))
        assertNull(s.compare(cur.copy(start = at(8)), at(8, 10)))            // слишком рано для сравнения
        val fc = s.forecast(cur, at(13))!!
        assertEquals(3, fc.scenarioN)                                        // по трём сменам сценарии не строятся
        assertNull(fc.pessNet)
    }

    @Test fun shiftOverMidnightIsOneShiftAndBucketsSplitPaidMinutes() {
        val sh = shift(at(21, 30), end = at(33, 30))                         // 21:30 → 09:30 следующего дня
        val o = Order(1, 1, 2000_00, 0, 0, 0, 1500_00, durationSec = 3600, endAt = at(24, 20))   // поездка 23:20–00:20
        val s = State(shifts = listOf(sh), orders = listOf(o))
        assertEquals(12 * 3600L, s.stats(sh, at(40)).elapsedSec)
        val b = s.buckets(null, at(40))
        assertEquals(40 * 60L, b[7].rideSec); assertEquals(20 * 60L, b[0].rideSec)   // минуты поделены между 21–00 и 00–03
        assertEquals(1500_00, b[0].income); assertEquals(0, b[7].income)              // деньги — по времени завершения
        assertEquals(150 * 60L, b[7].workedSec); assertEquals(0, b[4].workedSec)
        assertNull(b[4].perHour)                                             // не работал — не «нулевая доходность»
        assertEquals(1, dayType(sh.start)); assertTrue(sh.isNight(Settings())); assertFalse(shift(at(8)).isNight(Settings()))
    }

    @Test fun shiftWithUntimedOrdersIsLeftOutOfBuckets() {
        val a = shift(at(8), end = at(20), sid = 1)
        val b = shift(at(32), end = at(44), sid = 2)
        val s = State(shifts = listOf(a, b), orders = listOf(
            Order(1, 1, 2000_00, 0, 0, 0, 1500_00, durationSec = 1800, endAt = at(9)),
            Order(2, 2, 2000_00, 0, 0, 0, 1500_00, durationSec = 1800, endAt = at(33)),
            Order(3, 2, 2000_00, 0, 0, 0, 1500_00, durationSec = 1800),              // загружен задним числом
        ))
        val bk = s.buckets(null, at(50))
        assertEquals(12 * 3600L, bk.sumOf { it.workedSec })                  // часы только первой смены
        assertEquals(1500_00L, bk.sumOf { it.income })
        assertEquals(1 to 1, s.untimed(null))
        assertTrue(s.hasUntimed(b)); assertFalse(s.hasUntimed(a))
    }

    @Test fun gapsSkipBreaksAndLengthStatsCountWaitAfterOrder() {
        // Смена с 8:00, перерыв 9:00–9:20. Заказы: 8:10–8:30 (2 км), 9:40–10:40 (40 км), 11:00–11:20 (5 км).
        val sh = shift(at(8), end = at(12)).copy(breaks = listOf(Break(at(9), at(9, 20))))
        val s = State(shifts = listOf(sh), orders = listOf(
            Order(1, 1, 500_00, 0, 0, 0, 400_00, durationSec = 20 * 60, meters = 2_000, endAt = at(8, 30)),
            Order(2, 1, 3000_00, 0, 0, 0, 2400_00, durationSec = 60 * 60, meters = 40_000, endAt = at(10, 40)),
            Order(3, 1, 800_00, 0, 0, 0, 600_00, durationSec = 20 * 60, meters = 5_000, endAt = at(11, 20)),
        ))
        val g = s.gaps()
        assertEquals(10 * 60L, g.before[1L])                                 // от начала смены
        assertEquals(50 * 60L, g.before[2L])                                 // 70 минут минус 20 минут перерыва
        assertEquals(50 * 60L, g.after[1L]); assertEquals(20 * 60L, g.after[2L])
        assertNull(g.after[3L])                                              // последний заказ: ожидание после неизвестно
        val l = s.lengthStats(s.orders, g)
        assertEquals(listOf("До 3 км", "3–7 км", "От 30 км"), l.map { it.name })
        val long = l.last()
        assertEquals(60_00L, long.perKm)                                     // 2 400 ₽ / 40 км
        assertEquals(2400_00L, long.perRideHour)
        assertEquals(1800_00L, long.perHourWithWait)                         // 2 400 ₽ за 60 минут поездки + 20 ожидания
        assertEquals(20 * 60L, long.avgAfterSec)
        val v = s.orderView(s.orders[1], g, s.orders)
        assertEquals(130909L, v.perHourWithGap)                              // 2 400 ₽ за 60 минут поездки + 50 ожидания
        assertNull(v.comment)                                                // для сравнения меньше 10 заказов — без выводов
    }

    @Test fun buyCalculatorAndWeekHeatmap() {
        val r = buyCalc(15_000_00, 30.0, 10.0, 3_200_00)
        assertEquals(4_500_00L, r.normalCost); assertEquals(4_700_00L, r.boughtCost)
        assertEquals(-200_00L, r.gain)                                       // при 15 000 ₽ покупка ещё не окупается
        assertEquals(16_000_00L, r.breakEven)                                // 3 200 ₽ / (30% − 10%)
        assertNull(buyCalc(15_000_00, 10.0, 12.0, 3_200_00).breakEven)       // при покупке ставка выше — не окупается никогда

        // day0 — пятница. Смена 8:00–20:00, заказ закончился в 9:00.
        val s = State(shifts = listOf(shift(at(8), end = at(20))), orders = listOf(Order(1, 1, 2000_00, 0, 0, 0, 1500_00, durationSec = 1800, endAt = at(9))))
        val h = s.heat(at(30))
        assertEquals(56, h.size)
        assertEquals(1500_00L, h[4 * 8 + 3].income)                          // пятница, 09–12
        assertEquals(3600L, h[4 * 8 + 2].workedSec)                          // пятница, 06–09: с 8:00
        assertEquals(12 * 3600L, h.sumOf { it.workedSec })
        assertNull(h[0].perHour)                                             // понедельник ночью не работал

        val ai = s.copy(orders = s.orders.map { it.copy(number = "873879", tariff = "Комфорт+") }).aiExport(at(30))
        assertTrue(ai.contains("## Заказы"))
        assertTrue(ai.lines().any { it.startsWith("1;873879;2026-12-04 09:00:00;неизвестно;Комфорт+;;2000.00;0.00;0.00;0.00;1500.00;0.00;30.0;;30.0;да") })
    }

    @Test fun rankAmongFinishedShifts() {
        val a = shift(at(8), end = at(20), sid = 1)                          // 12 часов
        val b = shift(at(32), end = at(38), sid = 2)                         // 6 часов
        val s = State(shifts = listOf(a, b), orders = listOf(
            Order(1, 1, 10_000_00, 0, 0, 0, 9_000_00, endAt = at(19)),
            Order(2, 2, 6_000_00, 0, 0, 0, 5_000_00, endAt = at(37)),
        ))
        assertEquals(Rank(1, 2, 2), s.rank(a))                               // больше всего чистыми, но медленнее
        assertEquals(Rank(2, 1, 2), s.rank(b))
        assertNull(State(shifts = listOf(a), orders = s.orders).rank(a))     // одна смена — сравнивать не с чем
    }

    @Test fun textGraphicsForTelegram() {
        assertEquals("▰▰▰▰▰▰▰▱▱▱", bar(0.705))
        assertEquals("▰▰▰▰▰▰▰▰▰▰", bar(1.4))                                  // больше цели — полная шкала
        assertEquals("▱▱▱▱▱▱▱▱▱▱", bar(-0.2))                                 // убыток — пустая
        assertEquals("▁▄·█ ", spark(listOf(100L, 500L, 0L, 1000L, null)))
        val sh = shift(at(8), end = at(11))
        val s = State(shifts = listOf(sh), orders = listOf(
            Order(1, 1, 1000_00, 0, 0, 0, 800_00, endAt = at(8, 40)),
            Order(2, 1, 1000_00, 0, 0, 0, 700_00, endAt = at(10, 10)),
            Order(3, 1, 1000_00, 0, 0, 0, 600_00, endAt = at(10, 50)),
        ))
        assertEquals(listOf(800_00L, 0L, 1300_00L), s.hourly(sh, at(12)))   // 8–9, 9–10 (пусто), 10–11
    }

    @Test fun weekSummary() {
        val mon = at(-4 * 24)                                                // day0 — пятница, понедельник той же недели — 30.11
        assertEquals(mon, weekStart(at(13)))
        assertEquals(mon, weekStart(mon))
        assertEquals(mon, weekStart(at(2 * 24 + 23)))                        // воскресенье 23:00 — ещё эта неделя
        assertEquals(mon + 7 * DAY, weekStart(at(3 * 24)))                   // понедельник 00:00 — уже следующая
        val a = shift(at(8), end = at(20), sid = 1)                          // пятница
        val b = shift(at(-7 * 24 + 8), end = at(-7 * 24 + 20), sid = 2)      // пятница прошлой недели
        val s = State(shifts = listOf(a, b), orders = listOf(
            Order(1, 1, 20_000_00, 0, 0, 0, 15_000_00, endAt = at(19)),
            Order(2, 2, 10_000_00, 0, 0, 0, 8_000_00, endAt = at(-7 * 24 + 19)),
        ))
        val w = s.week(mon)
        assertEquals(listOf(a), w.shifts)
        assertEquals(12_500_00L, w.net)                                      // 15 000 − плановое топливо 2 500
        assertEquals(1, w.goalsHit)
        assertEquals(listOf(null, null, null, null, 12_500_00L, null, null), w.byDay)
        assertEquals(5_500_00L, s.week(mon - 7 * DAY).net)
        assertTrue(s.weekReport(mon).contains("к прошлой"))
    }

    // ---------- Автопилот: узнавание экранов Яндекс Про (2000×1200) ----------

    private fun l(text: String, cx: Int, cy: Int) = OcrLine(text, cx - 60, cy - 15, cx + 60, cy + 15)

    @Test fun autopilotRecognizesYandexProScreens() {
        assertEquals("заказов", norm("3aka3oB"))
        assertEquals("завершен", norm("3aBepwëH"))
        // Главный экран: подписи нижней панели латинскими двойниками.
        val main = listOf(l("Bыйти на линию", 500, 900), l("3aka3ы", 200, 1077), l("Npeg3aka3ы", 600, 1077), l("Деньги", 1000, 1077), l("Чaты", 1400, 1077), l("Npoфиль", 1800, 1077))
        val nav = navBar(main, 2000, 1200)!!
        assertEquals(1800, nav.last().cx); assertEquals(200, nav.first().cx)
        assertNull(navBar(listOf(l("Завершить", 500, 1000), l("Позвонить", 900, 1000)), 2000, 1200))   // идёт заказ — панели нет
        // Профиль: «История заказов», но не «Предзаказы» внизу.
        val profile = listOf(l("Фотоконтроль", 250, 218), l("McTopuя 3aka3oB", 270, 376), l("Яндекс Гараж", 250, 521), l("Npeg3aka3ы", 600, 1077))
        assertEquals(376, historyItem(profile, 1200)!!.cy)
        // Искажённая надпись узнаётся по похожести, нечитаемая — по соседу сверху («Фотоконтроль»).
        assertEquals(376, historyItem(listOf(l("OoTokoHTpoль", 250, 218), l("McTopnя 3akasob", 270, 376)), 1200)!!.cy)
        assertEquals(376, historyItem(listOf(l("OoTokoHTpoль", 250, 218), l("~~~", 260, 376), l("ЯHgekc Гapaж", 255, 521)), 1200)!!.cy)
        // Видны пункты ниже «Истории» — проскочили, листать назад; видны пункты выше — вперёд.
        assertEquals(-1, historyDirection(listOf(l("Яндекс Заправки", 280, 400), l("Промокоды", 230, 700)), 1200))
        assertEquals(1, historyDirection(listOf(l("Диагностика", 240, 300)), 1200))
        // История: верхний «Отменён» пропускается, берётся верхний «Завершён».
        val hist = listOf(l("14:41", 165, 365), l("3aBepwëH", 1840, 382), l("13:57", 165, 492), l("3aBepweH", 1840, 509), l("OTMeHëH", 1850, 255))
        assertTrue(looksLikeHistory(hist, 2000))
        assertEquals(382, firstCompleted(hist, 2000, 1200)!!.cy)
        // «Завершён» не узнан: верхняя строка со временем, кроме отменённой.
        val blurred = listOf(l("11:49", 165, 300), l("OTMeHëH", 1850, 310), l("14:41", 165, 365), l("?a?ep???", 1840, 382), l("13:57", 165, 492))
        assertEquals(365, firstCompleted(blurred, 2000, 1200)!!.cy)
        // Карточка: время из строки с датой, не часы статус-бара и не длительность.
        assertEquals("14:41", cardTime(listOf(l("22:36", 50, 24), l("4 gekaбpя · 14:41 · KoMфopT+", 250, 582))))
        assertNull(cardTime(listOf(l("22:36", 50, 24), l("Длительность поездки 39:49", 250, 830))))
    }

    @Test fun autopilotReadsExpandedOrderCard() {
        assertEquals(listOf(162900L), moneyIn("1 629 ₽"))
        assertEquals(listOf(41365L), moneyIn("-413,65 P v"))
        assertEquals(listOf(113390L), moneyIn("1 133,9 ₽"))
        assertEquals(listOf(21.42, 25.42), percentsIn("3a 3akа3 · 21,42% oт 1 629 ₽; c HДC · KoMиccия cнижeнa c 25,42%"))
        // Свёрнутые блоки: стрелка «v» после суммы; строка со стрелкой «>» (переход) не трогается.
        val collapsed = listOf(l("Ha4иcлeния пo 3aka3y", 300, 820), l("1 133,9 ₽ >", 860, 820), l("Onлaтa oт naccaжиpa", 300, 1090), l("1 629 ₽ v", 860, 1090))
        assertEquals(listOf(1090), collapsedRows(collapsed, 2000, 1200).map { it.cy })
        // Раскрытая карточка 893019 по частям, как её видит OCR.
        val screen1 = listOf(l("Заказ", 120, 530), l("1 629 ₽", 870, 530), l("Цена", 110, 605), l("1 289 ₽", 880, 605), l("Noвышeнный cnpoc", 200, 678), l("340 ₽", 890, 678),
            l("KoMиccия и ycлyги cepвиca", 360, 802), l("-413,65 ₽", 845, 802), l("-348,98 ₽", 850, 928),
            l("3a 3akа3 · 21,42% oт 1 629 ₽; c HДC · KoMиccия", 370, 985), l("cнижeнa c 25,42% блaгoдapя ypoвню", 400, 1019), l("-348,98 ₽", 865, 1015))
        val screen2 = listOf(l("-64,67 ₽", 860, 292), l("Peжим дoxoдa · 3,97% oт 1 629 ₽; c HДC", 330, 366), l("-64,67 ₽", 873, 366),
            l("-16,29 ₽", 855, 490), l("1% oт cтoимocти 3aka3a", 620, 618), l("-16,29 ₽", 876, 618), l("-65,16 ₽", 855, 742))
        val screen3 = listOf(l("-286,05 ₽", 866, 571), l("-62,93 ₽", 873, 643), l("Бaллы npиopитeтa", 200, 997), l("+1", 940, 997))
        val scan = scanCard(screen1, 1200) + scanCard(screen2, 1200) + scanCard(screen3, 1200)
        assertEquals(340_00L, scan.surge)
        assertEquals(1, scan.priority)
        val x = cardExtra(1629_00, 413_65, 16_29, scan)
        assertEquals(21.42, x.commissionPct!!, 0.001)
        assertEquals(25.42, x.commissionBasePct!!, 0.001)
        assertEquals(348_98L, x.commission)
        assertEquals(64_67L, x.modeFee)
        assertEquals(62_93L, x.vat)
        val o = Order(1, 1, 1629_00, 413_65, 16_29, 65_16, 1133_90, commissionPct = x.commissionPct, commissionBasePct = x.commissionBasePct)
        assertEquals(65_16L, o.loyaltySaving)                                // 4% от 1 629 ₽ — столько сэкономил уровень
    }

    @Test fun autopilotReadsCardByTemplate() {
        // Столбец сумм: только строки «сумма ₽» справа, суммы внутри подписей не берутся.
        val col = amountColumn(listOf(l("Oплaтa oт naccaжиpa", 300, 80), l("1 629 ₽ ^", 880, 80), l("Peжим дoxoдa · 3,97% oт 1 629 ₽; c HДC", 330, 175),
            l("-64,67 ₽", 873, 175), l("-413,65 P ˄", 860, 280)), 2000)
        assertEquals(listOf(1629_00L, 64_67L, 413_65L), col)
        // Снимки при прокрутке: сначала остаток свёрнутого вида (Начисления, свёрнутые «Оплата» и «Комиссия»), потом раскрытые.
        val pre = listOf(1133_90L, 1629_00, 413_65)
        val a = listOf(1629_00L, 1629_00, 1289_00, 340_00, 413_65, 348_98, 348_98)
        val b = listOf(348_98L, 348_98, 64_67, 64_67, 16_29, 16_29, 65_16)
        val c = listOf(16_29L, 65_16, 65_16, 1133_90, 1629_00, 16_29, 64_67, 286_05, 62_93, 65_16)
        val seq = stitch(stitch(stitch(pre, a), b), c)
        assertEquals(listOf(16_29L, 16_29, 65_16, 65_16, 1133_90), seq.subList(12, 17))     // склейка без дублей на стыках
        val x = cardBreakdown(seq, Cost(1629_00, 413_65, 16_29, 65_16, 1133_90, true))!!
        assertEquals(340_00L, x.surge)
        assertEquals(348_98L, x.commission)
        assertEquals(21.42, x.commissionPct!!, 0.001)
        assertEquals(64_67L, x.modeFee)
        assertEquals(62_93L, x.vat)
        // Блок оплаты без строк «Цена» и «Спрос» (не попали на снимок) — спрос неизвестен, а не ноль.
        assertNull(cardBreakdown(listOf(1629_00L, 413_65, 348_98, 64_67, 16_29, 65_16, 1133_90, 286_05, 62_93), Cost(1629_00, 413_65, 16_29, 65_16, 1133_90, true))?.surge)
        // Сумма, склеенная OCR с подписью («Цена 1 289 ₽»), тоже попадает в столбец; описание с суммой внутри — нет.
        assertEquals(listOf(1289_00L, 340_00L), amountColumn(listOf(l("Цeнa                      1 289 ₽", 720, 605), l("Noвышeнный cnpoc       340 ₽", 720, 678),
            l("3a 3akа3 · 21,42% oт 1 629 ₽; c HДC", 400, 985)), 2000))
        // Способ оплаты по похожести.
        assertEquals("Безналичные", paymentIn(listOf(l("Onлaтa", 100, 900), l("Beзнaличныe", 860, 900))))
        assertEquals("Наличные", paymentIn(listOf(l("Hаличныe", 880, 900))))
        // Свёрнутый расчёт по порядку строк; «Итого» больше расчётного — разница это чаевые.
        val folded = listOf(l("Oплaтa oт naccaжиpa", 300, 560), l("1 629 ₽ v", 880, 560), l("KoMиccия и ycлyги", 330, 686), l("-413,65 ₽ v", 860, 686),
            l("KoMиccия napka", 250, 812), l("-16,29 ₽ v", 870, 812), l("Дpyгиe yдepжaния", 260, 938), l("-65,16 ₽ v", 870, 938))
        assertNull(collapsedCost(folded, 2000, 1200))                         // «Итого» ещё не видно
        val (plain, noTips) = collapsedCost(folded + l("1 133,9 ₽ v", 880, 1064), 2000, 1200)!!
        assertEquals(1133_90L, plain.total); assertEquals(0L, noTips)
        val (withTips, tips) = collapsedCost(folded + l("1 233,9 ₽ v", 880, 1064), 2000, 1200)!!
        assertEquals(1133_90L, withTips.total); assertEquals(100_00L, tips)  // 100 ₽ чаевых
        assertNull(collapsedCost(folded + l("300 ₽ v", 880, 1064), 2000, 1200))   // последняя видна не «Итого» — ждём
        // Баллы лояльности со стрелкой-переходом.
        assertEquals(37, scanCard(listOf(l("Бaллы лoяльнocти", 250, 690), l("+37 >", 900, 690)), 1200).loyalty)
        // Без спроса: «Цена» равна оплате.
        val calm = listOf(900_00L, 900_00, 900_00, 250_00, 200_00, 200_00, 50_00, 50_00, 9_00, 9_00, 36_00, 36_00, 605_00, 900_00, 9_00, 50_00, 164_00, 36_00, 36_00)
        assertEquals(0L, cardBreakdown(calm, Cost(900_00, 250_00, 9_00, 36_00, 605_00, true))!!.surge)
    }

    @Test fun autopilotReadsTripStages() {
        // Раскрытая «Длительность поездки» заказа 893019.
        val left = listOf(l("Длительность поездки", 220, 112), l("39:49 ^", 880, 112),
            l("Coздaн", 100, 175), l("14:31:38", 870, 175), l("Bыexaл · +00:09", 150, 211), l("14:31:47", 870, 211),
            l("Ha мecтe · +10:03", 160, 247), l("14:41:51", 870, 247), l("B пyти · +00:15", 150, 283), l("14:42:06", 870, 283),
            l("Bыпoлнeнo · +39:49", 170, 319), l("15:21:55", 870, 319), l("Oжидaeмoe вpeмя пoдaчи", 230, 355), l("14:41:05", 870, 355))
        val t = timeline(left, 2000)!!
        val e = t.epochs(at(15, 30))
        assertEquals(at(15, 21) + 55_000, e["done"])
        assertEquals(at(14, 31) + 38_000, e["created"])
        assertEquals(at(14, 41) + 5_000, e["eta"])
        val o = Order(1, 1, 1629_00, 413_65, 16_29, 65_16, 1133_90, createdAt = e["created"], arrivedAt = e["arrived"], pickedAt = e["picked"], etaAt = e["eta"])
        assertEquals(613L, o.pickupSec)                                      // подача 10:13
        assertEquals(15L, o.waitSec)
        assertEquals(46L, o.lateSec)                                         // на месте на 46 с позже ожидаемого
        assertNull(timeline(left.take(6), 2000))                             // меньше пяти этапов — не таблица этапов
        // Через полночь: создан 23:55, выполнен 00:40 следующего дня.
        val night = Timeline(23 * 3600 + 55 * 60, 23 * 3600 + 56 * 60, 3600 * 0 + 5 * 60, 7 * 60, 40 * 60, null).epochs(at(25))
        assertEquals(at(23, 55), night["created"]); assertEquals(at(24, 40), night["done"])
        // Без заказа между двумя заказами смены — от «Выполнено» до «Создан».
        val a = Order(1, 1, 0, 0, 0, 0, 0, endAt = at(10), timeSource = TimeSource.CARD, createdAt = at(9, 30))
        val b = Order(2, 1, 0, 0, 0, 0, 0, endAt = at(11), timeSource = TimeSource.CARD, createdAt = at(10, 12))
        assertEquals(listOf(12 * 60L), idleGaps(listOf(b, a)))
    }

    // ---------- Отчёт парка и перенос старых данных ----------

    private val head = "ID;Статус;Код заказа;Водитель;Водитель;Автомобиль;Автомобиль;Дата подачи;Дата завершения;Причина отмены;Адрес;Категория;Пробег, км;Стоимость в Яндекс Про;Наличные;Безналичная оплата;Платежи на счёт партнёра;Корпоративная оплата;Чаевые;Компенсация промоакций;Бонусы;Прочие начисления от сервиса;Комиссия сервиса;Прочие платежи;Налоги и сборы;Платежи сервиса в счёт заказа;Комиссия парка"
    private fun row(status: String, no: String, from: String, to: String, fare: String, service: String, tax: String, park: String, tips: String = "") =
        "x;$status;$no;d;Имя;c;Авто;$from;$to;;А -> Б;Комфорт;50395,0000;$fare;;$fare;;;$tips;;;;$service;;$tax;;$park"

    @Test fun parkReportFixesTimesAddsHistoryAndRecalculatesNorm() {
        // Заказ 873879 уже записан по скриншоту задним числом: время неизвестно.
        var s = State(shifts = listOf(shift(at(-24), end = at(-10), sid = 5)), orders = listOf(Order(1, 5, 1824_00, 463_17, 18_24, 74_66, 1267_94, number = "873879")))
        val csv = "﻿" + listOf(
            head,
            row("Выполнен", "873879", "03.12.2026 03:12:01", "03.12.2026 03:55:02", "1824,00", "-463,17", "-74,66", "-18,24", tips = "60,00"),
            row("Отменён", "873861", "03.12.2026 03:03:48", "03.12.2026 02:59:34", "", "", "", ""),
            row("Отменён", "873800", "03.12.2026 02:10:00", "03.12.2026 02:12:00", "219,00", "-11,04", "-13,14", "-9,86"),       // оплаченная отмена
            row("Выполнен", "800001", "10.10.2026 21:31:18", "10.10.2026 21:50:00", "1476,00", "", "", ""),                    // без удержаний
            row("Выполнен", "851579", "01.12.2026 02:07:00", "01.12.2026 02:27:27", "968,00", "-59,44", "-38,72", "-43,56"),
            row("Выполнен", "851600", "01.12.2026 06:00:00", "01.12.2026 09:30:27", "1000,00", "-60,00", "-40,00", "-45,00"),
        ).joinToString("\r\n")
        val r = s.importReport(csv, id)
        s = r.state
        assertEquals(1, r.updated); assertEquals(2, r.added); assertEquals(1, r.newShifts); assertEquals(1, r.compensations); assertEquals(1, r.skipped)
        val fixed = s.orders.first { it.number == "873879" }
        assertEquals(TimeSource.REPORT, fixed.timeSource); assertEquals(43 * 60 + 1, fixed.durationSec); assertEquals(60_00L, fixed.tips)
        assertEquals("03:55", clock(fixed.endAt!!)); assertEquals(50395, fixed.meters)
        val imported = s.shifts.first { it.imported }
        assertTrue(imported.bought); assertNull(imported.number); assertEquals(2, s.ordersOf(imported).size)
        assertEquals(184_96, s.entries.single().amount)                       // 219 − 11,04 − 13,14 − 9,86
        assertEquals(r.state, s.importReport(csv, id).state)                  // повторная загрузка ничего не меняет
        assertEquals(7 * HOUR + 23 * min + 27_000, imported.end!! - imported.start)
        assertEquals(2, s.histNorm(shift(at(6)))!!.second)                    // импортированная смена от 6 часов вошла в норму вместе с прежней
    }

    @Test fun legacyDataIsMigratedWithoutLosingOrders() {
        val old = listOf(LegacyShift(at(12, 38), null, false, (0 until 9).map {
            LegacyOrder(at(12, 38) + it * 30_000L, 1200.0, 300.0, 12.0, 48.0, 840.0, true, "88000$it", "Комфорт+", 17.0, 28 * 60)
        }))
        val s = State().migrateLegacy(old, id)
        assertEquals(1, s.shifts[0].number)                                   // эксперимент — с 04.12.2026
        assertEquals(9, s.orders.size); assertEquals(840_00, s.orders[0].payout); assertEquals(17_000, s.orders[0].meters)
        assertTrue(s.orders.all { it.endAt == null })                         // загружены пачкой — времени заказа нет
    }

    // ---------- Сообщения ----------

    @Test fun orderReportHasAllSectionsInOneMessage() {
        var s = history().let { it.copy(shifts = it.shifts + shift(at(6, 17), plannedEnd = at(16)).copy(number = 5, car = "DongFeng", histNorm = 7_500_00, histNormN = 3)) }
        for (i in 1..6) s = s.copy(orders = s.orders + Order(i.toLong(), 1, 1300_00, 350_00, 13_00, 52_00, 885_00, number = "88900$i", tariff = "Комфорт+", durationSec = 1500, meters = 20_000, endAt = at(6, 17) + i * 40 * min))
        val o = Order(7, 1, 1523_00, 443_40, 15_23, 60_92, 1003_45, number = "890163", tariff = "Комфорт", payment = "Безналичные", durationSec = 39 * 60 + 6, meters = 28_000, endAt = at(11, 9), timeSource = TimeSource.SCREENSHOT)
        val before = s.stats(s.shifts.last(), at(10, 30))
        s = s.copy(orders = s.orders + o)
        val msg = s.orderReport(s.shifts.last(), o, at(11, 9), before)
        for (part in listOf("СМЕНА №5 | ЗАКАЗ №7 | 11:09", "Комфорт · №890163", "Яндекс: −443,40 ₽ (29,11%)", "Парк: −15,23 ₽ (1%)", "Другие удержания: −60,92 ₽ (4%)",
            "Получено: <b>1 003,45 ₽</b>", "Длительность: 39:06", "Пробег: 28 км", "За км: 35,84 ₽", "За час поездки: 1 540 ₽", "На линии: 4 ч 52 мин", "Заказов: 7",
            "Цель 11 000 ₽", "Историческая норма 7 500 ₽ (3 смен)", "Прогноз к 16:00", "В час:", "Прогноз цели:"))
            assertTrue("нет «$part» в:\n$msg", part in msg)
        assertTrue(msg.length < 2500)
        assertNotNull(s.finalReport(s.shifts.last().copy(end = at(16))))
        assertTrue("orders.csv", s.ordersCsv().lines().size == s.orders.size + 1)
    }
}
