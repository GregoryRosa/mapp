package br.com.mapp.core

import br.com.mapp.core.earnings.UberExtra
import br.com.mapp.core.model.Platform
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftLaunches
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ShiftLaunchesTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val eps = 1e-6

    private fun at(day: Int, hour: Int, min: Int = 0): Long =
        ZonedDateTime.of(2026, 12, day, hour, min, 0, 0, zone).toInstant().toEpochMilli()

    private fun shift(start: Long, end: Long, vararg prices: Double) = Shift(
        startedAt = start,
        activeMs = end - start,
        resumedAt = null,
        gpsKm = 100.0,
        costPerKm = 1.0,
        fixedShare = 0.0,
        endedAt = end,
        trips = prices.map { ShiftTrip(start + 60_000, Platform.UBER, "Comfort", it, 1.0, 5.0) },
    )

    private fun extra(amount: Double, time: Long) = FinanceEntry(
        id = 1, kind = EntryKind.INCOME, category = UberExtra.CATEGORY, amount = amount,
        platform = Platform.UBER, atMillis = time,
    )

    private fun expense(amount: Double, time: Long) =
        FinanceEntry(id = 2, kind = EntryKind.EXPENSE, category = "Alimentação", amount = amount, atMillis = time)

    /** Caso real de 11/12/2026: Uber R$ 583,27, corridas no MApp R$ 528,60, extra R$ 54,67 às 23:11. */
    @Test fun jornada_soma_o_ganho_extra_e_o_gasto_do_horario_dela() {
        val s = shift(at(11, 13, 36), at(12, 0, 37), 300.0, 228.60)
        val entries = listOf(extra(54.67, at(11, 23, 11)), expense(11.27, at(11, 19, 13)))
        val mine = ShiftLaunches.assign(entries, null, listOf(s), at(12, 13, 0), zone)[s.startedAt].orEmpty()
        assertEquals(2, mine.size)

        val base = ShiftMath.summary(s, 1.0, at(12, 13, 0))
        assertEquals(528.60, base.revenue, eps)
        val sum = ShiftLaunches.apply(s, base, mine, 1.0)
        assertEquals(583.27, sum.revenue, eps)
        assertEquals(base.cost + 11.27, sum.cost, eps)
        assertEquals(583.27 - base.cost - 11.27, sum.profit, eps)
        assertEquals(583.27 / 100.0, sum.perKm!!, eps)
        assertEquals(54.67, sum.launchedIncome, eps)
        assertEquals(11.27, sum.launchedExpenses, eps)
        assertEquals(base.trips, sum.trips) // corridas não mudam
        assertEquals(
            "Ganho inclui R$ 54,67 de ganho extra/lançado · Custo = carro R$ ${ShiftMath.num(base.cost, 2)} + " +
                "gastos lançados R$ 11,27",
            ShiftLaunches.note(sum),
        )
    }

    @Test fun fora_do_horario_entra_so_no_mesmo_dia_de_ganhos() {
        val s = shift(at(11, 13, 36), at(12, 0, 37), 100.0)
        val offlineDepois = extra(20.0, at(12, 0, 50)) // ficou offline depois de encerrar: ainda o dia 11 da Uber
        val manhaAntes = expense(30.0, at(11, 9, 0)) // antes de abrir, no mesmo dia
        val diaSeguinte = expense(15.0, at(12, 10, 0)) // dia 12 da Uber: não é desta jornada
        val map = ShiftLaunches.assign(listOf(offlineDepois, manhaAntes, diaSeguinte), null, listOf(s), at(12, 13, 0), zone)
        assertEquals(listOf(offlineDepois, manhaAntes), map[s.startedAt])
        assertEquals(1, map.size)
    }

    @Test fun cada_lancamento_vai_para_uma_jornada_so() {
        val manha = shift(at(10, 6), at(10, 10), 50.0)
        val noite = shift(at(10, 18), at(10, 23), 80.0)
        val history = listOf(noite, manha) // mais nova primeiro
        val perto = expense(10.0, at(10, 11)) // 1 h depois da manhã, 7 h antes da noite
        val dentro = extra(5.0, at(10, 20))
        val map = ShiftLaunches.assign(listOf(perto, dentro), null, history, at(11, 12), zone)
        assertEquals(listOf(perto), map[manha.startedAt])
        assertEquals(listOf(dentro), map[noite.startedAt])
    }

    @Test fun jornada_aberta_vai_ate_agora() {
        val open = Shift(startedAt = at(12, 14), gpsKm = 10.0)
        val now = at(12, 16)
        val e = extra(7.0, at(12, 15, 30))
        assertEquals(listOf(e), ShiftLaunches.assign(listOf(e), open, emptyList(), now, zone)[open.startedAt])
    }

    @Test fun ganho_com_km_soma_nos_km_e_no_custo_do_carro() {
        val s = shift(at(9, 8), at(9, 12), 40.0)
        val base = ShiftMath.summary(s, 1.0, at(9, 13))
        val ride = FinanceEntry(id = 3, kind = EntryKind.INCOME, category = "Corrida", amount = 20.0, km = 10.0, atMillis = at(9, 10))
        val sum = ShiftLaunches.apply(s, base, listOf(ride), costPerKm = 5.0) // vale o custo/km gravado na jornada (1,00)
        assertEquals(110.0, sum.totalKm, eps)
        assertEquals(base.cost + 10.0, sum.cost, eps)
        assertEquals(60.0 / 110.0, sum.perKm!!, eps)
        assertTrue(sum.kmWithoutTrip > base.kmWithoutTrip)
    }

    @Test fun sem_lancamento_nada_muda() {
        val s = shift(at(8, 8), at(8, 12), 40.0)
        val base = ShiftMath.summary(s, 1.0, at(8, 13))
        assertSame(base, ShiftLaunches.apply(s, base, emptyList(), 1.0))
        assertNull(ShiftLaunches.note(base))
        assertTrue(ShiftLaunches.assign(emptyList(), null, listOf(s), at(8, 13), zone).isEmpty())
    }
}
