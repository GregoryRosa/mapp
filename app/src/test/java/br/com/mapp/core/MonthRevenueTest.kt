package br.com.mapp.core

import br.com.mapp.core.calendar.DayEarning
import br.com.mapp.core.calendar.MonthRevenue
import br.com.mapp.core.calendar.RevenueSource
import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.CostUnit
import br.com.mapp.core.model.ExtraKmCost
import br.com.mapp.core.model.FixedLedger
import br.com.mapp.core.model.KmBase
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.VehicleCostConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

/** Faturamento médio do mês e a % estável dos custos fixos no Card. */
class MonthRevenueTest {
    private val eps = 1e-6
    private val dec = YearMonth.of(2026, 12)

    /** R$ 300 por dia × 24 dias = R$ 7.200 por mês. */
    private val base = KmBase(kmPerDay = 150.0, daysPerMonth = 24.0, auto = true, grossPerDay = 300.0)

    /** Mês com R$ [total] em 20 dias rodados, a partir do dia [from]. */
    private fun month(m: YearMonth, total: Double, from: Int = 1): List<DayEarning> =
        (0 until 20).map { DayEarning(m.atDay(minOf(from + it, m.lengthOfMonth())), total / 20, total / 25) }

    private fun of(vararg months: List<DayEarning>, month: YearMonth = dec) =
        MonthRevenue.of(months.toList().flatten(), month, base)

    @Test fun usa_a_media_do_mesmo_mes_nos_ultimos_3_anos() {
        val r = of(
            month(YearMonth.of(2022, 12), 90_000.0), // 4 anos atrás: fora
            month(YearMonth.of(2023, 12), 6_000.0),
            month(YearMonth.of(2024, 12), 7_000.0),
            month(YearMonth.of(2025, 12), 8_000.0),
            month(YearMonth.of(2026, 11), 1_000.0), // com o mesmo mês no histórico, os últimos meses não entram
        )
        assertEquals(RevenueSource.SAME_MONTH, r.source)
        assertEquals(7_000.0, r.amount, eps)
        assertEquals(5_145.0 / 7_000.0, r.share(5_145.0), eps)
        assertEquals("sua média de dezembro em 2023, 2024 e 2025", r.describe())
    }

    @Test fun um_ano_so_do_mesmo_mes_ja_vale() {
        val r = of(month(YearMonth.of(2025, 12), 8_000.0), month(YearMonth.of(2026, 11), 5_000.0))
        assertEquals(8_000.0, r.amount, eps)
        assertEquals("o que você faturou em dezembro de 2025", r.describe())
    }

    @Test fun sem_o_mesmo_mes_usa_os_ultimos_6_meses_completos() {
        val months = (1..11).map { month(YearMonth.of(2026, it), it * 1_000.0) }
        val r = of(*months.toTypedArray())
        assertEquals(RevenueSource.LAST_MONTHS, r.source)
        assertEquals((6..11).map { YearMonth.of(2026, it) }, r.months)
        assertEquals(8_500.0, r.amount, eps) // (6 + 7 + 8 + 9 + 10 + 11) ÷ 6 = 8,5 mil
        assertEquals("sua média dos últimos 6 meses completos", r.describe())
    }

    @Test fun mes_sem_corridas_nao_puxa_a_media_para_baixo() {
        val r = of(month(YearMonth.of(2026, 7), 6_000.0), month(YearMonth.of(2026, 11), 8_000.0))
        assertEquals(7_000.0, r.amount, eps)
    }

    @Test fun mes_em_que_comecou_a_usar_no_meio_nao_conta() {
        // Começou em 12/11: novembro é um pedaço de mês. Em dezembro vale o ritmo atual.
        val nov = month(YearMonth.of(2026, 11), 4_000.0, from = 12)
        val now = of(nov, month(dec, 5_000.0))
        assertEquals(RevenueSource.CURRENT_PACE, now.source)
        assertEquals(7_200.0, now.amount, eps)
        // Em janeiro, dezembro já é um mês completo (e novembro continua fora).
        val jan = of(nov, month(dec, 7_500.0), month = YearMonth.of(2027, 1))
        assertEquals(RevenueSource.LAST_MONTHS, jan.source)
        assertEquals(7_500.0, jan.amount, eps)
        assertEquals("o que você faturou em dezembro, seu único mês completo até agora", jan.describe())
        // Folga nos primeiros dias não tira o mês da conta.
        assertEquals(6_000.0, of(month(YearMonth.of(2026, 11), 6_000.0, from = 4)).amount, eps)
    }

    @Test fun o_mes_em_andamento_nao_mexe_na_porcentagem() {
        val nov = month(YearMonth.of(2026, 11), 7_000.0)
        val start = of(nov)
        val end = of(nov, month(dec, 2_000.0))
        assertEquals(start, end)
    }

    @Test fun sem_faturamento_nenhum_nao_divide() {
        val r = MonthRevenue.of(emptyList(), dec, base.copy(grossPerDay = 0.0))
        assertEquals(0.0, r.share(5_145.0), eps)
    }

    @Test fun corridas_do_dia_28_deixam_de_dar_prejuizo() {
        // Print de 28/12/2026: faltava pagar ~95% do que ainda ia faturar até o dia 31.
        val cost = VehicleCostConfig(
            fuelPricePerUnit = 1.0, kmPerUnit = 4.0, maintenance = 0.0, depreciation = 0.0, // R$ 0,25/km
            extraCosts = listOf(ExtraKmCost("Financiamento", 5_145.0, CostUnit.FIXED_MONTH)),
            kmBase = base.copy(grossPerDay = 313.0),
        )
        val uber = RawOffer(Platform.UBER, 11.02, tripKm = 2.3, tripMin = 9, pickupKm = 1.0, pickupMin = 4)
        val ninetyNine = RawOffer(Platform.NINETY_NINE, 17.67, tripKm = 3.75, tripMin = 10, pickupKm = 1.0, pickupMin = 4)
        fun net(raw: RawOffer, share: Double) =
            OfferEvaluator.metrics(raw, cost.copy(ledger = FixedLedger(share = share))).netProfit!!
        assertEquals(-0.29, net(uber, 0.952), 0.02)
        assertEquals(-0.33, net(ninetyNine, 0.952), 0.02)
        val stable = MonthRevenue.of(emptyList(), dec, cost.kmBase).share(cost.fixedMonthTotal)
        assertEquals(0.685, stable, 0.001)
        assertEquals(2.65, net(uber, stable), 0.02)
        assertEquals(4.38, net(ninetyNine, stable), 0.02)
        assertTrue(net(ninetyNine, stable) > net(uber, stable))
    }
}
