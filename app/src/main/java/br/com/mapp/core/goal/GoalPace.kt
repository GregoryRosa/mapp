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
 * Só os dias que você costuma rodar levam parte da meta (pela chance de rodar em cada um); a folga do
 * outro emprego pesa mais. Metas por dia antigas ([WeekGoals.goalFor]) ainda viram o peso de cada dia.
 */
object GoalPlan {

    /** Algum dia tem meta (geral ou própria)? Sem isso, todos os dias pesam igual. */
    fun hasDayGoals(goals: Goals): Boolean = WeekGoals.valid(goals.daily) != null || WeekGoals.hasOwn(goals)

    /** Sem rotina: todo dia pesa 1 na divisão da meta mensal. */
    val NO_FACTOR: (LocalDate) -> Double = { 1.0 }

    /**
     * Peso do dia na divisão da meta e no ritmo. [factor] = peso da rotina (`Routines.factor`: folga do
     * outro emprego rende mais e leva uma parte maior da meta mensal; dia comum = 1).
     */
    fun weight(goals: Goals, date: LocalDate, factor: (LocalDate) -> Double = NO_FACTOR): Double =
        (if (hasDayGoals(goals)) WeekGoals.goalFor(goals, date) ?: 0.0 else 1.0) * factor(date)

    /** Sem costume: todo dia conta como dia rodado na divisão da meta mensal. */
    val ALWAYS: (LocalDate) -> Double = { 1.0 }

    /**
     * Meta de um dia rodado de peso 1 no mês (null = sem meta mensal): a meta mensal dividida pelos dias
     * que você **costuma rodar** — cada dia conta pela chance de rodar nele ([chance]: `Routines.chance`,
     * o costume de cada dia da semana; folga do outro emprego pela chance de rodar na folga) e pelo peso.
     * Pedido do dono, 06/12/2026: dia em que quase nunca roda não leva parte da meta.
     */
    fun unitGoal(
        goals: Goals,
        month: YearMonth,
        factor: (LocalDate) -> Double = NO_FACTOR,
        chance: (LocalDate) -> Double = ALWAYS,
    ): Double? {
        val monthly = WeekGoals.valid(goals.monthly) ?: return null
        val days = daysOf(month)
        val total = days.sumOf { weight(goals, it, factor) * chance(it) }
        // Nenhum dia com peso no mês: divide igual.
        return if (total > 0) monthly / total else null
    }

    /**
     * Parte da meta mensal que se espera em [date] (null = sem meta mensal): meta do dia rodado × chance de
     * rodar nele. Somadas pelos dias do mês dão a meta mensal — é o que vai para a meta da semana.
     */
    fun monthShare(
        goals: Goals,
        date: LocalDate,
        factor: (LocalDate) -> Double = NO_FACTOR,
        chance: (LocalDate) -> Double = ALWAYS,
    ): Double? {
        val monthly = WeekGoals.valid(goals.monthly) ?: return null
        val month = YearMonth.from(date)
        val unit = unitGoal(goals, month, factor, chance) ?: return monthly / month.lengthOfMonth()
        return unit * weight(goals, date, factor) * chance(date)
    }

    /**
     * Meta do dia: com meta mensal, quanto o dia precisa dar **se você rodar nele** ([unitGoal] × peso do
     * dia: folga do outro emprego leva mais); sem mensal, a meta do dia ([WeekGoals.goalFor]). null = sem
     * meta. Com metas por dia, dia sem meta própria nem geral pesa zero: fica sem meta.
     */
    fun dayGoal(
        goals: Goals,
        date: LocalDate,
        factor: (LocalDate) -> Double = NO_FACTOR,
        chance: (LocalDate) -> Double = ALWAYS,
    ): Double? {
        val monthly = WeekGoals.valid(goals.monthly) ?: return WeekGoals.goalFor(goals, date)
        val month = YearMonth.from(date)
        val unit = unitGoal(goals, month, factor, chance) ?: return monthly / month.lengthOfMonth()
        return (unit * weight(goals, date, factor)).takeIf { it > 0 }
    }

    /** De onde veio a meta da semana. */
    enum class WeekSource { MONTHLY, DAILY }

    data class WeekGoal(val amount: Double, val source: WeekSource)

    /**
     * Meta da semana que começa na segunda [monday]: soma das partes da meta mensal dos 7 dias (semana
     * que vira o mês soma a parte de cada mês). Sem meta mensal, soma das metas dos dias. null = nenhuma.
     */
    fun weekGoal(
        goals: Goals,
        monday: LocalDate,
        factor: (LocalDate) -> Double = NO_FACTOR,
        chance: (LocalDate) -> Double = ALWAYS,
    ): WeekGoal? {
        val days = weekDays(monday)
        if (WeekGoals.valid(goals.monthly) != null) {
            return WeekGoal(days.sumOf { monthShare(goals, it, factor, chance) ?: 0.0 }, WeekSource.MONTHLY)
        }
        val sum = days.sumOf { WeekGoals.goalFor(goals, it) ?: 0.0 }
        return if (sum > 0) WeekGoal(sum, WeekSource.DAILY) else null
    }

    /** Pedaço de uma semana dentro do mês, com a parte da meta mensal. [whole] = semana inteira no mês. */
    data class WeekSlice(val from: LocalDate, val to: LocalDate, val amount: Double) {
        val whole: Boolean get() = from.dayOfWeek == DayOfWeek.MONDAY && to.dayOfWeek == DayOfWeek.SUNDAY
    }

    /** A meta mensal dividida pelas semanas que tocam o mês (só a parte do mês; somam a meta). */
    fun monthWeeks(
        goals: Goals,
        month: YearMonth,
        factor: (LocalDate) -> Double = NO_FACTOR,
        chance: (LocalDate) -> Double = ALWAYS,
    ): List<WeekSlice> {
        if (WeekGoals.valid(goals.monthly) == null) return emptyList()
        return daysOf(month)
            .groupBy { mondayOf(it) }
            .map { (_, days) -> WeekSlice(days.first(), days.last(), days.sumOf { monthShare(goals, it, factor, chance) ?: 0.0 }) }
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
        /** Lucro do período no fim, no ritmo. */
        val projected: Double = 0.0,
        /** Dia em que as contas (custo fixo) do mês de hoje ficam pagas no ritmo; null = já pagas ou sem fixo. */
        val fixedPaidOn: LocalDate? = null,
        /** O único dia de trabalho que falta é hoje. */
        val onlyToday: Boolean = false,
        /** Com folgas do outro emprego: bruto por folga que fecha a meta e quantas folgas/dias comuns faltam. */
        val neededGrossOffDay: Double? = null,
        val offDaysLeft: Int = 0,
        val commonDaysLeft: Int = 0,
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
         * fecha).
         */
        val outOfReach: Boolean = false,
        /** Dia em que as contas (custo fixo) do mês de hoje ficam pagas no ritmo; null = já pagas ou sem fixo. */
        val fixedPaidOn: LocalDate? = null,
        /** O único dia de trabalho que falta é hoje. */
        val onlyToday: Boolean = false,
        /** Com folgas do outro emprego: bruto por folga que fecha a meta e quantas folgas/dias comuns faltam. */
        val neededGrossOffDay: Double? = null,
        val offDaysLeft: Int = 0,
        val commonDaysLeft: Int = 0,
    ) : GoalForecast

    companion object {
        /** Precisar de mais que isso vezes o ritmo atual por dia = fora de alcance. */
        const val OUT_OF_REACH = 2.5
    }
}

/**
 * Custos fixos do mês na previsão. Cada dia paga primeiro a sua parte do fixo (`FixedPlan.fill`) e, com as
 * **metas do dia e da semana** batidas, o lucro acima da meta do dia adianta o fixo que falta no mês
 * ([GoalAdvance], pedido do dono em 06/12/2026: custos do dia → dia → semana → mês, contas pagas primeiro). O lucro líquido esconde quanto de fixo já foi
 * pago, então o ritmo é medido **antes dos fixos** (lucro + fixo pago) e o fixo entra uma vez só: o que
 * já foi pago mais o que ainda falta pagar no mês.
 */
data class PaceFixed(
    /** Fixos já descontados no período (`PeriodTotals.fixedCost`, com o lucro adiantado). */
    val paid: Double,
    /** Parte de [paid] descontada hoje. */
    val paidToday: Double,
    /** Falta pagar no mês de hoje, agora (nunca negativo). */
    val leftInMonth: Double,
    /** Total de fixos do mês de hoje (`FixedPlan.monthTarget`). */
    val monthTarget: Double,
    /** Total de fixos do mês seguinte (semana que vira o mês). */
    val nextMonthTarget: Double = monthTarget,
    /** Meta de cada semana (pela segunda): batida, o lucro acima dela adianta o fixo. null = sem meta. */
    val weekGoal: (LocalDate) -> Double? = { null },
    /** Lucro líquido da semana de hoje até agora. */
    val weekNet: Double = 0.0,
    /** Meta de cada dia: com a semana batida, só o lucro acima dela adianta o fixo. null = sem meta do dia. */
    val dayGoal: (LocalDate) -> Double? = { null },
    /** Lucro líquido de hoje até agora. */
    val todayNet: Double = 0.0,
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
 * app faz: cada dia paga primeiro a sua parte do que falta (o que falta ÷ dias que ainda deve rodar no
 * mês), com as metas do dia e da semana batidas o lucro acima da meta do dia abate o fixo até ele acabar,
 * e o que sobrar no fim do mês entra no último dia (`FixedPlan.settle`).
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
        typical: TypicalDay? = null,
        routine: RoutineOutlook? = null,
    ): GoalForecast {
        if (achieved >= goal) return GoalForecast.Reached
        // Folga marcada do outro emprego: chance de rodar nela; dia comum: o costume.
        val isOff: (LocalDate) -> Boolean = routine?.isOff ?: { _: LocalDate -> false }
        val chance: (LocalDate) -> Double = { d -> if (routine != null && isOff(d)) routine.offChance else habit.chance(d) }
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
            else -> chance(today)
        }
        val normal = typical?.takeIf { it.margin > 0 }

        val prevMargin = (margin - todayMargin).coerceAtLeast(0.0)
        val prevWeight = prev.sumOf(w)
        var ratio = 0.0
        var perDayMargin = 0.0
        var workedDays = prev.size
        var countsToday = false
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
                val expectedToday = todayUsual * todayChance
                if (expectedToday > todayMargin && todayUsual > 0) todayUnits = (expectedToday - todayMargin) / todayUsual
            }
        } else if (margin > 0) {
            // 1º dia rodado com ganho: o ritmo é o dos dias rodados até agora (hoje incluído).
            val counted = prev + listOfNotNull(today.takeIf { inPeriod && (workingToday || todayMargin > 0) })
            val countedWeight = counted.sumOf(w)
            if ((counted.isEmpty() || countedWeight <= 0) && normal == null) return GoalForecast.NoPace
            if (counted.isNotEmpty() && countedWeight > 0) {
                ratio = margin / countedWeight
                perDayMargin = margin / counted.size
                workedDays = counted.size
                countsToday = today in counted
            }
        } else if (normal == null) {
            return GoalForecast.NoPace
        }
        // Dia normal (média sem os dias fora da curva, `TypicalDays`): é ele o ritmo dos dias que faltam.
        // Com folgas, o peso médio é o dos dias comuns: a folga rende o peso dela (`Routines.factor`) a mais.
        val commonDays = days.filterNot(isOff).ifEmpty { days }
        val meanCommonW = commonDays.map(w).average().takeIf { it > 0 } ?: 1.0
        if (normal != null) {
            val meanW = meanCommonW
            ratio = normal.margin / meanW
            perDayMargin = normal.margin
            todayUnits = 0.0
            if (inPeriod) {
                val todayNormal = ratio * w(today)
                val expectedToday = todayNormal * todayChance
                if (todayNormal > 0 && expectedToday > todayMargin) todayUnits = (expectedToday - todayMargin) / todayNormal
            }
        }

        val sim = Simulation(achieved, today, inPeriod, future, w, chance, fixed)
        val projection = sim.run(ratio, todayUnits, todayChance, goal)
        // Parte justa dos fixos por dia rodado no mês (para o lucro médio): total ÷ dias rodados do mês.
        val fixedPerDay = fixed?.let { fairFixedPerDay(it, today, todayChance, worked, chance) } ?: 0.0
        val perDay = perDayMargin - fixedPerDay
        val grossPerDay = normal?.gross
            ?: gross?.takeIf { workedDays > 0 }?.let { (if (countsToday) it else it - todayGross) / workedDays }
        // Dias que ainda deve rodar, contando hoje inteiro (ainda dá para rodar mais): pelo costume.
        val futureChance = future.sumOf { chance(it) }
        val expected = todayChance + futureChance
        val left = if (expected <= 0.0) 0 else Math.round(expected).toInt().coerceAtLeast(1)
        val onlyToday = left == 1 && todayChance > 0 && futureChance < 0.5
        // Quanto precisa a mais por dia rodado (hoje conta como dia inteiro): a mesma simulação.
        val needRatio = if (left > 0) sim.needed(goal, todayChance, ratio) else null
        // Peso médio dos dias que faltam, separado entre dias comuns e folgas (sem folgas: todos são comuns).
        fun unit(off: Boolean): Double? {
            val todayPart = if (inPeriod && isOff(today) == off) todayChance else 0.0
            val rest = future.filter { isOff(it) == off }
            val n = todayPart + rest.sumOf { chance(it) }
            if (n <= 0) return null
            return (todayPart * w(today) + rest.sumOf { w(it) * chance(it) }) / n
        }
        val commonUnit = unit(false) ?: meanCommonW
        val offUnit = if (routine != null) unit(true) else null
        val neededMargin = needRatio?.let { it * commonUnit }
        // Bruto que dá esse lucro antes dos fixos: na proporção do dia normal (ou do período).
        val marginRate = normal?.let { it.margin / it.gross }
            ?: gross?.takeIf { it > 0 && margin > 0 }?.let { margin / it }
        val neededGross = if (neededMargin != null && marginRate != null && marginRate > 0) neededMargin / marginRate else null
        val offRate = routine?.off?.takeIf { it.gross > 0 && it.margin > 0 }?.let { it.margin / it.gross } ?: marginRate
        val neededGrossOff = if (needRatio != null && offUnit != null && offRate != null && offRate > 0) {
            needRatio * offUnit / offRate
        } else {
            null
        }
        val offLeft = if (routine == null) 0 else
            (if (inPeriod && isOff(today) && todayChance > 0) 1 else 0) + future.count(isOff)
        val commonExpected = (if (inPeriod && !isOff(today)) todayChance else 0.0) + future.filterNot(isOff).sumOf { chance(it) }
        val commonLeft = if (commonExpected <= 0) 0 else Math.round(commonExpected).toInt().coerceAtLeast(1)
        projection.reachedOn?.let {
            return GoalForecast.ReachOn(
                it, perDay, workedDays, grossPerDay, fixedPerDay,
                neededPerDay = neededMargin?.let { m -> m - fixedPerDay },
                neededGrossPerDay = neededGross,
                daysLeft = left,
                projected = projection.net,
                fixedPaidOn = projection.fixedPaidOn,
                onlyToday = onlyToday,
                neededGrossOffDay = neededGrossOff,
                offDaysLeft = offLeft,
                commonDaysLeft = commonLeft,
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
                (neededMargin == null || (perDayMargin > 0 && neededMargin > GoalForecast.OUT_OF_REACH * perDayMargin)),
            fixedPaidOn = projection.fixedPaidOn,
            onlyToday = onlyToday,
            neededGrossOffDay = neededGrossOff,
            offDaysLeft = offLeft,
            commonDaysLeft = commonLeft,
        )
    }

    /** Fixo do mês ÷ dias rodados do mês (os que já foram + hoje + os que deve rodar). */
    private fun fairFixedPerDay(
        f: PaceFixed,
        today: LocalDate,
        todayChance: Double,
        worked: (LocalDate) -> Boolean,
        chance: (LocalDate) -> Double,
    ): Double {
        val month = YearMonth.from(today)
        val before = (1 until today.dayOfMonth).count { worked(month.atDay(it)) }
        val after = (today.dayOfMonth + 1..month.lengthOfMonth()).sumOf { chance(month.atDay(it)) }
        val days = before + todayChance + after
        return if (days > 0) f.monthTarget / days else 0.0
    }

    private class Result(val net: Double, val reachedOn: LocalDate?, val fixedPaidOn: LocalDate?)

    /**
     * Simula o resto do período com um ritmo (lucro antes dos fixos por peso de dia rodado), dia a dia,
     * pela chance de rodar, como o app faz: cada dia paga primeiro a sua parte do fixo que falta no mês;
     * com as **metas do dia e da semana** batidas, o lucro acima da do dia adianta o fixo até acabar; o que
     * sobrar no fim do mês entra no último dia (`FixedPlan.settle`).
     */
    private class Simulation(
        val achieved: Double,
        val today: LocalDate,
        val inPeriod: Boolean,
        val future: List<LocalDate>,
        val w: (LocalDate) -> Double,
        val chance: (LocalDate) -> Double,
        val fixed: PaceFixed?,
    ) {
        /** Chance somada de rodar de [from] até o fim do mês dele. */
        private fun chanceToMonthEnd(from: LocalDate): Double {
            val end = YearMonth.from(from).atEndOfMonth()
            var d = from
            var sum = 0.0
            while (d <= end) { sum += chance(d); d = d.plusDays(1) }
            return sum
        }

        /**
         * Lucro de [day] que vai para o fixo: o que passa da meta da semana **e** da meta do dia (com
         * [dayBefore] já feito no dia), até o que falta ([left]).
         */
        private fun diverted(day: LocalDate, weekBefore: Double, dayBefore: Double, gain: Double, left: Double): Double {
            val g = fixed?.weekGoal?.invoke(GoalPlan.mondayOf(day))?.takeIf { it > 0 } ?: return 0.0
            if (left <= EPS || gain <= 0) return 0.0
            val overWeek = weekBefore + gain - maxOf(g, weekBefore)
            val overDay = fixed?.dayGoal?.invoke(day)?.takeIf { it > 0 }?.let { dayBefore + gain - maxOf(it, dayBefore) } ?: gain
            return min(left, max(0.0, min(overWeek, overDay)))
        }

        /**
         * [ratio] = lucro antes dos fixos por peso de dia rodado; [todayUnits] = quanto de hoje ainda
         * vem (em dias rodados); [todayFixed] = parte de hoje no fixo que falta (em dias rodados).
         */
        fun run(ratio: Double, todayUnits: Double, todayFixed: Double, goal: Double): Result {
            var net = achieved
            var reached: LocalDate? = null
            val todayMonth = YearMonth.from(today)
            var month = todayMonth
            var left = fixed?.leftInMonth ?: 0.0
            val owed = left > PAID
            var paidOn: LocalDate? = null
            val weekNet = HashMap<LocalDate, Double>()
            weekNet[GoalPlan.mondayOf(today)] = fixed?.weekNet ?: 0.0
            fun notePaid(d: LocalDate) {
                if (owed && paidOn == null && month == todayMonth && left <= PAID) paidOn = d
            }
            if (inPeriod) {
                val share = min(todayUnits, todayFixed).coerceAtLeast(0.0)
                val after = if (today < month.atEndOfMonth()) chanceToMonthEnd(today.plusDays(1)) else 0.0
                val rest = share + after
                val fs = if (rest > 0) left * share / rest else 0.0
                left -= fs
                var gain = ratio * w(today) * todayUnits - fs
                val monday = GoalPlan.mondayOf(today)
                val dv = diverted(today, weekNet.getValue(monday), fixed?.todayNet ?: 0.0, gain, left)
                gain -= dv
                left -= dv
                net += gain
                weekNet[monday] = weekNet.getValue(monday) + gain
                notePaid(today)
                if (today == month.atEndOfMonth() && fixed != null) { net -= left; left = 0.0; notePaid(today) }
                if (net >= goal - EPS) reached = today
            }
            for (d in future) {
                if (YearMonth.from(d) != month) {
                    month = YearMonth.from(d)
                    left = if (fixed != null && month == todayMonth.plusMonths(1)) fixed.nextMonthTarget else 0.0
                }
                val c = chance(d)
                val monday = GoalPlan.mondayOf(d)
                val before = weekNet[monday] ?: 0.0
                if (c > 0) {
                    val rest = chanceToMonthEnd(d)
                    val fs = if (rest > 0) left / rest else 0.0
                    var gain = ratio * w(d) - fs
                    val dv = diverted(d, before, 0.0, gain, left - fs)
                    gain -= dv
                    net += c * gain
                    weekNet[monday] = before + c * gain
                    left -= c * (fs + dv)
                    notePaid(d)
                }
                // Mês acabou com fixo por pagar: o fechamento põe no último dia rodado.
                if (d == month.atEndOfMonth() && fixed != null) {
                    net -= left
                    left = 0.0
                    notePaid(d)
                }
                if (reached == null && net >= goal - EPS) reached = d
            }
            return Result(net, reached, paidOn)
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

    /** Fixo que falta abaixo disso = contas pagas. */
    private const val PAID = 0.5
}
