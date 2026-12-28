package br.com.mapp.core.calendar

import br.com.mapp.core.model.KmBase
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** De onde saiu o faturamento médio do mês ([MonthRevenue]). */
enum class RevenueSource {
    /** O mesmo mês do ano, nos últimos [MonthRevenue.YEARS] anos. */
    SAME_MONTH,

    /** Os últimos [MonthRevenue.LAST_MONTHS] meses completos. */
    LAST_MONTHS,

    /** Nenhum mês completo no diário: um mês no ritmo atual ([KmBase.monthGross]). */
    CURRENT_PACE,
}

/**
 * **Faturamento médio do mês**, a base da % de custos fixos que o Card desconta de cada oferta (pedido do
 * dono, 28/12/2026): média do mesmo mês nos últimos 3 anos; sem esse histórico, média dos últimos 6 meses
 * completos; sem nenhum, um mês no ritmo atual. Os meses vêm do [DayBook], guardado por anos.
 *
 * Só meses fechados entram, então a % é a mesma o mês inteiro (no ritmo atual ela acompanha a média dos últimos
 * 30 dias e varia pouco). Antes ela era "o que falta pagar ÷ o que ainda deve entrar até o dia 31" e chegava a
 * ~95% nos últimos dias: corrida de R$ 3,34/km aparecia com lucro negativo.
 */
data class MonthRevenue(
    /** R$ bruto de um mês. */
    val amount: Double,
    val source: RevenueSource,
    /** Meses que entraram na média, do mais antigo ao mais novo. */
    val months: List<YearMonth> = emptyList(),
) {
    /** Fração do valor de cada oferta (0,25 = 25%) que paga [fixedMonth], o total dos custos fixos do mês. */
    fun share(fixedMonth: Double): Double = if (amount > 0) fixedMonth / amount else 0.0

    /** De onde veio o valor, para completar "÷ R$ X, …". */
    fun describe(): String = when (source) {
        RevenueSource.SAME_MONTH ->
            if (months.size == 1) "o que você faturou em ${name(months[0])} de ${months[0].year}"
            else "sua média de ${name(months[0])} em ${list(months.map { it.year.toString() })}"
        RevenueSource.LAST_MONTHS ->
            if (months.size == 1) "o que você faturou em ${name(months[0])}, seu único mês completo até agora"
            else "sua média dos últimos ${months.size} meses completos"
        RevenueSource.CURRENT_PACE -> "um mês no seu ritmo atual, porque ainda não há um mês completo no histórico"
    }

    private fun name(m: YearMonth): String = m.month.getDisplayName(TextStyle.FULL, PT_BR)

    private fun list(items: List<String>): String = items.dropLast(1).joinToString(", ") + " e " + items.last()

    companion object {
        const val YEARS = 3
        const val LAST_MONTHS = 6

        /** O 1º mês do diário só é completo se começou até este dia (margem para folgas no começo do mês). */
        const val FIRST_MONTH_START_DAY = 5

        private val PT_BR = Locale("pt", "BR")

        /** [days] = dias rodados do diário, [month] = mês de trabalho, [base] = ritmo atual. */
        fun of(days: Collection<DayEarning>, month: YearMonth, base: KmBase): MonthRevenue {
            val byMonth = fullMonths(days, month)
            val same = (YEARS downTo 1).map { month.minusYears(it.toLong()) }.filter { it in byMonth }
            if (same.isNotEmpty()) return average(byMonth, same, RevenueSource.SAME_MONTH)
            val last = (LAST_MONTHS downTo 1).map { month.minusMonths(it.toLong()) }.filter { it in byMonth }
            if (last.isNotEmpty()) return average(byMonth, last, RevenueSource.LAST_MONTHS)
            return MonthRevenue(base.monthGross, RevenueSource.CURRENT_PACE)
        }

        private fun average(byMonth: Map<YearMonth, Double>, months: List<YearMonth>, source: RevenueSource) =
            MonthRevenue(months.sumOf { byMonth.getValue(it) } / months.size, source, months)

        /**
         * Bruto de cada mês fechado antes de [month]. Fica fora o mês em que o motorista começou a usar o MApp
         * no meio (a soma dele é só um pedaço); mês sem nenhuma corrida também não aparece.
         */
        private fun fullMonths(days: Collection<DayEarning>, month: YearMonth): Map<YearMonth, Double> {
            val first: LocalDate = days.minOfOrNull { it.date } ?: return emptyMap()
            val partial = YearMonth.from(first).takeIf { first.dayOfMonth > FIRST_MONTH_START_DAY }
            return days.groupBy { YearMonth.from(it.date) }
                .filterKeys { it < month && it != partial }
                .mapValues { (_, list) -> list.sumOf { it.gross } }
                .filterValues { it > 0 }
        }
    }
}
