package br.com.mapp.core

import br.com.mapp.core.goal.AdvanceBook
import br.com.mapp.core.goal.Diversion
import br.com.mapp.core.goal.GoalAdvance
import br.com.mapp.core.goal.GoalDayState
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.KmBase
import br.com.mapp.core.shift.FixedPlan
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftCodec
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.shift.ShiftTrip
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalAdvanceTest {

    private val day = 20_000L // um dia epoch qualquer
    private val goal = 200.0

    private fun d(amount: Double, onDay: Long = day, at: Long = onDay * 10) =
        Diversion(rideAt = at, platform = "UBER", day = onDay, amount = amount)

    @Test fun sem_meta_nunca_adianta() {
        val r = GoalAdvance.decide(900.0, 30.0, null, GoalDayState(day))
        assertFalse(r.divert)
        assertFalse(GoalAdvance.decide(900.0, 30.0, 0.0, GoalDayState(day)).divert)
    }

    @Test fun corrida_que_bate_a_meta_soma_e_a_seguinte_adianta() {
        var s = GoalDayState(day)
        // 180 + 40 = 220: a corrida que bate a meta soma no dia.
        val bate = GoalAdvance.decide(180.0, 40.0, goal, s)
        assertFalse(bate.divert)
        assertTrue(bate.state.reached)
        s = bate.state
        // Próxima corrida com o lucro na meta: vai para as despesas.
        val proxima = GoalAdvance.decide(220.0, 30.0, goal, s)
        assertTrue(proxima.divert)
        assertFalse(proxima.state.refill)
    }

    @Test fun meta_batida_por_lancamento_tambem_adianta() {
        // Lucro já na meta antes de qualquer corrida (ganho lançado à mão): a corrida adianta.
        assertTrue(GoalAdvance.decide(205.0, 30.0, goal, GoalDayState(day)).divert)
    }

    @Test fun caiu_abaixo_da_meta_repoe_ate_10_por_cento() {
        var s = GoalDayState(day, reached = true)
        // Desgaste dos km derrubou o lucro para 195: a corrida volta a somar e passa a repor até 220.
        var r = GoalAdvance.decide(195.0, 10.0, goal, s)
        assertFalse(r.divert)
        assertTrue(r.state.refill)
        s = r.state
        // 205: acima da meta, mas abaixo de meta + 10% → ainda soma no dia.
        r = GoalAdvance.decide(205.0, 20.0, goal, s)
        assertFalse(r.divert)
        assertTrue(r.state.refill)
        s = r.state
        // 225 ≥ 220: volta a adiantar e sai do modo de repor.
        r = GoalAdvance.decide(225.0, 20.0, goal, s)
        assertTrue(r.divert)
        assertFalse(r.state.refill)
    }

    @Test fun varios_ciclos_no_mesmo_dia() {
        // Lucro antes de cada corrida (o desgaste dos km vai tirando entre elas) e o que ela deixa.
        val rides = listOf(
            150.0 to 60.0, // 210: bate, soma
            208.0 to 25.0, // na meta: adianta
            199.0 to 15.0, // caiu: soma (214) e repõe até 220
            212.0 to 15.0, // 227: ainda repondo, soma
            224.0 to 30.0, // passou de 220: adianta
            218.0 to 30.0, // ≥ meta: adianta (fora do modo de repor, a régua é a meta)
            190.0 to 20.0, // caiu de novo: soma, repõe
            221.0 to 20.0, // passou de 220: adianta
        )
        var s = GoalDayState(day)
        val out = rides.map { (before, ride) ->
            val r = GoalAdvance.decide(before, ride, goal, s)
            s = r.state
            r.divert
        }
        assertEquals(listOf(false, true, false, false, true, true, false, true), out)
    }

    @Test fun dia_novo_comeca_do_zero_e_virada_com_jornada_aberta_fica_no_mesmo_dia() {
        val book = AdvanceBook(state = GoalDayState(day, reached = true, refill = true))
        // Mesmo dia de trabalho (jornada aberta passou da meia-noite): o estado continua.
        assertEquals(GoalDayState(day, true, true), book.stateOf(day))
        // Dia de trabalho seguinte: começa sem meta batida.
        assertEquals(GoalDayState(day + 1), book.stateOf(day + 1))
    }

    @Test fun so_abate_o_mes_com_a_semana_tambem_batida() {
        assertTrue(GoalAdvance.weekReached(1_500.0, 1_500.0))
        assertTrue(GoalAdvance.weekReached(1_600.0, 1_500.0))
        // Semana abaixo da meta: o lucro acima da meta do dia fica no dia (conta para a semana).
        assertFalse(GoalAdvance.weekReached(1_400.0, 1_500.0))
        // Sem meta da semana ou sem lucro lido: não abate.
        assertFalse(GoalAdvance.weekReached(1_600.0, null))
        assertFalse(GoalAdvance.weekReached(null, 1_500.0))
    }

    @Test fun abate_ate_o_que_falta_pagar_no_mes() {
        assertEquals(30.0, GoalAdvance.toFixed(30.0, 500.0), 1e-9)
        // Falta pouco: abate só o que falta; o resto da corrida soma no dia.
        assertEquals(12.0, GoalAdvance.toFixed(30.0, 12.0), 1e-9)
        // Fixos do mês já pagos (ou sem custo fixo): nada a abater.
        assertEquals(0.0, GoalAdvance.toFixed(30.0, 0.0), 1e-9)
        assertEquals(0.0, GoalAdvance.toFixed(30.0, -5.0), 1e-9)
    }

    // ------------------------------------------------------------------ abatimento no custo fixo

    private val zone = ZoneOffset.UTC
    private val oneDay = 86_400_000L
    private fun ms(date: LocalDate, hour: Int = 10) = date.toEpochDay() * oneDay + hour * 3_600_000L

    private fun ride(at: Long, price: Double, extra: Double = 0.0) =
        ShiftTrip(at, Platform.UBER, "UberX", price, 1.0, 5.0, finished = true, fixedExtra = extra)

    @Test fun corrida_acima_da_meta_conta_como_custo_fixo_pago() {
        val s = Shift(startedAt = 0, gpsKm = 10.0, fixedShare = 0.1, trips = listOf(ride(1, 100.0), ride(2, 50.0, extra = 45.0)))
        // Fixos: 10% de 150 + 45 abatidos.
        assertEquals(60.0, ShiftMath.fixedCostOf(s), 1e-9)
        assertEquals(45.0, s.fixedExtra, 1e-9)
        // Lucro do dia: o bruto continua inteiro, o abatido sai como custo fixo.
        val sum = ShiftMath.summary(s, 0.5, 0)
        assertEquals(150.0, sum.revenue, 1e-9)
        assertEquals(150.0 - 5.0 - 60.0, sum.profit, 1e-9)
        // Corrida em andamento não abate nada.
        val open = s.copy(trips = listOf(ride(1, 100.0), ride(2, 50.0, extra = 45.0).copy(finished = false)))
        assertEquals(10.0, ShiftMath.fixedCostOf(open), 1e-9)
    }

    @Test fun abatido_baixa_a_meta_do_fixo_so_a_partir_do_dia_seguinte() {
        val base = KmBase(kmPerDay = 100.0, daysPerMonth = 30.0, auto = false, grossPerDay = 300.0)
        val d1 = LocalDate.of(2026, 12, 1)
        val d2 = d1.plusDays(1)
        val sem = Shift(startedAt = ms(d1), fixedShare = 0.2, endedAt = ms(d1, 20), trips = listOf(ride(ms(d1, 11), 300.0)))
        val com = sem.copy(trips = sem.trips + ride(ms(d1, 12), 100.0, extra = 80.0))
        // No próprio dia a meta não muda: o abatido só aparece em extraToday e no teto.
        val hoje = FixedPlan.today(1_800.0, base, listOf(com), null, ms(d1, 21), zone)
        assertEquals(80.0, hoje.extraToday, 1e-9)
        assertEquals(0.0, hoje.paid, 1e-9)
        // Falta agora: o total − o fixo do dia já pago (primeiro, até a meta do dia) − o abatido.
        assertEquals(1_800.0 - hoje.dayGoal!! - 80.0, hoje.leftNow(), 1e-9)
        // Dia seguinte: entra em "já pago" e a meta do dia cai.
        val semAbater = FixedPlan.today(1_800.0, base, listOf(sem.copy(trips = sem.trips + ride(ms(d1, 12), 100.0))), null, ms(d2), zone)
        val abatendo = FixedPlan.today(1_800.0, base, listOf(com), null, ms(d2), zone)
        assertEquals(80.0, abatendo.paid - semAbater.paid, 1e-9)
        assertEquals(80.0, abatendo.extraBefore, 1e-9)
        assertTrue(abatendo.dayGoal!! < semAbater.dayGoal!!)
    }

    @Test fun mes_fechado_bate_com_o_total_contando_o_abatido() {
        val d1 = LocalDate.of(2026, 11, 29)
        val d2 = d1.plusDays(1)
        val a = Shift(startedAt = ms(d1), fixedShare = 0.2, endedAt = ms(d1, 20), trips = listOf(ride(ms(d1, 11), 500.0)))
        val b = Shift(startedAt = ms(d2), fixedShare = 0.2, endedAt = ms(d2, 20),
            trips = listOf(ride(ms(d2, 11), 400.0), ride(ms(d2, 12), 60.0, extra = 50.0)))
        val closed = FixedPlan.settle(listOf(a, b), 300.0, java.time.YearMonth.of(2026, 11), zone)
        assertEquals(300.0, closed.sumOf { ShiftMath.fixedCostOf(it) }, 1e-6)
    }

    @Test fun abatido_gravado_na_corrida() {
        val s = Shift(startedAt = 0, trips = listOf(ride(5, 40.0, extra = 33.5), ride(6, 20.0)))
        val back = ShiftCodec.decode(ShiftCodec.encode(s))!!
        assertEquals(33.5, back.trips[0].fixedExtra, 1e-9)
        assertEquals(0.0, back.trips[1].fixedExtra, 1e-9)
        // Corrida sem abatido nem GPS continua com 7 campos (como antes).
        assertEquals(7, ShiftCodec.encode(s).lines().last().split("\t").size)
        // Marcar na jornada: só a corrida certa.
        val marked = Shift(startedAt = 0, trips = listOf(ride(5, 40.0), ride(6, 20.0))).withFixedExtra(6, Platform.UBER, 18.0)
        assertEquals(listOf(0.0, 18.0), marked.trips.map { it.fixedExtra })
    }

    @Test fun saldo_antigo_vira_abatimento_do_mes_ate_o_que_falta() {
        val list = listOf(
            d(40.0, onDay = day - 10, at = 1), // mês anterior (já fechado): fica de fora
            d(30.0, onDay = day, at = 3),
            d(25.0, onDay = day + 1, at = 4),
            d(20.0, onDay = day + 2, at = 5),
        )
        val out = GoalAdvance.fromLegacy(list, from = day - 2, to = day + 5, cap = 50.0)
        assertEquals(listOf(3L to 30.0, 4L to 20.0), out.map { it.rideAt to it.amount })
    }

    @Test fun grava_e_le_de_volta() {
        val book = AdvanceBook(
            diversions = listOf(d(12.5, at = 111), Diversion(222, "INDRIVE", day + 1, 30.0)),
            state = GoalDayState(day + 1, reached = true, refill = true),
        )
        assertEquals(book, AdvanceBook.decode(book.encode()))
        assertEquals(AdvanceBook(), AdvanceBook.decode(null))
        assertEquals(AdvanceBook(), AdvanceBook.decode("lixo"))
        // Linha estragada é ignorada, o resto fica.
        assertEquals(1, AdvanceBook.decode("v1\nd|1|UBER|5|10.00\nd|x|UBER|5|1").diversions.size)
    }
}
