package br.com.mapp.core.goal

import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftMath
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth

/** Um dia rodado: bruto, o que sobra dele depois do desgaste dos km (antes dos custos fixos) e as horas. */
data class WorkedDay(val date: LocalDate, val gross: Double, val margin: Double, val hours: Double = 0.0)

/**
 * O dia de trabalho normal: médias dos dias rodados que **não** ficaram fora da curva. [days] = dias que
 * entraram na média; [outliers] = dias fora da curva (bem acima ou bem abaixo do normal) que ficaram de fora.
 */
data class TypicalDay(
    val gross: Double,
    val margin: Double,
    val days: Int,
    val outliers: Int,
    val hours: Double = 0.0,
    /** Os dias fora da curva (data e bruto), para mostrar quais foram — o (?) do 🚩 Metas. */
    val outlierDays: List<WorkedDay> = emptyList(),
    /** Mediana do bruto: fora da curva = abaixo de [low] ou acima de [high]. */
    val median: Double = gross,
) {
    val low: Double get() = median * TypicalDays.LOW
    val high: Double get() = median * TypicalDays.HIGH

    /** O dia fora da curva ficou acima do normal (folga não marcada?) — senão, abaixo (dia curto). */
    fun isHigh(day: WorkedDay): Boolean = day.gross > high
}

/**
 * A meta do mês cabe num **mês típico** (do zero, só com o dia normal)? [possible] = lucro líquido que o dia
 * normal dá no mês ([TypicalDay.margin] × [workDays] − [expenses] − [fixed]); [neededGross] = bruto por dia
 * rodado que a meta pede.
 */
data class MonthGoalCheck(
    val goal: Double,
    val typical: TypicalDay,
    val workDays: Double,
    val fixed: Double,
    val possible: Double,
    val neededGross: Double,
    /** Com folgas do outro emprego: bruto por folga que a meta pede (null sem folgas). */
    val neededGrossOff: Double? = null,
    /** Gastos lançados esperados no mês (média por dia rodado × dias rodados, folgas incluídas). */
    val expenses: Double = 0.0,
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
                WorkedDay(date, gross, gross - wear, sums.sumOf { it.hours })
            }
            .sortedBy { it.date }
    }

    /** Dia normal: média dos dias com bruto entre [LOW] e [HIGH] vezes a mediana. null = menos de [minDays]. */
    fun of(days: List<WorkedDay>, minDays: Int = MIN_DAYS): TypicalDay? {
        val withRides = days.filter { it.gross > 0 }
        if (withRides.size < minDays || withRides.isEmpty()) return null
        val median = median(withRides.map { it.gross })
        val kept = withRides.filter { it.gross >= median * LOW && it.gross <= median * HIGH }
        if (kept.isEmpty()) return null
        return TypicalDay(
            gross = kept.sumOf { it.gross } / kept.size,
            margin = kept.sumOf { it.margin } / kept.size,
            days = kept.size,
            outliers = withRides.size - kept.size,
            hours = kept.sumOf { it.hours } / kept.size,
            outlierDays = withRides.filter { it !in kept },
            median = median,
        )
    }

    /**
     * Confere a meta mensal [goal] (lucro líquido) com um mês típico: [workDays] dias rodados no mês (pelo
     * costume), [fixed] de custo fixo do mês e [expensePerDay] de gastos lançados por dia rodado (correção de
     * 07/12/2026: a meta é do lucro depois dos gastos lançados, e a conta deixava eles de fora). Bruto por dia
     * que a meta pede = (meta + fixo + gastos) ÷ sobra do mês, na proporção bruto/sobra do dia normal.
     */
    fun check(
        goal: Double,
        typical: TypicalDay,
        workDays: Double,
        fixed: Double,
        off: TypicalDay? = null,
        offDays: Double = 0.0,
        expensePerDay: Double = 0.0,
    ): MonthGoalCheck {
        // Com folgas do outro emprego: [offDays] folgas rodadas no mês, cada uma rendendo o dia de folga [off].
        val base = typical.margin * workDays + (off?.margin ?: 0.0) * offDays
        val expenses = expensePerDay.coerceAtLeast(0.0) * (workDays + if (off != null) offDays else 0.0)
        val possible = base - expenses - fixed
        // Quantas vezes o dia normal (comum e folga juntos) a meta pede.
        val k = if (base > 0) (goal + fixed + expenses) / base else Double.POSITIVE_INFINITY
        val neededGross = if (typical.margin > 0) k * typical.gross else Double.POSITIVE_INFINITY
        val neededOff = off?.takeIf { offDays > 0 }?.let { k * it.gross }
        return MonthGoalCheck(goal, typical, workDays, fixed, possible, neededGross, neededOff, expenses)
    }

    /**
     * Gastos lançados por dia rodado: os gastos (combustível, alimentação…) dos últimos [WINDOW_DAYS] antes de
     * [today] ÷ dias rodados nesse tempo ([worked], a regra de [WorkDays.of]). 0 sem dia rodado.
     */
    fun expensePerDay(entries: List<FinanceEntry>, worked: Set<LocalDate>, today: LocalDate, zone: ZoneId): Double {
        val from = today.minusDays(WINDOW_DAYS)
        val days = worked.count { it >= from && it < today }
        if (days == 0) return 0.0
        val spent = entries
            .filter { it.kind == EntryKind.EXPENSE }
            .filter { Instant.ofEpochMilli(it.atMillis).atZone(zone).toLocalDate().let { d -> d >= from && d < today } }
            .sumOf { it.amount }
        return spent / days
    }

    /** Dias rodados que se espera no mês, pelo costume de cada dia da semana ([exclude] = folgas, à parte). */
    fun workDaysIn(month: YearMonth, habit: WorkHabit, exclude: (LocalDate) -> Boolean = { false }): Double =
        GoalPlan.daysOf(month).filterNot(exclude).sumOf { habit.chance(it) }

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }
}
