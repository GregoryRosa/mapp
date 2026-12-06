package br.com.mapp.core

import br.com.mapp.core.goal.GoalForecast
import br.com.mapp.core.goal.GoalPace
import br.com.mapp.core.goal.GoalPlan
import br.com.mapp.core.goal.PaceFixed
import br.com.mapp.core.goal.TypicalDay
import br.com.mapp.core.goal.WorkDays
import br.com.mapp.core.goal.WorkHabit
import br.com.mapp.core.model.Platform
import br.com.mapp.core.repo.Goals
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class GoalPaceTest {
    private val eps = 1e-6
    private val nov = YearMonth.of(2026, 11) // 01/11/2026 é domingo; 30/11 é segunda
    private fun d(day: Int) = LocalDate.of(2026, 11, day)
    private val week = GoalPlan.weekDays(d(16)) // seg 16 a dom 22
    private val equal: (LocalDate) -> Double = { 1.0 }

    /** Geral R$ 250, sábado e domingo R$ 1.000. */
    private val weekend = Goals(daily = 250.0, byWeekday = mapOf(6 to 1000.0, 7 to 1000.0))

    // --- Meta mensal dividida pelos dias e semanas ---

    @Test fun meta_mensal_sem_metas_por_dia_divide_igual() {
        val g = Goals(monthly = 6000.0)
        assertEquals(200.0, GoalPlan.monthShare(g, d(5))!!, eps)
        val slices = GoalPlan.monthWeeks(g, nov)
        assertEquals(listOf(200.0, 1400.0, 1400.0, 1400.0, 1400.0, 200.0), slices.map { it.amount })
        assertEquals(6000.0, slices.sumOf { it.amount }, eps)
        assertEquals(d(1), slices.first().to) // só o domingo 01/11
        assertFalse(slices.first().whole)
        assertTrue(slices[1].whole)
        assertEquals(d(30) to d(30), slices.last().from to slices.last().to)
        // Semana inteira em novembro.
        val w = GoalPlan.weekGoal(g, d(16))!!
        assertEquals(1400.0, w.amount, eps)
        assertEquals(GoalPlan.WeekSource.MONTHLY, w.source)
        // Semana que vira o mês: 30/11 com a parte de novembro + 01 a 06/12 com a de dezembro (31 dias).
        assertEquals(200.0 + 6 * 6000.0 / 31, GoalPlan.weekGoal(g, d(30))!!.amount, eps)
    }

    @Test fun meta_mensal_pesa_as_metas_de_cada_dia() {
        val g = weekend.copy(monthly = 7125.0)
        // Novembro/2026: 9 dias de fim de semana (×1.000) e 21 dias úteis (×250) = 14.250 → metade.
        assertEquals(500.0, GoalPlan.monthShare(g, d(21))!!, eps) // sábado
        assertEquals(125.0, GoalPlan.monthShare(g, d(18))!!, eps) // quarta
        assertEquals(5 * 125.0 + 2 * 500.0, GoalPlan.weekGoal(g, d(16))!!.amount, eps)
        assertEquals(7125.0, GoalPlan.monthWeeks(g, nov).sumOf { it.amount }, eps)
        // Só metas por dia (sem mensal): a meta da semana é a soma delas.
        val daily = GoalPlan.weekGoal(weekend, d(16))!!
        assertEquals(5 * 250.0 + 2 * 1000.0, daily.amount, eps)
        assertEquals(GoalPlan.WeekSource.DAILY, daily.source)
        assertNull(GoalPlan.weekGoal(Goals(), d(16)))
        assertTrue(GoalPlan.monthWeeks(weekend, nov).isEmpty())
    }

    @Test fun meta_do_dia_sai_da_meta_mensal() {
        // Com mensal: a parte do dia, igual à semana.
        assertEquals(200.0, GoalPlan.dayGoal(Goals(daily = 250.0, monthly = 6000.0), d(5))!!, eps)
        val g = weekend.copy(monthly = 7125.0)
        assertEquals(500.0, GoalPlan.dayGoal(g, d(21))!!, eps) // sábado
        assertEquals(125.0, GoalPlan.dayGoal(g, d(18))!!, eps) // quarta
        // Os dias da semana somam a meta da semana.
        assertEquals(GoalPlan.weekGoal(g, d(16))!!.amount, week.sumOf { GoalPlan.dayGoal(g, it)!! }, eps)
        // Sem mensal: a meta do dia da semana (ou a geral).
        assertEquals(250.0, GoalPlan.dayGoal(weekend, d(18))!!, eps)
        assertEquals(1000.0, GoalPlan.dayGoal(weekend, d(21))!!, eps)
        assertNull(GoalPlan.dayGoal(Goals(), d(18)))
        // Só o sábado com meta: dia sem meta pesa zero e fica sem meta.
        assertNull(GoalPlan.dayGoal(Goals(monthly = 3000.0, byWeekday = mapOf(6 to 500.0)), d(18)))
    }

    // --- Em que dia bate a meta no ritmo atual ---

    private fun assertReach(date: LocalDate, perDay: Double, workedDays: Int, f: GoalForecast) {
        val r = f as GoalForecast.ReachOn
        assertEquals(date, r.date)
        assertEquals(perDay, r.perDay, eps)
        assertEquals(workedDays, r.workedDays)
    }

    @Test fun mesmo_batendo_diz_quanto_precisa_por_dia() {
        // Seg 300, ter 250, quarta (hoje) 80: para fechar 1.800 certinho, 234 a mais por dia em 5 dias.
        val f = GoalPace.forecast(1800.0, 630.0, 80.0, week, d(18), equal) as GoalForecast.ReachOn
        assertEquals(5, f.daysLeft)
        assertEquals((1800.0 - 630.0) / 5, f.neededPerDay!!, eps)
    }

    @Test fun hoje_em_andamento_fecha_como_um_dia_normal() {
        // Seg 300, ter 250, quarta (hoje) 80 até agora: ritmo 275/dia.
        val f = GoalPace.forecast(1800.0, 630.0, 80.0, week, d(18), equal)
        assertReach(d(22), 275.0, 2, f)
        val short = GoalPace.forecast(2000.0, 630.0, 80.0, week, d(18), equal) as GoalForecast.Short
        assertEquals(1925.0, short.projected, eps) // 550 + 275 × 5
        assertEquals(75.0, short.missing, eps)
        assertEquals(5, short.daysLeft) // hoje + qui a dom
        assertEquals((2000.0 - 630.0) / 5, short.neededPerDay!!, eps)
    }

    @Test fun hoje_ja_rendeu_mais_que_o_normal_entra_no_ritmo() {
        // Seg 300, ter 250, quarta (hoje) já 400: ritmo 950/3.
        val f = GoalPace.forecast(1800.0, 950.0, 400.0, week, d(18), equal)
        assertEquals(d(21), (f as GoalForecast.ReachOn).date)
        assertEquals(950.0 / 3, f.perDay, eps)
        assertEquals(3, f.workedDays)
    }

    @Test fun pode_bater_hoje_mesmo() {
        // Seg a ter 800 por dia; hoje 100 até agora: fecha hoje com 1.600 + 800.
        assertReach(d(18), 800.0, 2, GoalPace.forecast(2200.0, 1700.0, 100.0, week, d(18), equal))
    }

    @Test fun meta_de_lucro_aceita_dia_negativo() {
        // Lucro: seg 300, ter 250, quarta (hoje) −20 (só custo até agora). Antes quebrava (coerceIn).
        assertReach(d(22), 275.0, 2, GoalPace.forecast(1800.0, 530.0, -20.0, week, d(18), equal))
        // Período só com custo: sem ritmo, sem erro.
        assertEquals(GoalForecast.NoPace, GoalPace.forecast(1800.0, -40.0, -40.0, week, d(18), equal))
    }

    @Test fun folga_nao_puxa_a_media_para_baixo() {
        // Seg folga, ter 300, quarta (hoje) 80 até agora: média 300 por dia rodado (não 150).
        val worked = { day: LocalDate -> day != d(16) }
        val f = GoalPace.forecast(2000.0, 380.0, 80.0, week, d(18), equal, worked) as GoalForecast.Short
        assertEquals(300.0, f.perDay, eps)
        assertEquals(1, f.workedDays)
        assertEquals(300.0 + 300.0 * 5, f.projected, eps) // hoje fecha como dia normal + qui a dom
        // Antes (todo dia contava): 150/dia.
        val before = GoalPace.forecast(2000.0, 380.0, 80.0, week, d(18), equal) as GoalForecast.Short
        assertEquals(150.0, before.perDay, eps)
    }

    @Test fun primeiro_dia_rodado_usa_so_os_dias_rodados() {
        // Seg e ter de folga, quarta 300: 300 por dia rodado (antes os dias parados davam 100).
        val worked = { day: LocalDate -> day >= d(18) }
        val f = GoalPace.forecast(1800.0, 300.0, 300.0, week, d(18), equal, worked) as GoalForecast.Short
        assertEquals(300.0, f.perDay, eps)
        assertEquals(1500.0, f.projected, eps) // 300 + 300 × 4
        assertEquals(300.0, f.neededPerDay!!, eps) // 1.500 ÷ 5 dias
        // Dia 1 do mês: o ritmo é o de hoje (200 × 30 = 6.000).
        val month = GoalPlan.daysOf(nov)
        assertReach(d(30), 200.0, 1, GoalPace.forecast(6000.0, 200.0, 200.0, month, d(1), equal))
    }

    @Test fun dias_que_faltam_contam_pelo_costume() {
        // Roda só de segunda a sexta (chance 1), nunca no fim de semana.
        val habit = WorkHabit(DayOfWeek.values().associateWith { if (it.value <= 5) 1.0 else 0.0 }, fromHistory = true)
        // Seg 300, ter 250, quarta (hoje) 80: hoje fecha com 275, qui e sex 275 cada; sáb e dom não rodam.
        val f = GoalPace.forecast(2000.0, 630.0, 80.0, week, d(18), equal, habit = habit) as GoalForecast.Short
        assertEquals(550.0 + 275.0 * 3, f.projected, eps)
        assertEquals(3, f.daysLeft) // hoje, qui e sex
        assertEquals((2000.0 - 630.0) / 3, f.neededPerDay!!, eps)
        assertEquals(5.0, f.habit.daysPerWeek, eps)
        // Ainda não rodou hoje: hoje entra pela chance (quarta = 1, então igual).
        val off = GoalPace.forecast(2000.0, 550.0, 0.0, week, d(18), equal, workingToday = false, habit = habit)
            as GoalForecast.Short
        assertEquals(550.0 + 275.0 * 3, off.projected, eps)
        // Sábado sem rodar ainda e sem costume de rodar sábado: só domingo... que também não roda.
        val sat = GoalPace.forecast(2000.0, 1300.0, 0.0, week, d(21), equal, workingToday = false, habit = habit)
            as GoalForecast.Short
        assertEquals(1300.0, sat.projected, eps)
        assertEquals(0, sat.daysLeft)
        assertNull(sat.neededPerDay)
    }

    @Test fun ritmo_respeita_o_peso_das_metas_por_dia() {
        // Seg e ter 250 cada (o normal), hoje nada: no ritmo, o sábado de R$ 1.000 fecha a meta.
        val w = { day: LocalDate -> GoalPlan.weight(weekend, day) }
        assertReach(d(21), 250.0, 2, GoalPace.forecast(2000.0, 500.0, 0.0, week, d(18), w))
        // Sem pesos (todos zero) divide igual em vez de travar.
        assertReach(d(22), 275.0, 2, GoalPace.forecast(1800.0, 630.0, 80.0, week, d(18), { 0.0 }))
    }

    @Test fun batida_sem_ritmo_e_periodo_ja_acabado() {
        assertEquals(GoalForecast.Reached, GoalPace.forecast(1000.0, 1000.0, 0.0, week, d(18), equal))
        assertEquals(GoalForecast.NoPace, GoalPace.forecast(1000.0, 0.0, 0.0, week, d(18), equal))
        // Segunda 2h da semana seguinte (fora do período): não sobra dia.
        val f = GoalPace.forecast(1800.0, 1000.0, 50.0, week, d(23), equal) as GoalForecast.Short
        assertEquals(1000.0, f.projected, eps)
        assertEquals(0, f.daysLeft)
        assertNull(f.neededPerDay)
    }

    // --- Custos fixos: cada corrida paga a sua parte; meta da semana batida → o resto adianta o fixo ---

    private fun dec(day: Int) = LocalDate.of(2026, 12, day)
    private val december = GoalPlan.daysOf(YearMonth.of(2026, 12))
    private val weekGoal = 3000.0 / 31 * 7
    private val decFixed = PaceFixed(
        paid = 1300.0, paidToday = 325.0, leftInMonth = 700.0, monthTarget = 2000.0,
        weekGoal = { weekGoal }, weekNet = 385.0,
    )

    @Test fun ritmo_antes_dos_fixos_e_data_das_contas_pagas() {
        // Dezembro: rodou dias 1, 2, 4 e hoje (5), R$ 400 de bruto e R$ 360 antes dos fixos por dia; R$ 1.300
        // do fixo de R$ 2.000 já pago: sobraram R$ 140 de lucro no mês.
        val worked = { day: LocalDate -> day in setOf(dec(1), dec(2), dec(4)) }
        val f = GoalPace.forecast(
            3000.0, 140.0, 35.0, december, dec(5), equal, worked,
            fixed = decFixed, gross = 1600.0, todayGross = 400.0,
        ) as GoalForecast.ReachOn
        // Lucro por dia rodado: R$ 360 − R$ 2.000 ÷ 30 dias rodados no mês; as contas acabam no dia 10.
        assertEquals(dec(15), f.date)
        assertEquals(dec(10), f.fixedPaidOn)
        assertEquals(1440.0 + 26 * 360.0 - 2000.0, f.projected, 0.01) // o fixo do mês entra uma vez só
        assertEquals(4, f.workedDays)
        assertEquals(400.0, f.grossPerDay!!, eps)
        assertEquals(2000.0 / 30, f.fixedPerDay, eps)
        assertEquals(360.0 - 2000.0 / 30, f.perDay, eps)
        // Sem os fixos (como era): R$ 35 por dia rodado e "não bate".
        val old = GoalPace.forecast(3000.0, 140.0, 35.0, december, dec(5), equal, worked) as GoalForecast.Short
        assertEquals(35.0, old.perDay, eps)
    }

    @Test fun semana_soma_tudo_ate_bater_a_meta() {
        // Semana seg 30/11 a dom 06/12, hoje sábado 05/12, R$ 385 de lucro: domingo bate a meta da semana
        // (nada vai para o fixo antes disso); passando dela, o resto adianta o fixo do mês.
        val worked = { day: LocalDate -> day in setOf(d(30), dec(1), dec(2), dec(4)) }
        val f = GoalPace.forecast(
            weekGoal, 385.0, 35.0, GoalPlan.weekDays(d(30)), dec(5), equal, worked,
            fixed = decFixed, gross = 2000.0, todayGross = 400.0,
        ) as GoalForecast.ReachOn
        assertEquals(dec(6), f.date)
        assertEquals(weekGoal, f.projected, 0.01)
        assertEquals(2, f.daysLeft)
        assertNull(f.fixedPaidOn)
        // Meta da semana de R$ 3.000 em 2 dias: fora de alcance.
        val far = GoalPace.forecast(
            3000.0, 385.0, 35.0, GoalPlan.weekDays(d(30)), dec(5), equal, worked,
            fixed = decFixed, gross = 2000.0, todayGross = 400.0,
        ) as GoalForecast.Short
        assertTrue(far.outOfReach)
    }

    @Test fun so_o_lucro_acima_da_meta_do_dia_adianta_as_contas() {
        // Com a semana batida, o dia primeiro enche a meta dele; só o que passar dela adianta o fixo do mês.
        val worked = { day: LocalDate -> day in setOf(dec(1), dec(2), dec(4)) }
        fun paidOn(f: GoalForecast) = when (f) {
            is GoalForecast.ReachOn -> f.fixedPaidOn
            is GoalForecast.Short -> f.fixedPaidOn
            else -> null
        }
        val noDayGoal = GoalPace.forecast(
            3000.0, 140.0, 35.0, december, dec(5), equal, worked,
            fixed = decFixed, gross = 1600.0, todayGross = 400.0,
        )
        val withDayGoal = GoalPace.forecast(
            3000.0, 140.0, 35.0, december, dec(5), equal, worked,
            fixed = decFixed.copy(dayGoal = { 300.0 }, todayNet = 35.0), gross = 1600.0, todayGross = 400.0,
        )
        assertEquals(dec(10), paidOn(noDayGoal))
        assertTrue(paidOn(withDayGoal)!! > dec(10))
    }

    @Test fun dia_normal_e_o_ritmo_dos_dias_que_faltam() {
        val worked = { day: LocalDate -> day in setOf(dec(1), dec(2), dec(4)) }
        val normal = TypicalDay(gross = 400.0, margin = 360.0, days = 10, outliers = 2)
        val f = GoalPace.forecast(
            3000.0, 140.0, 35.0, december, dec(5), equal, worked,
            fixed = decFixed.copy(leftInMonth = 3000.0, monthTarget = 5000.0), gross = 1600.0, todayGross = 400.0,
            typical = normal,
        ) as GoalForecast.ReachOn
        assertEquals(dec(22), f.date)
        assertEquals(dec(18), f.fixedPaidOn)
        assertEquals(400.0, f.grossPerDay!!, eps) // "seu normal"
        // Bruto por dia que fecha a meta certinho, na proporção do dia normal (360 de 400).
        assertEquals(241.15, f.neededGrossPerDay!!, 0.01)
    }

    // --- Dias rodados e costume ---

    private fun shift(day: Int, km: Double, finished: Boolean = false): Shift {
        val start = d(day).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val trips = if (finished) listOf(ShiftTrip(atMillis = start, platform = Platform.UBER, category = null, price = 20.0, pickupKm = null, tripKm = null)) else emptyList()
        return Shift(startedAt = start, gpsKm = km, trips = trips, endedAt = start + 3_600_000)
    }

    private val zone = ZoneId.of("America/Sao_Paulo")

    @Test fun dia_rodado_precisa_de_km_ou_corrida() {
        val worked = WorkDays.of(listOf(shift(16, 120.0), shift(17, 0.3), shift(18, 0.0, finished = true)), zone)
        assertEquals(setOf(d(16), d(18)), worked)
    }

    @Test fun costume_pelo_dia_da_semana() {
        // 4 semanas (02/11 a 29/11) rodando de seg a sex, folga sáb e dom.
        val worked = (2..29).map { d(it) }.filter { it.dayOfWeek.value <= 5 }.toSet()
        val habit = WorkDays.habit(worked, d(30))
        assertTrue(habit.fromHistory)
        val rate = 20.0 / 28
        assertEquals((4 + rate) / 5, habit.chance(d(30)), eps) // segunda: rodou as 4
        assertEquals(rate / 5, habit.chance(LocalDate.of(2026, 12, 5)), eps) // sábado: nenhuma
        assertTrue(habit.daysPerWeek in 4.5..5.5)
        // Pouco histórico: roda todos os dias.
        val few = WorkDays.habit(setOf(d(25), d(26)), d(30))
        assertFalse(few.fromHistory)
        assertEquals(1.0, few.chance(d(30)), eps)
        assertEquals(WorkHabit.EVERY_DAY, WorkDays.habit(emptySet(), d(30)))
    }
}
