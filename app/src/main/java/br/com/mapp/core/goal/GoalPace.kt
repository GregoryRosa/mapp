package br.com.mapp.core.goal

import br.com.mapp.core.repo.Goals
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import kotlin.math.max
import kotlin.math.min

/**
 * Divisão da meta mensal pelos dias e pelas semanas (seg a dom, como a semana de ganhos da Uber).
 * Cada dia pesa a meta dele ([WeekGoals.goalFor]: a do dia da semana ou a geral); sem metas por dia,
 * todos os dias pesam igual. Dia sem meta, com outras metas por dia definidas, pesa zero (folga).
 */
object GoalPlan {

    /** Algum dia tem meta (geral ou própria)? Sem isso, todos os dias pesam igual. */
    fun hasDayGoals(goals: Goals): Boolean = WeekGoals.valid(goals.daily) != null || WeekGoals.hasOwn(goals)

    /** Peso do dia na divisão da meta e no ritmo. */
    fun weight(goals: Goals, date: LocalDate): Double =
        if (hasDayGoals(goals)) WeekGoals.goalFor(goals, date) ?: 0.0 else 1.0

    /** Parte da meta mensal que cabe em [date] (null = sem meta mensal). */
    fun monthShare(goals: Goals, date: LocalDate): Double? {
        val monthly = WeekGoals.valid(goals.monthly) ?: return null
        val days = daysOf(YearMonth.from(date))
        val total = days.sumOf { weight(goals, it) }
        // Nenhum dia com meta no mês: divide igual.
        return if (total > 0) monthly * weight(goals, date) / total else monthly / days.size
    }

    /**
     * Meta do dia: com meta mensal, a parte dela que cabe no dia ([monthShare] — a mesma conta da
     * semana, pesando as metas de cada dia da semana); sem mensal, a meta do dia ([WeekGoals.goalFor]).
     * null = sem meta. Com metas por dia, dia sem meta própria nem geral pesa zero: fica sem meta.
     */
    fun dayGoal(goals: Goals, date: LocalDate): Double? =
        if (WeekGoals.valid(goals.monthly) != null) monthShare(goals, date)?.takeIf { it > 0 }
        else WeekGoals.goalFor(goals, date)

    /** De onde veio a meta da semana. */
    enum class WeekSource { MONTHLY, DAILY }

    data class WeekGoal(val amount: Double, val source: WeekSource)

    /**
     * Meta da semana que começa na segunda [monday]: soma das partes da meta mensal dos 7 dias (semana
     * que vira o mês soma a parte de cada mês). Sem meta mensal, soma das metas dos dias. null = nenhuma.
     */
    fun weekGoal(goals: Goals, monday: LocalDate): WeekGoal? {
        val days = weekDays(monday)
        if (WeekGoals.valid(goals.monthly) != null) {
            return WeekGoal(days.sumOf { monthShare(goals, it) ?: 0.0 }, WeekSource.MONTHLY)
        }
        val sum = days.sumOf { WeekGoals.goalFor(goals, it) ?: 0.0 }
        return if (sum > 0) WeekGoal(sum, WeekSource.DAILY) else null
    }

    /** Pedaço de uma semana dentro do mês, com a parte da meta mensal. [whole] = semana inteira no mês. */
    data class WeekSlice(val from: LocalDate, val to: LocalDate, val amount: Double) {
        val whole: Boolean get() = from.dayOfWeek == DayOfWeek.MONDAY && to.dayOfWeek == DayOfWeek.SUNDAY
    }

    /** A meta mensal dividida pelas semanas que tocam o mês (só a parte do mês; somam a meta). */
    fun monthWeeks(goals: Goals, month: YearMonth): List<WeekSlice> {
        if (WeekGoals.valid(goals.monthly) == null) return emptyList()
        return daysOf(month)
            .groupBy { mondayOf(it) }
            .map { (_, days) -> WeekSlice(days.first(), days.last(), days.sumOf { monthShare(goals, it) ?: 0.0 }) }
    }

    fun mondayOf(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun weekDays(monday: LocalDate): List<LocalDate> = (0L until 7L).map { monday.plusDays(it) }

    fun daysOf(month: YearMonth): List<LocalDate> = (1..month.lengthOfMonth()).map { month.atDay(it) }
}

/** Previsão da meta de um período no ritmo atual. */
sealed interface GoalForecast {
    /** Meta já batida. */
    data object Reached : GoalForecast

    /** Ainda nada ganho no período para medir o ritmo. */
    data object NoPace : GoalForecast

    /**
     * No ritmo atual a meta fica batida em [date]. [perDay] = lucro médio por **dia rodado** (com custos
     * fixos: já tirando a parte justa deles, [fixedPerDay]), em [workedDays] dias rodados;
     * [grossPerDay] = bruto médio por dia rodado (null sem o bruto).
     */
    data class ReachOn(
        val date: LocalDate,
        val perDay: Double,
        val workedDays: Int,
        val grossPerDay: Double? = null,
        val fixedPerDay: Double = 0.0,
        /** Lucro por dia rodado que fecha a meta certinho nos [daysLeft] dias que faltam (contando hoje). */
        val neededPerDay: Double? = null,
        /** O mesmo em bruto. */
        val neededGrossPerDay: Double? = null,
        val daysLeft: Int = 0,
    ) : GoalForecast

    /**
     * No ritmo atual o período fecha em [projected], faltando [missing]. [perDay] = lucro médio por dia
     * rodado ([workedDays] dias). [neededPerDay] = lucro a mais por dia rodado nos [daysLeft] dias que
     * ainda deve rodar, contando hoje (null sem dias); [neededGrossPerDay] = o mesmo em bruto. [habit] =
     * de onde vêm esses dias: o costume de cada dia da semana, ou todos ([WorkHabit.fromHistory] = false).
     */
    data class Short(
        val projected: Double,
        val missing: Double,
        val perDay: Double,
        val neededPerDay: Double?,
        val daysLeft: Int,
        val workedDays: Int,
        val habit: WorkHabit = WorkHabit.EVERY_DAY,
        val grossPerDay: Double? = null,
        val fixedPerDay: Double = 0.0,
        val neededGrossPerDay: Double? = null,
        /**
         * Fora de alcance: o que precisa por dia passa de [OUT_OF_REACH] vezes o ritmo (ou nem assim
         * fecha) — com custo fixo a pagar, o lucro acima da meta do dia vai para ele.
         */
        val outOfReach: Boolean = false,
    ) : GoalForecast

    companion object {
        /** Precisar de mais que isso vezes o ritmo atual por dia = fora de alcance. */
        const val OUT_OF_REACH = 2.5
    }
}

/**
 * Custos fixos do mês na previsão (correção de 06/12/2026). O lucro líquido de cada dia esconde quanto
 * de fixo já foi pago: com a meta do dia batida, o lucro acima dela vai abater o fixo do mês
 * ([GoalAdvance]) e o dia fica com pouco lucro — mas os dias seguintes, com o fixo pago, ficam com quase
 * todo o lucro. Por isso o ritmo é medido **antes dos fixos** (lucro + fixo pago) e o fixo entra uma vez
 * só: o que já foi pago mais o que ainda falta pagar no mês.
 */
data class PaceFixed(
    /** Fixos já descontados no período (`PeriodTotals.fixedCost`, com o lucro acima da meta abatido). */
    val paid: Double,
    /** Parte de [paid] descontada hoje. */
    val paidToday: Double,
    /** Falta pagar no mês de hoje, agora (nunca negativo). */
    val leftInMonth: Double,
    /** Total de fixos do mês de hoje (`FixedPlan.monthTarget`). */
    val monthTarget: Double,
    /** Total de fixos do mês seguinte (semana que vira o mês). */
    val nextMonthTarget: Double = monthTarget,
    /** Meta do dia: com fixo a pagar, o lucro acima dela abate o fixo do mês ([GoalAdvance]). null = sem meta. */
    val dayGoal: (LocalDate) -> Double? = { null },
)

/**
 * Em que dia, no ritmo atual, a meta do período fica batida. A meta é de **lucro líquido** (o que sobra
 * depois do custo do carro e dos gastos lançados), então os valores podem ser negativos: dia com mais
 * custo que ganho puxa o ritmo para baixo.
 *
 * **O ritmo é por dia rodado** (pedido do dono, 06/12/2026): o lucro do período ÷ os dias em que ele
 * rodou ([worked]) — dia de folga não puxa a média para baixo. Com metas por dia, cada dia rodado pesa a
 * meta dele ([GoalPlan.weight]: sábado de meta R$ 1.000 rende mais que segunda de R$ 250). Os dias que
 * faltam entram pela **chance de rodar** neles ([WorkHabit.chance]: o costume de cada dia da semana; sem
 * histórico, todos os dias).
 *
 * **Com custos fixos** ([PaceFixed]), o ritmo é o lucro antes dos fixos e a previsão simula o mês como o
 * app faz: cada dia paga a sua parte do que falta (o que falta ÷ dias que ainda deve rodar no mês), o
 * lucro acima da meta do dia abate o fixo até ele acabar, e o que sobrar no fim do mês entra no último
 * dia (`FixedPlan.settle`).
 *
 * Hoje ainda está em andamento: rodando ([workingToday]), fecha como um dia rodado normal (ou o que já
 * foi ganho, se passou disso); sem rodar ainda, entra pela chance de rodar hoje. No 1º dia rodado do
 * período, o ritmo é o de hoje.
 */
object GoalPace {

    private const val EPS = 0.005

    /**
     * [days] = dias do período, em ordem; [today] = dia de trabalho; [achieved] = lucro líquido do
     * período até agora, [todayAchieved] = parte dele feita hoje (pode ser negativa: só custo até agora).
     * [worked] = dia antes de hoje em que rodou; [workingToday] = já rodou ou está rodando hoje.
     * [gross]/[todayGross] = bruto do período e de hoje (para o bruto por dia; null = não mostra).
     */
    fun forecast(
        goal: Double,
        achieved: Double,
        todayAchieved: Double,
        days: List<LocalDate>,
        today: LocalDate,
        weight: (LocalDate) -> Double,
        worked: (LocalDate) -> Boolean = { true },
        workingToday: Boolean = true,
        habit: WorkHabit = WorkHabit.EVERY_DAY,
        fixed: PaceFixed? = null,
        gross: Double? = null,
        todayGross: Double = 0.0,
    ): GoalForecast {
        if (achieved >= goal) return GoalForecast.Reached
        val inPeriod = today in days
        // Lucro de hoje (negativo = só custo até agora). O dos dias anteriores é o resto do período.
        // Com fixos, tudo medido antes deles (lucro + fixo pago).
        val margin = achieved + (fixed?.paid ?: 0.0)
        val todayMargin = if (inPeriod) todayAchieved + (fixed?.paidToday ?: 0.0) else 0.0
        val prev = days.filter { it < today && worked(it) }
        val future = days.filter { it > today }
        // Sem peso nenhum (dias sem meta, com metas por dia): todo dia pesa igual.
        val w: (LocalDate) -> Double =
            if (days.sumOf { weight(it).coerceAtLeast(0.0) } > 0) { d -> weight(d).coerceAtLeast(0.0) } else { _ -> 1.0 }
        // Hoje: rodando = dia rodado; senão, a chance de ainda rodar.
        val todayChance = when {
            !inPeriod -> 0.0
            workingToday -> 1.0
            else -> habit.chance(today)
        }

        val prevMargin = (margin - todayMargin).coerceAtLeast(0.0)
        val prevWeight = prev.sumOf(w)
        val ratio: Double
        val perDayMargin: Double
        val workedDays: Int
        val countsToday: Boolean
        // Quanto de hoje ainda vem, em "dias" do ritmo (1 = um dia rodado normal inteiro).
        var todayUnits = 0.0
        if (prevMargin > 0 && prevWeight > 0) {
            val usual = prevMargin / prevWeight
            val todayUsual = usual * (if (inPeriod) w(today) else 0.0)
            if (workingToday && inPeriod && todayMargin >= todayUsual) {
                // Hoje já rendeu o normal: entra no ritmo como dia rodado inteiro.
                val counted = prev + today
                ratio = margin / counted.sumOf(w).coerceAtLeast(1e-9)
                perDayMargin = margin / counted.size
                workedDays = counted.size
                countsToday = true
            } else {
                // Hoje ainda em andamento (ou sem rodar): fecha como um dia rodado normal, pela chance.
                ratio = usual
                perDayMargin = prevMargin / prev.size
                workedDays = prev.size
                countsToday = false
                val expectedToday = todayUsual * todayChance
                if (expectedToday > todayMargin && todayUsual > 0) todayUnits = (expectedToday - todayMargin) / todayUsual
            }
        } else if (margin > 0) {
            // 1º dia rodado com ganho: o ritmo é o dos dias rodados até agora (hoje incluído).
            val counted = prev + listOfNotNull(today.takeIf { inPeriod && (workingToday || todayMargin > 0) })
            val countedWeight = counted.sumOf(w)
            if (counted.isEmpty() || countedWeight <= 0) return GoalForecast.NoPace
            ratio = margin / countedWeight
            perDayMargin = margin / counted.size
            workedDays = counted.size
            countsToday = today in counted
        } else {
            return GoalForecast.NoPace
        }

        val sim = Simulation(achieved, todayAchieved, today, inPeriod, future, w, habit, fixed)
        val projection = sim.run(ratio, todayUnits, todayChance, goal)
        // Parte justa dos fixos por dia rodado no mês (para o lucro médio): total ÷ dias rodados do mês.
        val fixedPerDay = fixed?.let { fairFixedPerDay(it, today, todayChance, worked, habit) } ?: 0.0
        val perDay = perDayMargin - fixedPerDay
        val grossPerDay = gross?.let { (if (countsToday) it else it - todayGross) / workedDays }
        // Dias que ainda deve rodar, contando hoje inteiro (ainda dá para rodar mais): pelo costume.
        val expected = todayChance + future.sumOf { habit.chance(it) }
        val left = if (expected <= 0.0) 0 else Math.round(expected).toInt().coerceAtLeast(1)
        // Quanto precisa a mais por dia rodado (hoje conta como dia inteiro): a mesma simulação.
        val needRatio = if (left > 0) sim.needed(goal, todayChance, ratio) else null
        val avgWeight = (todayChance * (if (inPeriod) w(today) else 0.0) + future.sumOf { w(it) * habit.chance(it) }) /
            expected.coerceAtLeast(1e-9)
        val neededMargin = needRatio?.let { it * avgWeight }
        // Bruto que dá esse lucro antes dos fixos, pela proporção do período.
        val marginRate = gross?.takeIf { it > 0 && margin > 0 }?.let { margin / it }
        val neededGross = if (neededMargin != null && marginRate != null) neededMargin / marginRate else null
        projection.reachedOn?.let {
            return GoalForecast.ReachOn(
                it, perDay, workedDays, grossPerDay, fixedPerDay,
                neededPerDay = neededMargin?.let { m -> m - fixedPerDay },
                neededGrossPerDay = neededGross,
                daysLeft = left,
            )
        }
        return GoalForecast.Short(
            projected = projection.net,
            missing = goal - projection.net,
            perDay = perDay,
            neededPerDay = neededMargin?.let { it - fixedPerDay },
            daysLeft = left,
            workedDays = workedDays,
            habit = habit,
            grossPerDay = grossPerDay,
            fixedPerDay = fixedPerDay,
            neededGrossPerDay = neededGross,
            outOfReach = left > 0 &&
                (neededMargin == null || (perDayMargin > 0 && neededMargin > GoalForecast.Short.OUT_OF_REACH * perDayMargin)),
        )
    }

    /** Fixo do mês ÷ dias rodados do mês (os que já foram + hoje + os que deve rodar). */
    private fun fairFixedPerDay(
        f: PaceFixed,
        today: LocalDate,
        todayChance: Double,
        worked: (LocalDate) -> Boolean,
        habit: WorkHabit,
    ): Double {
        val month = YearMonth.from(today)
        val before = (1 until today.dayOfMonth).count { worked(month.atDay(it)) }
        val after = (today.dayOfMonth + 1..month.lengthOfMonth()).sumOf { habit.chance(month.atDay(it)) }
        val days = before + todayChance + after
        return if (days > 0) f.monthTarget / days else 0.0
    }

    private class Result(val net: Double, val reachedOn: LocalDate?)

    /**
     * Simula o resto do período com um ritmo (lucro antes dos fixos por peso de dia rodado), dia a dia,
     * pela chance de rodar: cada dia paga a sua parte do fixo que falta no mês, o lucro acima da meta do
     * dia abate o fixo até acabar e o que sobrar no fim do mês entra no último dia.
     */
    private class Simulation(
        val achieved: Double,
        val todayAchieved: Double,
        val today: LocalDate,
        val inPeriod: Boolean,
        val future: List<LocalDate>,
        val w: (LocalDate) -> Double,
        val habit: WorkHabit,
        val fixed: PaceFixed?,
    ) {
        /** Chance somada de rodar de [from] até o fim do mês dele. */
        private fun chanceToMonthEnd(from: LocalDate): Double {
            val end = YearMonth.from(from).atEndOfMonth()
            var d = from
            var sum = 0.0
            while (d <= end) { sum += habit.chance(d); d = d.plusDays(1) }
            return sum
        }

        /** Lucro acima da meta do dia que vai para o fixo: até o que falta ([left]). */
        private fun diverted(day: LocalDate, before: Double, gain: Double, left: Double): Double {
            val g = fixed?.dayGoal?.invoke(day) ?: return 0.0
            if (left <= EPS || gain <= 0) return 0.0
            val over = before + gain - maxOf(g, before)
            return min(left, max(0.0, over))
        }

        /**
         * [ratio] = lucro antes dos fixos por peso de dia rodado; [todayUnits] = quanto de hoje ainda
         * vem (em dias rodados); [todayFixed] = parte de hoje no fixo que falta (em dias rodados).
         */
        fun run(ratio: Double, todayUnits: Double, todayFixed: Double, goal: Double): Result {
            var net = achieved
            var reached: LocalDate? = null
            var month = YearMonth.from(today)
            var left = fixed?.leftInMonth ?: 0.0
            if (inPeriod) {
                val share = min(todayUnits, todayFixed).coerceAtLeast(0.0)
                val after = if (today < month.atEndOfMonth()) chanceToMonthEnd(today.plusDays(1)) else 0.0
                val rest = share + after
                val fs = if (rest > 0) left * share / rest else 0.0
                left -= fs
                var gain = ratio * w(today) * todayUnits - fs
                val dv = diverted(today, todayAchieved, gain, left)
                gain -= dv
                left -= dv
                net += gain
                if (today == month.atEndOfMonth() && fixed != null) { net -= left; left = 0.0 }
                if (net >= goal - EPS) reached = today
            }
            for (d in future) {
                if (YearMonth.from(d) != month) {
                    month = YearMonth.from(d)
                    left = if (fixed != null && month == YearMonth.from(today).plusMonths(1)) fixed.nextMonthTarget else 0.0
                }
                val c = habit.chance(d)
                if (c > 0) {
                    val rest = chanceToMonthEnd(d)
                    val fs = if (rest > 0) left / rest else 0.0
                    var gain = ratio * w(d) - fs
                    val dv = diverted(d, 0.0, gain, left - fs)
                    gain -= dv
                    net += c * gain
                    left -= c * (fs + dv)
                }
                // Mês acabou com fixo por pagar: o fechamento põe no último dia rodado.
                if (d == month.atEndOfMonth() && fixed != null) { net -= left; left = 0.0 }
                if (reached == null && net >= goal - EPS) reached = d
            }
            return Result(net, reached)
        }

        /**
         * Lucro antes dos fixos a mais, por peso de dia rodado, para fechar o período na meta, com hoje
         * contando como dia inteiro ([todayChance]). null = não dá (nenhum dia pela frente).
         */
        fun needed(goal: Double, todayChance: Double, hint: Double): Double? {
            fun net(x: Double) = run(x, todayChance, todayChance, goal).net
            if (net(0.0) >= goal) return 0.0
            var hi = max(1.0, hint)
            var guard = 0
            while (net(hi) < goal) {
                hi *= 2
                if (++guard > 40) return null
            }
            var lo = 0.0
            repeat(60) {
                val mid = (lo + hi) / 2
                if (net(mid) >= goal) hi = mid else lo = mid
            }
            return hi
        }
    }
}
