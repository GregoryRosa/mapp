package br.com.mapp.core.goal

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/*
 * Metas **do dia e da semana** batidas → o lucro das próximas corridas **adianta o custo fixo do mês**.
 * Histórico: pedido do dono em 26/11/2026 com a meta do dia; em 04/12/2026 trocou o saldo para os dias
 * seguintes por este abatimento; em 06/12/2026 passou para a meta da semana e, no mesmo dia, ficou a
 * ordem completa do dia: **desgaste e custo fixo do dia primeiro** (`FixedPlan.fill`, anel de fora do "M")
 * → **lucro do dia** até a meta do dia (anel de dentro) → com a semana também batida, o que passar vai
 * pagar o custo fixo do mês. Semana ainda não batida: o lucro acima da meta do dia fica no dia (conta para
 * a semana). Kotlin puro: quem decide na hora em que a corrida termina é o OverlayService; o valor fica
 * gravado na própria corrida (`ShiftTrip.fixedExtra`) e o estado da meta do dia em overlay/GoalAdvanceStore.
 *
 * - Com o lucro líquido do dia (bruto − custo do carro − gastos lançados) na meta do dia e o da semana na
 *   meta da semana ([weekReached]), a corrida que termina não soma mais no lucro do dia: o que ela
 *   acrescentaria ao lucro do dia vai **pagar o custo fixo do mês** — conta como custo fixo pago
 *   (`ShiftMath.fixedCostOf`), entra em *já pago* no rateio (`FixedPlan`) e baixa a meta de custo fixo dos
 *   próximos dias. O bruto continua inteiro à vista.
 * - Teto: o que ainda falta pagar no mês (`FixedToday.leftNow`). Fixos do mês já pagos (ou sem custo
 *   fixo) → a corrida volta a somar no lucro do dia.
 * - O desgaste dos km continua saindo do dia: se o lucro cair abaixo da meta, as corridas voltam a
 *   somar no dia até ele passar [GoalAdvance.REFILL] (meta + 10%); aí voltam a abater. Repete quantas
 *   vezes for.
 */

/**
 * Corrida adiantada pela versão anterior (saldo para as despesas dos dias seguintes). Só é lida para
 * virar abatimento do custo fixo do mês ([GoalAdvance.fromLegacy]). [rideAt]/[platform] identificam a
 * corrida na jornada (`ShiftTrip.atMillis` + app); [day] = dia de trabalho (dia epoch).
 */
data class Diversion(
    val rideAt: Long,
    val platform: String,
    val day: Long,
    val amount: Double,
)

/** Estado da meta no dia de trabalho [day]: já bateu hoje? Está repondo até meta + 10%? */
data class GoalDayState(
    val day: Long,
    val reached: Boolean = false,
    val refill: Boolean = false,
)

/** O que fica gravado: o estado da meta do dia de trabalho (e o saldo antigo, até ser convertido). */
data class AdvanceBook(
    /** Saldo da versão anterior, ainda não convertido em abatimento do custo fixo. */
    val diversions: List<Diversion> = emptyList(),
    val state: GoalDayState? = null,
) {
    /** Estado do dia [day] (outro dia = começa do zero). */
    fun stateOf(day: Long): GoalDayState = state?.takeIf { it.day == day } ?: GoalDayState(day)

    fun encode(): String = buildString {
        append("v1")
        state?.let { append("\ns|${it.day}|${if (it.reached) 1 else 0}|${if (it.refill) 1 else 0}") }
        diversions.forEach {
            append("\nd|${it.rideAt}|${it.platform}|${it.day}|" + String.format(Locale.ROOT, "%.2f", it.amount))
        }
    }

    companion object {
        /** Lê o que [encode] gravou; linha estragada é ignorada. */
        fun decode(text: String?): AdvanceBook {
            if (text.isNullOrBlank()) return AdvanceBook()
            val lines = text.split('\n')
            if (lines.firstOrNull() != "v1") return AdvanceBook()
            var state: GoalDayState? = null
            val list = mutableListOf<Diversion>()
            lines.drop(1).forEach { line ->
                val p = line.split('|')
                when (p.firstOrNull()) {
                    "s" -> if (p.size == 4) {
                        val day = p[1].toLongOrNull() ?: return@forEach
                        state = GoalDayState(day, p[2] == "1", p[3] == "1")
                    }
                    "d" -> if (p.size == 5) {
                        val at = p[1].toLongOrNull() ?: return@forEach
                        val day = p[3].toLongOrNull() ?: return@forEach
                        val amount = p[4].toDoubleOrNull()?.takeIf { it >= 0 } ?: return@forEach
                        if (p[2].isNotBlank()) list += Diversion(at, p[2], day, amount)
                    }
                }
            }
            return AdvanceBook(list, state)
        }
    }
}

object GoalAdvance {
    /** Caiu abaixo da meta: volta a somar no dia até meta × 1,10. */
    const val REFILL = 1.10

    private const val EPS = 0.005

    /** Decisão na hora em que a corrida termina. */
    data class Decision(val divert: Boolean, val state: GoalDayState)

    /**
     * A corrida que termina agora vai para o dia ou para o custo fixo do mês (pela meta do dia; a semana
     * confere com [weekReached])?
     * [netBefore] = lucro líquido do dia antes dela (o que já abateu os fixos não conta); [rideNet] = o
     * que ela acrescenta ao lucro do dia (lucro depois dela − [netBefore]).
     * - Meta batida ([netBefore] ≥ meta, ou ≥ meta + 10% repondo) → abate o custo fixo do mês.
     * - Senão soma no dia. Já bateu hoje e caiu abaixo da meta → passa a repor até meta + 10%.
     */
    fun decide(netBefore: Double, rideNet: Double, goal: Double?, state: GoalDayState): Decision {
        val g = DayGoal.valid(goal) ?: return Decision(false, state)
        val threshold = if (state.refill) g * REFILL else g
        if (netBefore >= threshold - EPS) return Decision(true, state.copy(reached = true, refill = false))
        val dropped = state.reached && netBefore < g - EPS
        val after = netBefore + rideNet
        return Decision(
            false,
            state.copy(reached = state.reached || after >= g - EPS, refill = state.refill || dropped),
        )
    }

    /**
     * A semana da Uber também já bateu a meta dela? Só então o lucro acima da meta do dia vai para o
     * custo fixo do mês; antes, ele fica no dia e conta para a semana. Sem meta da semana = não.
     */
    fun weekReached(weekNet: Double?, weekGoal: Double?): Boolean {
        val g = DayGoal.valid(weekGoal) ?: return false
        return weekNet != null && weekNet >= g - EPS
    }

    /**
     * Quanto a corrida acima da meta abate do custo fixo: o que ela deixa ([rideNet]), até o que ainda
     * falta pagar no mês ([left], `FixedToday.leftNow`). 0 = fixos do mês já pagos: soma no dia.
     */
    fun toFixed(rideNet: Double, left: Double): Double {
        val v = min(max(0.0, rideNet), max(0.0, left))
        return if (v < EPS) 0.0 else v
    }

    /**
     * Saldo da versão anterior → abatimento do custo fixo do mês: só as corridas adiantadas nos dias
     * [from]..[to] (dias epoch do mês em aberto), da mais antiga para a mais nova, até [cap] (o que
     * falta pagar no mês). As de meses já fechados ficam de fora (o mês já bateu com o total).
     */
    fun fromLegacy(diversions: List<Diversion>, from: Long, to: Long, cap: Double): List<Diversion> {
        var left = max(0.0, cap)
        return diversions.filter { it.day in from..to }.sortedBy { it.rideAt }.mapNotNull { d ->
            val v = toFixed(d.amount, left)
            left -= v
            if (v > 0) d.copy(amount = v) else null
        }
    }
}
