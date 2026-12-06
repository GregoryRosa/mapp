package br.com.mapp.core.shift

import br.com.mapp.core.model.KmBase
import br.com.mapp.core.model.VehicleCostConfig
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Custos fixos no dia de trabalho [day], com as contas que levaram a eles. Desde 06/12/2026 (pedido do
 * dono) o dia **paga primeiro os seus custos**: o que as corridas deixam depois do desgaste dos km vai
 * para a meta de custo fixo do dia ([dayGoal], anel de fora do "M") e só depois vira lucro ([fillToday]).
 * [share] = [remaining] ÷ [grossLeft] (fração: 0,25 = 25%) é a **média** usada só para avaliar as
 * ofertas no Card (corrida de R$ 12 não paga o mesmo fixo que a de R$ 50).
 */
data class FixedToday(
    val share: Double,
    /** O que o mês tem de pagar: o total dos custos fixos (no mês em que o rateio começou, só a parte que faltava). */
    val monthTotal: Double,
    /** Já descontado pelas corridas dos dias anteriores do mês (cada jornada encerrada guarda a sua %). */
    val paid: Double,
    /** Faturamento (R$ bruto das corridas) que ainda deve entrar no mês, contando o de hoje (estimativa pela base). */
    val grossLeft: Double,
    /** Bruto das corridas finalizadas hoje (jornadas do dia de trabalho). */
    val grossToday: Double,
    /** Dias do calendário até o fim do mês, contando hoje. */
    val daysLeft: Int,
    val day: LocalDate,
    /** Dia em que o rateio começou, se foi neste mês (o mês paga só a parte daí até o fim). */
    val startedOn: LocalDate? = null,
    /** Parte de [paid] que veio do lucro acima da meta nos dias anteriores do mês ([Shift.fixedExtra]). */
    val extraBefore: Double = 0.0,
    /** Lucro acima da meta que as corridas de hoje mandaram para o custo fixo (baixa a % só de amanhã em diante). */
    val extraToday: Double = 0.0,
    /**
     * Dias rodados que ainda vêm no mês, contando hoje inteiro: 1 + proporção de dias rodados da base ×
     * dias do calendário depois de hoje (a mesma conta do faturamento que falta).
     */
    val workDaysLeft: Double = 1.0,
    /** Desgaste dos km das jornadas de hoje (km × custo/km de cada uma). */
    val wearToday: Double = 0.0,
) {
    /** Falta pagar no mês (antes das corridas de hoje). */
    val remaining: Double get() = max(0.0, monthTotal - paid)
    val monthEnd: LocalDate get() = YearMonth.from(day).atEndOfMonth()

    /**
     * **Meta de custo fixo do dia** (anel de fora do ícone "M"): o que falta pagar no mês antes de hoje
     * ([remaining]) ÷ dias rodados que faltam, contando hoje ([workDaysLeft]). As corridas do dia pagam
     * ela primeiro, depois do desgaste ([fillToday]). Não muda durante o dia. null = nada a pagar.
     */
    val dayGoal: Double? get() = if (remaining < 0.005 || workDaysLeft <= 0) null else remaining / workDaysLeft

    /** Abatido no mês pelo lucro acima da meta, contando hoje. */
    val extraMonth: Double get() = extraBefore + extraToday

    /**
     * Custo fixo do dia já pago pelas corridas de hoje (**pago primeiro**): bruto − desgaste − o que já
     * foi abatido com o lucro acima da meta, até a [dayGoal] ([FixedPlan.fill]).
     */
    val fillToday: Double get() = FixedPlan.fill(dayGoal ?: 0.0, grossToday, wearToday, extraToday)

    /** Fração do bruto de hoje que pagou o fixo do dia ([fillToday] ÷ bruto): a que as jornadas do dia guardam. */
    val dayShare: Double get() = if (grossToday > 0.005) fillToday / grossToday else 0.0

    /**
     * Falta pagar no mês **agora**: [remaining] − o fixo do dia já pago ([fillToday]) − o que hoje já abateu
     * com o lucro acima da meta. É o teto do que a próxima corrida acima da meta ainda pode abater (o mês
     * nunca paga mais que o total).
     */
    fun leftNow(): Double = max(0.0, remaining - fillToday - extraToday)
}

/**
 * Meta de custo fixo do dia de trabalho [day] ([FixedToday.dayGoal]; 0 = fixos do mês já pagos), **paga
 * primeiro** pelas corridas das jornadas do dia: [PeriodMath.totals] calcula na hora quanto do bruto do
 * dia foi para ela ([FixedPlan.dayShare]).
 */
data class FixedFill(val day: LocalDate, val goal: Double)

/**
 * Rateio dos custos fixos do mês (seguro, financiamento...) pelo **valor** das corridas finalizadas das
 * jornadas, para a soma do mês **bater com o total** de *Custos fixos*. Cada corrida paga a mesma
 * porcentagem do seu valor: a de R$ 12 paga menos que a de R$ 50.
 *
 * **% de hoje = o que falta pagar no mês ÷ faturamento que ainda deve entrar no mês.**
 * - *Falta pagar*: total do mês − o que as corridas dos dias anteriores já descontaram. Cada jornada
 *   encerrada guarda a % do seu dia ([Shift.fixedShare]; as antigas, o R$ por corrida de
 *   [Shift.fixedPerRide]), que não muda depois — o passado fica como está e a diferença vai para as
 *   corridas que ainda vêm.
 * - *Faturamento que falta*: bruto por dia × (hoje + os dias rodados que ainda vêm no mês, pela
 *   proporção de dias rodados da base). Faturou menos que o previsto → a % sobe; mais → desce. Se hoje
 *   já faturou mais que isso, divide pelo bruto de hoje: o dia nunca desconta mais do que falta.
 * - **Mês encerrado** ([settle]): o último dia rodado fecha a conta — o que faltava ÷ bruto daquele
 *   dia —, então a soma do mês é exatamente o total.
 *
 * **O dia paga primeiro os seus custos** (pedido do dono, 06/12/2026): a % acima fica só para avaliar
 * as ofertas no Card. Nas jornadas, o que as corridas finalizadas deixam depois do desgaste dos km vai
 * para a **meta de custo fixo do dia** ([FixedToday.dayGoal] = o que falta pagar ÷ dias rodados que
 * faltam; anel de fora do "M") até completá-la — o lucro do dia fica em zero, sem ficar negativo — e só
 * depois vira lucro ([fill]). Dia fraco deixa a diferença para os dias seguintes (a meta deles sobe); dia
 * forte não paga mais que a meta do dia.
 *
 * **Metas do dia e da semana batidas:** o lucro das corridas seguintes abate o custo fixo do mês
 * ([Shift.fixedExtra], `core/goal/GoalAdvance`): entra em *já pago* e baixa a meta de custo fixo dos
 * próximos dias.
 *
 * Todas as corridas de um dia usam a mesma fração do bruto ([FixedToday.dayShare]; as jornadas
 * encerradas do dia acompanham as mudanças). Corridas fora de jornada não entram no rateio: o bruto
 * médio por dia também é só das jornadas.
 */
object FixedPlan {
    /** Dia de trabalho: o da jornada aberta (mesmo que tenha começado ontem) ou hoje. */
    fun workDate(current: Shift?, now: Long, zone: ZoneId): LocalDate =
        dateOf(current?.startedAt?.coerceAtMost(now) ?: now, zone)

    /**
     * Quanto o mês [month] paga dos custos fixos [total]: tudo, ou, no mês em que o rateio começou
     * ([since] depois do dia 1), só a parte dos dias de [since] até o fim. Mês antes do início = 0.
     */
    fun monthTarget(total: Double, month: YearMonth, since: LocalDate?): Double {
        if (since == null) return total
        val start = YearMonth.from(since)
        return when {
            month < start -> 0.0
            month > start -> total
            else -> total * (month.lengthOfMonth() - since.dayOfMonth + 1) / month.lengthOfMonth()
        }
    }

    /**
     * Dia em que o rateio começa (1ª vez com custos fixos): o 1º dia do mês de trabalho em que uma
     * jornada encerrada já descontou custo fixo (por corrida, nas versões anteriores, ou em %) ou hoje.
     */
    fun startDate(history: List<Shift>, current: Shift?, now: Long, zone: ZoneId): LocalDate {
        val day = workDate(current, now, zone)
        val first = day.withDayOfMonth(1)
        return history
            .filter { ((it.fixedPerRide ?: 0.0) > 0.0 || (it.fixedShare ?: 0.0) > 0.0) && finished(it) > 0 }
            .map { dateOf(it.startedAt, zone) }
            .filter { it >= first && it <= day }
            .minOrNull() ?: day
    }

    /**
     * % do valor das corridas do dia de trabalho. [total] = custos fixos do mês; [base] = bruto por dia
     * e dias rodados no mês; [history] = jornadas encerradas; [current] = a aberta; [since] = início do
     * rateio. Sem faturamento na base ([KmBase.monthGross] = 0) não divide: 0%.
     */
    fun today(
        total: Double,
        base: KmBase,
        history: List<Shift>,
        current: Shift?,
        now: Long,
        zone: ZoneId,
        since: LocalDate? = null,
        costPerKm: Double = 0.0,
    ): FixedToday {
        val day = workDate(current, now, zone)
        val month = YearMonth.from(day)
        val target = monthTarget(total, month, since)
        val first = maxOf(month.atDay(1), since ?: month.atDay(1))
        val before = history.filter { val d = dateOf(it.startedAt, zone); d >= first && d < day }
        // Inclui o lucro acima da meta que os dias anteriores mandaram para os fixos (Shift.fixedExtra).
        val paid = before.sumOf { charged(it) }
        val todays = history.filter { dateOf(it.startedAt, zone) == day } + listOfNotNull(current)
        val grossToday = todays.sumOf { it.finishedGross }
        val daysLeft = (ChronoUnit.DAYS.between(day, month.atEndOfMonth()) + 1).toInt()
        // Dias rodados que ainda vêm: a proporção de dias rodados da base sobre os dias que faltam.
        val workRatio = min(1.0, base.daysPerMonth / month.lengthOfMonth())
        val expected = if (base.monthGross > 0) base.grossPerDay * (1 + workRatio * (daysLeft - 1)) else 0.0
        val grossLeft = if (expected > 0) max(expected, grossToday) else 0.0
        val remaining = max(0.0, target - paid)
        return FixedToday(
            share = if (grossLeft > 0) remaining / grossLeft else 0.0,
            monthTotal = target,
            paid = paid,
            grossLeft = grossLeft,
            grossToday = grossToday,
            daysLeft = daysLeft,
            day = day,
            startedOn = since?.takeIf { YearMonth.from(it) == month && it.dayOfMonth > 1 },
            extraBefore = before.sumOf { it.fixedExtra },
            extraToday = todays.sumOf { it.fixedExtra },
            // Base sem dias rodados: conta todos os dias do calendário que faltam.
            workDaysLeft = 1 + (if (workRatio > 0) workRatio else 1.0) * (daysLeft - 1),
            wearToday = todays.sumOf { wearOf(it, costPerKm) },
        )
    }

    /**
     * Fixo do dia pago pelas corridas, **primeiro**: o que sobra do bruto [gross] depois do desgaste
     * [wear] e do que já foi abatido com o lucro acima da meta [extra], até a meta do dia [goal]. Enquanto
     * ela não enche, o lucro do dia fica em zero (não fica negativo por causa dos fixos).
     */
    fun fill(goal: Double, gross: Double, wear: Double, extra: Double = 0.0): Double =
        (gross - wear - extra).coerceIn(0.0, max(0.0, goal))

    /**
     * Fração do bruto das jornadas do dia [FixedFill.day] que pagou o fixo do dia, agora ([fill] ÷ bruto;
     * 0 sem corrida). [shifts] = jornadas (aberta e encerradas; as de outros dias ficam de fora).
     */
    fun dayShare(f: FixedFill, shifts: List<Shift>, costPerKm: Double, zone: ZoneId): Double {
        val day = shifts.filter { dateOf(it.startedAt, zone) == f.day }
        val gross = day.sumOf { it.finishedGross }
        if (gross <= 0.005) return 0.0
        return fill(f.goal, gross, day.sumOf { wearOf(it, costPerKm) }, day.sumOf { it.fixedExtra }) / gross
    }

    /** Desgaste da jornada: km ([ShiftMath.kmOf]) × custo/km dela (aberta = [costPerKm] de agora). */
    fun wearOf(s: Shift, costPerKm: Double): Double = ShiftMath.kmOf(s) * (s.costPerKm ?: costPerKm)

    /**
     * Meta de custo fixo do dia de trabalho de agora, para [PeriodMath.totals] pagar primeiro; null sem
     * custo fixo. Fixos do mês já pagos = meta 0 (o dia não desconta nada).
     */
    fun fillFor(cost: VehicleCostConfig, history: List<Shift>, current: Shift?, now: Long, zone: ZoneId): FixedFill? {
        if (!cost.hasFixed) return null
        val since = cost.ledger.since ?: startDate(history, current, now, zone)
        val plan = today(cost.fixedMonthTotal, cost.kmBase, history, current, now, zone, since, cost.costPerKm)
        return FixedFill(plan.day, plan.dayGoal ?: 0.0)
    }

    /**
     * Fecha o mês [month] (já encerrado): as jornadas do último dia com faturamento passam a descontar
     * o que faltava pagar ÷ bruto daquele dia ([Shift.fixedShare]; o legado [Shift.fixedPerRide] sai), e
     * a soma do mês fica igual ao [total] (ou à parte dele, no mês em que o rateio começou). O lucro
     * acima da meta mandado para os fixos ([Shift.fixedExtra]) conta como pago, também o do último dia.
     * Sem corrida no mês, nada muda.
     */
    fun settle(history: List<Shift>, total: Double, month: YearMonth, zone: ZoneId, since: LocalDate? = null): List<Shift> {
        val target = monthTarget(total, month, since)
        val first = maxOf(month.atDay(1), since ?: month.atDay(1))
        val last = month.atEndOfMonth()
        val inMonth = history.filter { val d = dateOf(it.startedAt, zone); d >= first && d <= last }
        val lastDay = inMonth.filter { it.finishedGross > 0 }.maxOfOrNull { dateOf(it.startedAt, zone) } ?: return history
        val paid = inMonth.filter { dateOf(it.startedAt, zone) < lastDay }.sumOf { charged(it) }
        val lastShifts = inMonth.filter { dateOf(it.startedAt, zone) == lastDay }
        val gross = lastShifts.sumOf { it.finishedGross }
        val share = max(0.0, target - paid - lastShifts.sumOf { it.fixedExtra }) / gross
        return history.map {
            if (dateOf(it.startedAt, zone) == lastDay) it.copy(fixedShare = share, fixedPerRide = null) else it
        }
    }

    private fun finished(s: Shift): Int = s.trips.count { it.finished }

    /**
     * R$ de custo fixo que a jornada encerrada descontou, pela regra do [ShiftMath.summary]: % gravada ×
     * bruto; legado R$ por corrida × corridas; sem nenhum dos dois (antes dos custos fixos) = 0; mais o
     * lucro acima da meta mandado para os fixos ([Shift.fixedExtra]).
     */
    private fun charged(s: Shift): Double = ShiftMath.fixedCostOf(s, fixedShare = 0.0)

    fun dateOf(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
}
