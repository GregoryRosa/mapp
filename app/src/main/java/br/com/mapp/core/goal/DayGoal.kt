package br.com.mapp.core.goal

import java.util.Locale

/**
 * Meta diária no anel do ícone "M": **lucro líquido** do dia (bruto − custo do carro − gastos lançados)
 * ÷ meta diária (a mesma de Ganhos e gastos). Lucro negativo = anel vazio. O anel enche até 100%; ao
 * bater, toca o som de dinheiro uma vez por dia e por valor de meta.
 */
object DayGoal {

    /** Meio centavo: soma de corridas em ponto flutuante não pode deixar a meta "quase" batida. */
    private const val EPS = 0.005

    /** Meta válida (null ou ≤ 0 = sem meta). */
    fun valid(goal: Double?): Double? = goal?.takeIf { it > 0 }

    fun reached(gross: Double, goal: Double?): Boolean = valid(goal)?.let { gross >= it - EPS } ?: false

    /** Quanto do anel está cheio (0..1); null = sem meta (anel só com a cor de status). */
    fun fraction(gross: Double, goal: Double?): Double? {
        val g = valid(goal) ?: return null
        return if (reached(gross, g)) 1.0 else (gross / g).coerceIn(0.0, 1.0)
    }

    /** Marca da comemoração: dia + valor da meta (meta nova no mesmo dia comemora de novo). */
    fun mark(day: String, goal: Double): String = "$day|" + String.format(Locale.ROOT, "%.2f", goal)

    /**
     * Comemorar agora? Devolve a marca a salvar, ou null. Só com a meta batida e se esta meta ainda
     * não foi comemorada hoje — desfazer uma corrida e bater de novo não repete o som.
     */
    fun celebration(gross: Double, goal: Double?, day: String, lastMark: String?): String? {
        val g = valid(goal) ?: return null
        if (!reached(gross, g)) return null
        return mark(day, g).takeIf { it != lastMark }
    }
}

/**
 * **Meta de custo fixo do dia** no anel mais de fora do ícone "M" (pedido do dono, 04/12/2026): enche
 * com o custo fixo que o dia já descontou (% do valor das corridas finalizadas + lucro acima da meta que
 * abateu os fixos — `PeriodTotals.fixedCost`) até a meta do dia (`FixedToday.dayGoal`: o que falta pagar
 * no mês ÷ dias rodados que faltam). Mesmas contas do [DayGoal]; a comemoração é uma vez por dia.
 */
object FixedDayGoal {
    fun reached(paid: Double, goal: Double?): Boolean = DayGoal.reached(paid, goal)

    fun fraction(paid: Double, goal: Double?): Double? = DayGoal.fraction(paid, goal)

    /**
     * Comemorar agora? Devolve a marca a salvar (o dia), ou null. A meta do fixo muda com o mês (custo
     * novo, corrida de ontem marcada depois), então a marca é só o dia: não repete no mesmo dia.
     */
    fun celebration(paid: Double, goal: Double?, day: String, lastMark: String?): String? {
        if (!reached(paid, goal)) return null
        return day.takeIf { it != lastMark }
    }
}
