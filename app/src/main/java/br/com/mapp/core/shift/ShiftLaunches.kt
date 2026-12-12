package br.com.mapp.core.shift

import br.com.mapp.core.earnings.UberExtra
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import java.time.ZoneId
import kotlin.math.max

/**
 * Lançamentos de Financeiro (ganho extra da Uber, ganhos e gastos lançados) no card de cada jornada do
 * Histórico de jornadas (pedido do dono, 12/12/2026: o ganho extra do dia estava em Financeiro e nos
 * totais do topo, mas a jornada continuava só com o valor das corridas).
 */
object ShiftLaunches {

    /**
     * De qual jornada é cada lançamento (chave = [Shift.startedAt]). Cada lançamento entra em uma só:
     * 1. a que estava rodando no horário dele (a aberta vai até [now]);
     * 2. fora de todas, a mais perto no tempo do **mesmo dia de ganhos** (das 4h às 4h, [UberExtra.uberDay]):
     *    ganho extra conferido ao ficar offline depois de encerrar, gasto lançado antes de abrir ou
     *    depois de fechar. Lançamento de outro dia não entra em jornada nenhuma (fica só em Financeiro
     *    e nos totais).
     * [history] da mais nova para a mais antiga.
     */
    fun assign(
        entries: List<FinanceEntry>,
        current: Shift?,
        history: List<Shift>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Map<Long, List<FinanceEntry>> {
        val spans = listOfNotNull(current).map { Span(it.startedAt, max(now, it.startedAt)) } +
            history.map { Span(it.startedAt, ShiftMath.endOf(it)) }
        if (spans.isEmpty() || entries.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Long, MutableList<FinanceEntry>>()
        entries.forEach { e ->
            val at = e.atMillis
            val owner = spans.firstOrNull { at in it.from..it.to }
                ?: spans.filter { at in UberExtra.uberDay(it.from, zone).from..UberExtra.uberDay(it.to, zone).to }
                    .minByOrNull { if (at < it.from) it.from - at else at - it.to }
            owner?.let { out.getOrPut(it.from) { mutableListOf() }.add(e) }
        }
        return out
    }

    /**
     * Resumo da jornada com os lançamentos dela — a mesma regra do [PeriodMath.totals]: ganho soma no
     * bruto (km informado soma nos km e no custo do carro, pelo custo/km da jornada), gasto soma no
     * custo; lucro, R$/km e R$/h são refeitos. Sem lançamento, o resumo volta igual.
     */
    fun apply(shift: Shift, summary: ShiftSummary, entries: List<FinanceEntry>, costPerKm: Double): ShiftSummary {
        if (entries.isEmpty()) return summary
        val income = entries.filter { it.kind == EntryKind.INCOME }
        val incomeSum = income.sumOf { it.amount }
        val expenses = entries.filter { it.kind == EntryKind.EXPENSE }.sumOf { it.amount }
        val km = income.sumOf { e -> e.km?.takeIf { it > 0 } ?: 0.0 }
        val revenue = summary.revenue + incomeSum
        val totalKm = summary.totalKm + km
        val cost = summary.cost + km * (shift.costPerKm ?: costPerKm) + expenses
        val earned = revenue > 0
        return summary.copy(
            revenue = revenue,
            totalKm = totalKm,
            kmWithoutTrip = max(0.0, totalKm - summary.kmWithTrip),
            cost = cost,
            profit = revenue - cost,
            perKm = if (totalKm >= 0.1 && earned) revenue / totalKm else null,
            perHour = if (summary.hours >= 1.0 / 60 && earned) revenue / summary.hours else null,
            launchedIncome = summary.launchedIncome + incomeSum,
            launchedExpenses = summary.launchedExpenses + expenses,
        )
    }

    /** O que entra além das corridas (o mesmo texto dos totais do topo); null = nada lançado. */
    fun note(income: Double, carCost: Double, expenses: Double): String? = buildList {
        if (income > 0.005) add("Ganho inclui ${ShiftMath.money(income)} de ganho extra/lançado")
        if (expenses > 0.005) add("Custo = carro ${ShiftMath.money(carCost)} + gastos lançados ${ShiftMath.money(expenses)}")
    }.takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** [note] de uma jornada. */
    fun note(s: ShiftSummary): String? = note(s.launchedIncome, s.cost - s.launchedExpenses, s.launchedExpenses)

    private data class Span(val from: Long, val to: Long)
}
