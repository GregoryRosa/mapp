package br.com.mapp.core

import br.com.mapp.core.goal.TypicalDays
import br.com.mapp.core.goal.WorkHabit
import br.com.mapp.core.goal.WorkedDay
import br.com.mapp.core.model.Platform
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class TypicalDayTest {
    private val eps = 1e-6
    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun d(day: Int) = LocalDate.of(2026, 11, day)
    private fun day(n: Int, gross: Double, km: Double = 100.0) = WorkedDay(d(n), gross, gross - km * 0.2)

    @Test fun dia_fora_da_curva_nao_entra_na_media() {
        // 7 dias de R$ 250, 2 dias de folga do outro trabalho (R$ 600) e 1 dia de uma hora (R$ 60).
        val days = (1..7).map { day(it, 250.0) } + day(8, 600.0) + day(9, 600.0) + day(10, 60.0)
        val t = TypicalDays.of(days)!!
        assertEquals(250.0, t.gross, eps)
        assertEquals(230.0, t.margin, eps) // 250 − 100 km × R$ 0,20
        assertEquals(7, t.days)
        assertEquals(3, t.outliers)
        // Quais foram (o (?) do 🚩 Metas): os dois de folga acima e o dia curto abaixo.
        assertEquals(listOf(600.0, 600.0, 60.0), t.outlierDays.map { it.gross })
        assertEquals(listOf(true, true, false), t.outlierDays.map { t.isHigh(it) })
        assertEquals(125.0, t.low, eps)
        assertEquals(375.0, t.high, eps)
    }

    @Test fun variacao_normal_continua_na_media() {
        // 200 a 300 com mediana 250: nada fora da curva.
        val days = listOf(200.0, 230.0, 250.0, 270.0, 300.0).mapIndexed { i, g -> day(i + 1, g) }
        val t = TypicalDays.of(days)!!
        assertEquals(250.0, t.gross, eps)
        assertEquals(0, t.outliers)
    }

    @Test fun pouco_historico_nao_diz_o_normal() {
        assertNull(TypicalDays.of((1..4).map { day(it, 250.0) }))
    }

    @Test fun meta_cabe_ou_nao_no_dia_normal() {
        val t = TypicalDays.of((1..7).map { day(it, 250.0) })!!
        // 26 dias × R$ 230 − R$ 2.000 de fixo = R$ 3.980 possível.
        val ok = TypicalDays.check(3000.0, t, 26.0, 2000.0)
        assertEquals(3980.0, ok.possible, eps)
        assertTrue(ok.fits)
        // Bruto por dia que a meta pede: (3.000 + 2.000) ÷ 26 de sobra, na proporção 230/250.
        assertEquals(5000.0 / 26 / (230.0 / 250.0), ok.neededGross, eps)
        val tooMuch = TypicalDays.check(4500.0, t, 26.0, 2000.0)
        assertFalse(tooMuch.fits)
        assertTrue(tooMuch.neededGross > t.gross)
    }

    @Test fun gastos_lancados_entram_no_mes_tipico() {
        val t = TypicalDays.of((1..7).map { day(it, 250.0) })!!
        // 26 dias × R$ 230 − R$ 2.000 de fixo − 26 × R$ 15 de gastos = R$ 3.590.
        val c = TypicalDays.check(3000.0, t, 26.0, 2000.0, expensePerDay = 15.0)
        assertEquals(390.0, c.expenses, eps)
        assertEquals(3590.0, c.possible, eps)
        // A meta pede mais bruto: (3.000 + 2.000 + 390) ÷ (26 × 230) do dia normal.
        assertEquals((5390.0 / (26 * 230.0)) * 250.0, c.neededGross, eps)
        assertTrue(c.neededGross > TypicalDays.check(3000.0, t, 26.0, 2000.0).neededGross)
        // Com folgas do outro emprego, os gastos também valem nas folgas rodadas.
        val off = TypicalDays.of((1..5).map { day(it, 450.0) })!!
        assertEquals(15.0 * 24.0, TypicalDays.check(0.0, t, 20.0, 0.0, off, 4.0, 15.0).expenses, eps)
    }

    @Test fun gastos_por_dia_rodado_nos_ultimos_30_dias() {
        fun at(day: LocalDate, value: Double, kind: EntryKind = EntryKind.EXPENSE) =
            FinanceEntry(kind = kind, category = "Alimentação", amount = value, atMillis = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli())
        val today = d(25)
        val entries = listOf(
            at(d(10), 30.0),
            at(d(20), 30.0),
            at(d(22), 100.0, EntryKind.INCOME), // ganho não é gasto
            at(today, 50.0), // hoje fica fora (como o dia normal)
            at(LocalDate.of(2026, 10, 1), 80.0), // antes da janela de 30 dias
        )
        val worked = setOf(d(10), d(15), d(20), today)
        // R$ 60 em 3 dias rodados (hoje não conta).
        assertEquals(20.0, TypicalDays.expensePerDay(entries, worked, today, zone), eps)
        assertEquals(0.0, TypicalDays.expensePerDay(entries, emptySet(), today, zone), eps)
    }

    @Test fun dias_do_mes_pelo_costume() {
        assertEquals(30.0, TypicalDays.workDaysIn(YearMonth.of(2026, 11), WorkHabit.EVERY_DAY), eps)
    }

    @Test fun dias_rodados_das_jornadas() {
        fun shift(day: Int, hour: Int, km: Double, vararg prices: Double): Shift {
            val start = d(day).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
            val trips = prices.map { ShiftTrip(start, Platform.UBER, null, it, null, null) }
            return Shift(startedAt = start, gpsKm = km, trips = trips, endedAt = start + 3_600_000)
        }
        val shifts = listOf(
            shift(20, 8, 50.0, 100.0, 50.0),
            shift(20, 18, 30.0, 80.0), // mesmo dia: soma
            shift(21, 8, 0.3), // não rodou
            shift(25, 8, 40.0, 120.0), // hoje: ainda em andamento, fica fora
            shift(1, 8, 40.0, 120.0), // fora da janela de 30 dias? 01/11 → 24 dias antes: entra
        )
        val now = d(25).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val days = TypicalDays.days(shifts, 0.2, d(25), zone, now)
        assertEquals(listOf(d(1), d(20)), days.map { it.date })
        assertEquals(230.0, days[1].gross, eps)
        assertEquals(230.0 - 80.0 * 0.2, days[1].margin, eps)
    }
}
