package br.com.mapp.core

import br.com.mapp.core.geo.PaceBasis
import br.com.mapp.core.geo.PhotoDays
import br.com.mapp.core.geo.PhotoKind
import br.com.mapp.core.geo.PhotoPace
import br.com.mapp.core.geo.StreetView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Ritmo das imagens do Google no mês e a pergunta da foto da próxima rua (pedido do dono, 11/12/2026). */
class PhotoPaceTest {

    private val zone = ZoneId.of("America/Sao_Paulo")
    private val limit = StreetView.LIMIT_PER_MONTH

    private fun at(day: Int, hour: Int) = ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, zone)

    private fun days(since: LocalDate, vararg counts: Pair<Int, Int>) =
        PhotoDays(since, counts.associate { (d, n) -> LocalDate.of(2026, 12, d) to n })

    @Test
    fun addCountsPerDayAndKeepsTwoWeeks() {
        var d = PhotoDays()
        repeat(3) { d = d.add(LocalDate.of(2026, 12, 1)) }
        d = d.add(LocalDate.of(2026, 12, 20))
        assertEquals(LocalDate.of(2026, 12, 1), d.since)
        // Dia 1 ficou para trás dos 14 dias.
        assertEquals(mapOf(LocalDate.of(2026, 12, 20) to 1), d.counts)
        assertEquals(d, PhotoDays.decode(d.encode()))
        assertEquals(PhotoDays(), PhotoDays.decode("lixo"))
    }

    @Test
    fun lastSevenDaysEndBeforeMonth() {
        // 7 dias de 900 fotos (dias 5 a 11, às 23h do dia 11): 6.300 usadas no mês.
        val log = days(LocalDate.of(2026, 11, 20), 5 to 900, 6 to 900, 7 to 900, 8 to 900, 9 to 900, 10 to 900, 11 to 900)
        val f = PhotoPace.forecast(PhotoKind.STREET, 6_300, limit, log, at(11, 23))
        assertNotNull(f!!)
        assertEquals(PaceBasis.RECENT, f.basis)
        assertEquals(7, f.basisDays)
        // ~6.300 ÷ 6,96 dias ≈ 905/dia; faltam 3.200 → ~3,5 dias → dia 15.
        assertEquals(LocalDate.of(2026, 12, 15), f.hitDay)
        assertTrue(f.beforeMonthEnd)
        assertTrue(PhotoPace.line(f).contains("acaba por volta de 15/12"))
    }

    @Test
    fun daysOffCountAsZero() {
        // Só 2 dias rodados na semana: 1.400 em 6 dias ≈ 233/dia; faltam 8.100 → passa do mês.
        val log = days(LocalDate.of(2026, 11, 1), 10 to 700, 11 to 700)
        val f = PhotoPace.forecast(PhotoKind.STREET, 1_400, limit, log, at(12, 0))
        assertNotNull(f!!)
        assertFalse(f.beforeMonthEnd)
        assertTrue(PhotoPace.line(f).contains("dá até o fim do mês"))
    }

    @Test
    fun newCountUsesMonthAverageWhenHigher() {
        // Contagem por dia começou hoje às 8h com poucas fotos: vale a média do mês (5.500 em 10 dias + 8 h).
        val log = days(LocalDate.of(2026, 12, 11), 11 to 50)
        val f = PhotoPace.forecast(PhotoKind.STREET, 5_500, limit, log, at(11, 8))
        assertNotNull(f!!)
        assertEquals(PaceBasis.MONTH, f.basis)
        assertTrue(f.beforeMonthEnd)
        assertTrue(PhotoPace.line(f).contains("no mês"))
    }

    @Test
    fun earlyDayNeverExplodes() {
        // Dia 1, 1h da manhã, 150 fotos: o ritmo conta no mínimo 1 dia → 150/dia, não passa do mês.
        val log = days(LocalDate.of(2026, 12, 1), 1 to 150)
        val f = PhotoPace.forecast(PhotoKind.STREET, 150, limit, log, at(1, 1))
        assertNotNull(f!!)
        assertFalse(f.beforeMonthEnd)
    }

    @Test
    fun noForecastWithFewPhotosOrLimitReached() {
        val log = days(LocalDate.of(2026, 12, 11), 11 to 40)
        assertNull(PhotoPace.forecast(PhotoKind.STREET, 40, limit, log, at(11, 20)))
        assertNull(PhotoPace.forecast(PhotoKind.STREET, limit, limit, days(LocalDate.of(2026, 12, 1), 11 to 900), at(11, 20)))
    }

    @Test
    fun recheckEvery250Photos() {
        assertTrue(PhotoPace.checkpoint(249, 250))
        assertTrue(PhotoPace.checkpoint(499, 500))
        assertFalse(PhotoPace.checkpoint(250, 251))
        assertFalse(PhotoPace.checkpoint(498, 499))
        // Mês virou: o contador recomeça e não é conferência.
        assertFalse(PhotoPace.checkpoint(4_999, 1))
    }

    @Test
    fun asksOnlyWithNextStreetOnAndEndingBeforeMonth() {
        val log = days(LocalDate.of(2026, 11, 20), 9 to 1_000, 10 to 1_000, 11 to 1_000)
        val f = listOfNotNull(PhotoPace.forecast(PhotoKind.SATELLITE, 6_000, limit, log, at(11, 20)))
        assertTrue(PhotoPace.shouldAsk(f, featureOn = true))
        assertFalse(PhotoPace.shouldAsk(f, featureOn = false))
        assertFalse(PhotoPace.shouldAsk(emptyList(), featureOn = true))
        val msg = PhotoPace.askMessage(f)
        assertTrue(msg.contains("Satélite: 6.000 de 9.500"))
        assertTrue(msg.contains("Quer deixar ela ativada?"))
    }
}
