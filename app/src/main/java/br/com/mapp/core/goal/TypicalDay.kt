package br.com.mapp.core.goal

import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftMath
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth

/** Um dia rodado: bruto e o que sobra dele depois do desgaste dos km (antes dos custos fixos). */
data class WorkedDay(val date: LocalDate, val gross: Double, val margin: Double)

/**
 * O dia de trabalho normal: médias dos dias rodados que **não** ficaram fora da curva. [days] = dias que
 * entraram na média; [outliers] = dias fora da curva (bem acima ou bem abaixo do normal) que ficaram de fora.
 */
data class TypicalDay(val gross: Double, val margin: Double, val days: Int, val outliers: Int)

/**
 * A meta do mês cabe no dia normal? [possible] = lucro líquido que o dia normal dá no mês ([TypicalDay.margin]
 * × [workDays] − [fixed]); [neededGross] = bruto por dia rodado que a meta pede.
 */
data class MonthGoalCheck(
    val goal: Double,
    val typical: TypicalDay,
    val workDays: Double,
    val fixed: Double,
    val possible: Double,
    val neededGross: Double,
) {
    val fits: Boolean get() = possible >= goal - 0.005
}

/**
 * Dia normal (pedido do dono, 06/12/2026): para conferir se a meta mensal que ele digita é possível, a
 * média do que ele faz por dia **sem os dias fora da curva** — o dia de folga do outro trabalho em que roda
 * o dia todo (R$ 600 quando o normal é R$ 250) ou o dia em que rodou só uma hora não puxam a média.
 */
object TypicalDays {
    /** Dias rodados olhados: os últimos 30, sem hoje (ainda em andamento). */
    const val WINDOW_DAYS = 30L
    /** Menos dias rodados que isso: pouco para dizer o que é normal. */
    const val MIN_DAYS = 5
    /** Fora da curva: bruto abaixo da metade do normal (mediana)… */
    const val LOW = 0.5
    /** …ou 50% acima dele. */
    const val HIGH = 1.5

    /**
     * Dias rodados nos últimos [WINDOW_DAYS] antes de [today] (dia em que a jornada começou, a regra de
     * [WorkDays.of]): bruto das corridas finalizadas e o que sobra depois do desgaste (R$/km gravado em cada
     * jornada, ou [costPerKm]). Jornadas do mesmo dia somam.
     */
    fun days(shifts: List<Shift>, costPerKm: Double, today: LocalDate, zone: ZoneId, now: Long): List<WorkedDay> {
        val from = today.minusDays(WINDOW_DAYS)
        val worked = WorkDays.of(shifts, zone)
        return shifts
            .groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
            .filterKeys { it >= from && it < today && it in worked }
            .map { (date, list) ->
                val sums = list.map { ShiftMath.summary(it, costPerKm, now) }
                val gross = sums.sumOf { it.revenue }
                val wear = sums.sumOf { it.cost - it.fixedCost }
                WorkedDay(date, gross, gross - wear)
            }
            .sortedBy { it.date }
    }

    /** Dia normal: média dos dias com bruto entre [LOW] e [HIGH] vezes a mediana. null = menos de [MIN_DAYS]. */
    fun of(days: List<WorkedDay>): TypicalDay? {
        val withRides = days.filter { it.gross > 0 }
        if (withRides.size < MIN_DAYS) return null
        val median = median(withRides.map { it.gross })
        val kept = withRides.filter { it.gross >= median * LOW && it.gross <= median * HIGH }
        if (kept.isEmpty()) return null
        return TypicalDay(
            gross = kept.sumOf { it.gross } / kept.size,
            margin = kept.sumOf { it.margin } / kept.size,
            days = kept.size,
            outliers = withRides.size - kept.size,
        )
    }

    /**
     * Confere a meta mensal [goal] (lucro líquido) com o dia normal: [workDays] dias rodados no mês (pelo
     * costume) e [fixed] de custo fixo do mês. Bruto por dia que a meta pede = (meta + fixo) ÷ dias, na
     * proporção bruto/sobra do dia normal.
     */
    fun check(goal: Double, typical: TypicalDay, workDays: Double, fixed: Double): MonthGoalCheck {
        val possible = typical.margin * workDays - fixed
        val neededMargin = if (workDays > 0) (goal + fixed) / workDays else Double.POSITIVE_INFINITY
        val rate = if (typical.gross > 0 && typical.margin > 0) typical.margin / typical.gross else 1.0
        return MonthGoalCheck(goal, typical, workDays, fixed, possible, neededMargin / rate)
    }

    /** Dias rodados que se espera no mês, pelo costume de cada dia da semana. */
    fun workDaysIn(month: YearMonth, habit: WorkHabit): Double = GoalPlan.daysOf(month).sumOf { habit.chance(it) }

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }
}
