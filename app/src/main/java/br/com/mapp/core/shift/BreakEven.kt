package br.com.mapp.core.shift

/**
 * **Ganho mínimo por km de cada corrida para não ter prejuízo** (Financeiro → Custos fixos; pedido do
 * dono, 19/12/2026): o custo de um dia rodado típico dividido pelas corridas do dia e pelo km de cada uma.
 *
 * Custo do dia = desgaste de todos os km rodados no dia (com e sem passageiro: [dayKm] × R$/km) + custos
 * fixos do mês ÷ dias rodados no mês. Por corrida = custo do dia ÷ corridas por dia ([perRide]); por km =
 * isso ÷ km médio da corrida, busca + viagem ([perKm] — comparável ao R$/km do Card).
 */
data class BreakEven(
    /** R$/km mínimo da corrida (valor ÷ km de busca + viagem, como o Card mostra). */
    val perKm: Double,
    /** R$ mínimo por corrida (corrida de [kmPerRide] km). */
    val perRide: Double,
    val dayCost: Double,
    /** Desgaste dos [dayKm] rodados no dia. */
    val wearDay: Double,
    /** Custos fixos do mês ÷ dias rodados no mês (0 sem custo fixo). */
    val fixedDay: Double,
    val ridesPerDay: Double,
    val kmPerRide: Double,
    /** Km do dia no desgaste: os km por dia da base, nunca menos que os km das corridas. */
    val dayKm: Double,
) {
    companion object {
        /**
         * null sem corridas por dia ou sem km por corrida (sem histórico). [kmPerDay] e [daysPerMonth] vêm
         * da base do mês (`KmBase`); [fixedMonth] = total dos custos fixos do mês.
         */
        fun of(
            costPerKm: Double,
            kmPerDay: Double,
            fixedMonth: Double,
            daysPerMonth: Double,
            ridesPerDay: Double?,
            kmPerRide: Double?,
        ): BreakEven? {
            val rides = ridesPerDay?.takeIf { it > 0 } ?: return null
            val km = kmPerRide?.takeIf { it > 0 } ?: return null
            val dayKm = maxOf(kmPerDay, rides * km)
            val wear = dayKm * costPerKm.coerceAtLeast(0.0)
            val fixed = if (daysPerMonth > 0) fixedMonth.coerceAtLeast(0.0) / daysPerMonth else 0.0
            val day = wear + fixed
            val perRide = day / rides
            return BreakEven(perRide / km, perRide, day, wear, fixed, rides, km, dayKm)
        }
    }
}
