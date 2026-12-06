package br.com.mapp.core

import br.com.mapp.core.goal.GoalForecast
import br.com.mapp.core.goal.GoalPace
import br.com.mapp.core.goal.GoalPlan
import br.com.mapp.core.goal.Routine
import br.com.mapp.core.goal.RoutineOutlook
import br.com.mapp.core.goal.RoutineProfile
import br.com.mapp.core.goal.Routines
import br.com.mapp.core.goal.TypicalDay
import br.com.mapp.core.goal.TypicalDays
import br.com.mapp.core.goal.WorkHabit
import br.com.mapp.core.goal.WorkedDay
import br.com.mapp.core.repo.Goals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

class RoutineTest {
    private val eps = 1e-6
    private fun dec(day: Int) = LocalDate.of(2026, 12, day)
    private fun nov(day: Int) = LocalDate.of(2026, 11, day)

    @Test fun guarda_e_le_a_rotina() {
        val r = Routine(otherJob = true, offDays = setOf(dec(5), dec(6), dec(9)), askOffDay = false)
        assertEquals(r, Routine.decode(r.encode()))
        assertEquals(Routine(), Routine.decode("lixo"))
        assertTrue(r.isOff(dec(9)))
        assertFalse(r.copy(otherJob = false).isOff(dec(9))) // só Uber: nada é folga
        assertFalse(r.toggle(dec(9)).isOff(dec(9)))
        // Folga velha sai; as que vêm ficam.
        assertEquals(setOf(dec(9)), r.copy(offDays = setOf(LocalDate.of(2026, 1, 2), dec(9))).pruned(dec(7)).offDays)
    }

    @Test fun dia_comum_e_dia_de_folga_com_medias_proprias() {
        // 6 dias comuns de R$ 250 (6 h), 3 folgas rodadas de R$ 600 (11 h) e 1 folga de descanso (26/11).
        val common = (10..15).map { WorkedDay(nov(it), 250.0, 230.0, 6.0) }
        val off = listOf(20, 21, 27).map { WorkedDay(nov(it), 600.0, 552.0, 11.0) }
        val routine = Routine(otherJob = true, offDays = setOf(nov(20), nov(21), nov(26), nov(27)))
        val worked = (common + off).map { it.date }.toSet()
        val p = Routines.profile(common + off, routine, dec(1), worked)
        assertEquals(250.0, p.common!!.gross, eps)
        assertEquals(6.0, p.common!!.hours, eps)
        assertEquals(600.0, p.off!!.gross, eps)
        assertEquals(11.0, p.off!!.hours, eps)
        assertEquals(0.75, p.offWorkRate, eps) // rodou em 3 de 4 folgas
        assertEquals(2.4, p.offFactor, eps)
        // Só Uber: tudo é dia comum (as folgas viram fora da curva).
        val only = Routines.profile(common + off, routine.copy(otherJob = false), dec(1), worked)
        assertNull(only.off)
        assertEquals(250.0, only.common!!.gross, eps)
    }

    @Test fun meta_mensal_pesa_mais_nas_folgas() {
        val goals = Goals(monthly = 3000.0)
        val routine = Routine(otherJob = true, offDays = setOf(dec(9), dec(10), dec(20), dec(26), dec(27)))
        val profile = Routines.profile(
            (10..15).map { WorkedDay(nov(it), 250.0, 230.0) } + listOf(20, 21).map { WorkedDay(nov(it), 600.0, 552.0) },
            routine.copy(offDays = routine.offDays + nov(20) + nov(21)), dec(1), emptySet(),
        )
        val factor = Routines.factor(routine, profile)
        // 26 dias comuns + 5 folgas × 2,4 = 38 partes.
        assertEquals(3000.0 / 38, GoalPlan.dayGoal(goals, dec(8), factor)!!, eps)
        assertEquals(3000.0 / 38 * 2.4, GoalPlan.dayGoal(goals, dec(9), factor)!!, eps)
        // Sem rotina, igual para todos.
        assertEquals(3000.0 / 31, GoalPlan.dayGoal(goals, dec(9))!!, eps)
    }

    @Test fun previsao_separa_dias_comuns_e_folgas() {
        val off = setOf(dec(9), dec(10), dec(20), dec(26), dec(27))
        val weight = { d: LocalDate -> if (d in off) 2.4 else 1.0 }
        val f = GoalPace.forecast(
            3000.0, 0.0, 0.0, GoalPlan.daysOf(YearMonth.of(2026, 12)), dec(7), weight,
            typical = TypicalDay(250.0, 230.0, 10, 0),
            routine = RoutineOutlook({ it in off }, TypicalDay(600.0, 552.0, 3, 0), 1.0),
        ) as GoalForecast.ReachOn
        assertEquals(5, f.offDaysLeft)
        assertEquals(20, f.commonDaysLeft) // hoje + 19 dias comuns
        // Para fechar certinho: 3.000 ÷ (20 dias comuns + 5 folgas × 2,4) por dia comum, a folga 2,4 vezes.
        assertEquals(3000.0 / 32 / 0.92, f.neededGrossPerDay!!, 0.01)
        assertEquals(2.4, f.neededGrossOffDay!! / f.neededGrossPerDay!!, 0.001)
    }

    @Test fun conferencia_da_meta_com_folgas() {
        val common = TypicalDay(250.0, 230.0, 10, 0)
        val off = TypicalDay(600.0, 552.0, 3, 0)
        // 22 dias comuns e 4 folgas: 22 × 230 + 4 × 552 − 2.000 de fixo.
        val c = TypicalDays.check(3000.0, common, 22.0, 2000.0, off, 4.0)
        assertEquals(22 * 230.0 + 4 * 552.0 - 2000.0, c.possible, eps)
        assertTrue(c.fits)
        assertEquals(2.4, c.neededGrossOff!! / c.neededGross, eps)
    }

    @Test fun pergunta_se_hoje_foi_folga() {
        val r = Routine(otherJob = true)
        assertTrue(Routines.shouldAsk(r, dec(7), 10.0, 6.0, null))
        assertFalse(Routines.shouldAsk(r, dec(7), 10.0, 6.0, dec(7))) // já perguntou hoje
        assertFalse(Routines.shouldAsk(r, dec(7), 8.0, 6.0, null)) // pouco tempo
        assertFalse(Routines.shouldAsk(r, dec(7), 10.0, 8.0, null)) // dia comum já é longo
        assertFalse(Routines.shouldAsk(r.withOff(dec(7), true), dec(7), 10.0, 6.0, null)) // já é folga
        assertFalse(Routines.shouldAsk(r.copy(askOffDay = false), dec(7), 10.0, 6.0, null))
        assertFalse(Routines.shouldAsk(Routine(), dec(7), 12.0, 6.0, null)) // só Uber
    }

    @Test fun meta_mensal_so_pelos_dias_que_costuma_rodar() {
        // Roda de segunda a sexta e quase nunca no fim de semana; folga do outro emprego no sáb 12/12, com
        // chance de 50% de rodar nela e peso 2. Dezembro/2026: 23 dias de seg a sex + 8 de fim de semana.
        val weekdays = DayOfWeek.values().associateWith { if (it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY) 0.0 else 1.0 }
        val profile = RoutineProfile(null, null, offWorkRate = 0.5, offFactor = 2.0, habit = WorkHabit(weekdays, fromHistory = true))
        val routine = Routine(otherJob = true, offDays = setOf(dec(12)))
        val factor = Routines.factor(routine, profile)
        val chance = Routines.chance(routine, profile)
        val goals = Goals(monthly = 2400.0)
        // 23 dias × 1 + folga 2 × 0,5 = 24 partes: R$ 100 por dia rodado.
        assertEquals(100.0, GoalPlan.unitGoal(goals, YearMonth.of(2026, 12), factor, chance)!!, eps)
        assertEquals(100.0, GoalPlan.dayGoal(goals, dec(8), factor, chance)!!, eps)
        assertEquals(200.0, GoalPlan.dayGoal(goals, dec(12), factor, chance)!!, eps) // folga
        assertEquals(100.0, GoalPlan.dayGoal(goals, dec(13), factor, chance)!!, eps) // domingo, se rodar
        assertEquals(0.0, GoalPlan.monthShare(goals, dec(13), factor, chance)!!, eps)
        // Semana 07–13/12: 5 dias × 100 + folga 200 × 0,5.
        assertEquals(600.0, GoalPlan.weekGoal(goals, dec(7), factor, chance)!!.amount, eps)
        assertEquals(2400.0, GoalPlan.monthWeeks(goals, YearMonth.of(2026, 12), factor, chance).sumOf { it.amount }, eps)
    }
}
