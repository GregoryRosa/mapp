package br.com.mapp.core

import br.com.mapp.core.calendar.DayBook
import br.com.mapp.core.calendar.DayEarning
import br.com.mapp.core.calendar.DayLedger
import br.com.mapp.core.calendar.Holiday
import br.com.mapp.core.calendar.HolidayAlertConfig
import br.com.mapp.core.calendar.HolidayAlertRules
import br.com.mapp.core.calendar.HolidayHistory
import br.com.mapp.core.calendar.Holidays
import br.com.mapp.core.model.Platform
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftTrip
import br.com.mapp.finance.HolidayText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

class HolidayTest {
    private val eps = 1e-6
    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun d(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)
    private fun at(day: Int, hour: Int): Long = ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun shift(day: Int, price: Double, km: Double = 100.0) = Shift(
        startedAt = at(day, 14), activeMs = 3_600_000, resumedAt = null, gpsKm = km, costPerKm = 0.5,
        fixedShare = 0.3, endedAt = at(day, 15),
        trips = listOf(ShiftTrip(at(day, 14) + 60_000, Platform.UBER, "Comfort", price, 1.0, 5.0)),
    )

    @Test fun datas_moveis_caem_no_dia_certo() {
        assertEquals(d(2026, 4, 5), Holidays.easter(2026))
        assertEquals(d(2027, 3, 28), Holidays.easter(2027))
        assertEquals(d(2027, 2, 9), Holiday.CARNIVAL_TUESDAY.date(2027))
        assertEquals(d(2027, 5, 27), Holiday.CORPUS_CHRISTI.date(2027))
        assertEquals(d(2027, 5, 9), Holiday.MOTHERS_DAY.date(2027))
        assertEquals(d(2027, 8, 8), Holiday.FATHERS_DAY.date(2027))
        assertEquals(d(2026, 11, 27), Holiday.BLACK_FRIDAY.date(2026))
    }

    @Test fun datas_do_mes_e_proxima() {
        assertEquals(
            listOf(Holiday.CHRISTMAS_EVE, Holiday.CHRISTMAS, Holiday.NEW_YEARS_EVE),
            Holidays.inMonth(YearMonth.of(2026, 12)).map { it.second },
        )
        assertTrue(Holidays.of(d(2026, 12, 26)).isEmpty())
        assertEquals(d(2026, 12, 31), Holidays.nextDay(d(2026, 12, 26)))
        assertEquals(d(2027, 2, 6), Holidays.nextDay(d(2027, 1, 2)))
    }

    @Test fun diario_soma_o_dia_sem_os_fixos_e_deixa_hoje_de_fora() {
        val tip = FinanceEntry(1, EntryKind.INCOME, "Ganho extra", 20.0, Platform.UBER, atMillis = at(23, 20))
        val tire = FinanceEntry(2, EntryKind.EXPENSE, "Pneu", 800.0, atMillis = at(23, 21))
        val days = DayLedger.build(
            null, listOf(shift(25, 90.0), shift(23, 300.0)), emptyList(), listOf(tip, tire), 0.5, d(2026, 12, 25), at(25, 18), zone,
        )
        assertEquals(setOf(d(2026, 12, 23)), days.keys)
        val e = days.getValue(d(2026, 12, 23))
        assertEquals(320.0, e.gross, eps)
        assertEquals(270.0, e.profit, eps) // 320 − 100 km × 0,50; nem os 30% de fixos nem o pneu
    }

    @Test fun diario_guarda_e_congela_quando_o_historico_enche() {
        val old = DayEarning(d(2025, 12, 25), 500.0, 420.5)
        val book = DayBook(mapOf(old.date to old), d(2026, 1, 10))
        assertEquals(book, DayBook.decode(book.encode()))
        assertEquals(DayBook(), DayBook.decode("lixo"))

        val history = listOf(shift(23, 300.0), shift(22, 200.0))
        val fresh = mapOf(d(2026, 12, 23) to DayEarning(d(2026, 12, 23), 300.0, 250.0))
        // Histórico com espaço e nada congelado: vale só o refeito (jornada apagada sai).
        assertEquals(DayBook(fresh), DayLedger.merge(DayBook(book.days), fresh, history, 400, zone))
        // Histórico cheio: o que já saiu dele continua, e o corte fica depois da jornada mais antiga.
        val full = DayLedger.merge(DayBook(book.days), fresh, history, 2, zone)
        assertEquals(d(2026, 12, 23), full.frozenBefore)
        assertEquals(old, full.days[old.date])
        // Uma jornada apagada depois não descongela.
        assertEquals(old, DayLedger.merge(full, fresh, history.take(1), 2, zone).days[old.date])
    }

    @Test fun historico_compara_com_os_dias_comuns_da_epoca() {
        val days = ((1..20).map { DayEarning(d(2026, 12, it), 250.0, 200.0) } +
            DayEarning(d(2026, 12, 24), 900.0, 800.0) + // outra data comemorativa não entra no "comum"
            DayEarning(d(2026, 12, 25), 350.0, 300.0)).associateBy { it.date }
        val s = HolidayHistory.stats(days, Holiday.CHRISTMAS, 2027, d(2027, 12, 24))
        assertEquals(1, s.years.size)
        assertEquals(200.0, s.usual!!, eps)
        assertEquals(50.0, s.percent!!, eps)
        val n = HolidayText.notice(d(2027, 12, 25), d(2027, 12, 24), listOf(s), off = true)
        assertEquals("🎉 Amanhã é Natal · sáb 25/12", n.title)
        assertEquals("Média de R$ 300 de lucro nessa data, 50% acima da sua média da época (R$ 200).", n.short)
        assertTrue(n.full.contains("2026: R$ 300 de lucro (50% acima)"))
        assertTrue(n.full.endsWith("Você marcou folga nesse dia."))
    }

    @Test fun primeiro_ano_sem_historico() {
        val days = (1..20).map { DayEarning(d(2026, 12, it), 250.0, 200.0) }.associateBy { it.date }
        val s = HolidayHistory.stats(days, Holiday.NEW_YEARS_EVE, 2026, d(2026, 12, 25))
        assertNull(s.profit)
        val n = HolidayText.notice(d(2026, 12, 31), d(2026, 12, 25), listOf(s), off = false)
        assertEquals("🎉 Faltam 6 dias: Véspera de Ano-Novo · qui 31/12", n.title)
        assertEquals("Ainda sem ganhos seus nessa data em anos anteriores. Seu dia comum: R$ 200 de lucro.", n.short)
    }

    @Test fun aviso_na_vespera_e_no_dia() {
        val both = HolidayAlertConfig(dayBefore = true, dayBeforeHour = 18, sameDay = true, sameDayHour = 8)
        assertEquals(both, HolidayAlertConfig.decode(both.encode()))
        assertEquals(HolidayAlertConfig(), HolidayAlertConfig.decode("v1|1|99|0|8"))
        val now = LocalDateTime.of(2026, 12, 26, 10, 0)
        assertEquals(LocalDateTime.of(2026, 12, 30, 18, 0), HolidayAlertRules.next(both, now)!!.at)
        // Dia 31 às 8h vem antes do aviso do Ano-Novo (31 às 18h).
        assertEquals(LocalDateTime.of(2026, 12, 31, 8, 0), HolidayAlertRules.next(both, LocalDateTime.of(2026, 12, 30, 18, 0))!!.at)
        assertNull(HolidayAlertRules.next(HolidayAlertConfig(dayBefore = false), now))
    }

    @Test fun aviso_sai_uma_vez_e_recupera_o_perdido() {
        val c = HolidayAlertConfig()
        assertTrue(HolidayAlertRules.due(c, LocalDateTime.of(2026, 12, 30, 17, 59), emptySet()).isEmpty())
        val due = HolidayAlertRules.due(c, LocalDateTime.of(2026, 12, 30, 18, 0), emptySet())
        assertEquals(listOf(d(2026, 12, 31)), due.map { it.day })
        val sent = due.map { it.id }.toSet()
        assertTrue(HolidayAlertRules.due(c, LocalDateTime.of(2026, 12, 31, 9, 0), sent).isEmpty())
        // Celular desligado na véspera: ainda avisa no dia, mas não no fim da noite.
        assertEquals(1, HolidayAlertRules.due(c, LocalDateTime.of(2026, 12, 25, 9, 0), emptySet()).size)
        assertTrue(HolidayAlertRules.due(c, LocalDateTime.of(2026, 12, 25, 22, 0), emptySet()).isEmpty())
        assertEquals(sent, HolidayAlertRules.prune(sent, d(2027, 1, 2)))
        assertFalse(HolidayAlertRules.prune(sent, d(2027, 1, 5)).isNotEmpty())
    }
}
