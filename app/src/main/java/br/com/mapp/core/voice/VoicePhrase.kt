package br.com.mapp.core.voice

import br.com.mapp.core.card.CardValues
import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.PointRole
import br.com.mapp.core.model.Signal
import br.com.mapp.core.model.ZoneHit
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.route.RideRoute
import kotlin.math.abs

/** O que a voz pode falar de uma oferta (menu Card → Voz). */
enum class VoiceItem(val id: String, val label: String) {
    SIGNAL("signal", "Cor do semáforo"),
    PLATFORM("platform", "App (Uber/99)"),
    KIND("kind", "Tipo (UberX…)"),
    EXCLUSIVE("exclusive", "Exclusiva"),
    PRICE("price", "Valor"),
    PER_KM("per_km", "R$/Km"),
    PER_HOUR("per_hour", "R$/Hora"),
    PER_MIN("per_min", "R$/Min"),
    NET("net", "Lucro"),
    NET_PER_HOUR("net_hour", "Lucro/Hora"),
    TOTAL_KM("total_km", "Distância total"),
    TOTAL_TIME("total_time", "Tempo total"),
    PICKUP("pickup", "Busca km e min"),
    TRIP("trip", "Viagem km e min"),
    RATING("rating", "Nota"),
    PICKUP_AREA("pickup_area", "Bairro da coleta"),
    PICKUP_STREET("pickup_street", "Rua da coleta"),
    DROPOFF_AREA("dropoff_area", "Bairro do destino"),
    DROPOFF_STREET("dropoff_street", "Rua do destino"),
    STOPS("stops", "Paradas"),
    FILTERS("filters", "Nome dos filtros"),
    ZONES("zones", "Alertas de zona");

    companion object {
        fun fromId(id: String): VoiceItem? = entries.firstOrNull { it.id == id }
    }
}

/** O que a voz fala e em que ordem, sem repetir item (pedido do dono, 26/12/2026). Vazio = não fala nada. */
data class VoiceLayout(val items: List<VoiceItem>) {
    val available: List<VoiceItem> get() = VoiceItem.entries.filter { it !in items }

    operator fun contains(item: VoiceItem): Boolean = item in items

    /** Entra no fim da fala. */
    fun add(item: VoiceItem): VoiceLayout = if (item in items) this else VoiceLayout(items + item)

    fun remove(item: VoiceItem): VoiceLayout = VoiceLayout(items - item)

    /** [delta] -1 = fala antes, 1 = fala depois. */
    fun move(item: VoiceItem, delta: Int): VoiceLayout {
        val from = items.indexOf(item)
        val to = from + delta
        if (from < 0 || to !in items.indices) return this
        return VoiceLayout(items.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun encode(): String = "v1:" + items.joinToString(",") { it.id }

    companion object {
        /** A frase fixa de antes: "Verde. 2,10 reais o quilômetro. Com 1 parada." + filtros e zonas. */
        val DEFAULT = VoiceLayout(
            listOf(VoiceItem.SIGNAL, VoiceItem.PER_KM, VoiceItem.STOPS, VoiceItem.FILTERS, VoiceItem.ZONES),
        )

        fun decode(text: String?): VoiceLayout {
            if (text == null || !text.startsWith("v1:")) return DEFAULT
            return VoiceLayout(text.removePrefix("v1:").split(',').mapNotNull { VoiceItem.fromId(it.trim()) }.distinct())
        }
    }
}

/** Frase pronta e os itens que ela disse (os outros ainda não tinham sido lidos na tela). */
data class Spoken(val text: String, val items: Set<VoiceItem>)

/** Monta a fala da oferta. */
object VoicePhrase {
    /** Itens com aviso próprio quando chegam depois, ou que não mudam: ficam fora do [late]. */
    private val NOT_LATE = setOf(VoiceItem.SIGNAL, VoiceItem.FILTERS, VoiceItem.ZONES)

    /** 1ª fala da oferta, na ordem do [layout]; [filters] = nomes dos filtros do Card que casaram. */
    fun first(o: EvaluatedOffer, layout: VoiceLayout, filters: List<String>): Spoken {
        val said = mutableSetOf<VoiceItem>()
        val parts = layout.items.mapNotNull { item ->
            when (item) {
                VoiceItem.FILTERS -> filters.takeIf { it.isNotEmpty() }?.joinToString(". ")
                VoiceItem.ZONES -> zones(o.zoneHits)
                else -> text(item, o, layout)
            }?.also { said += item }
                // Km ainda não lido: diz o valor no lugar, para a fala nunca ficar só com a cor.
                ?: if (item == VoiceItem.PER_KM && VoiceItem.PRICE !in layout) "Corrida de ${reais(o.raw.price)}" else null
        }
        return Spoken(sentence(parts), said)
    }

    /** O que só foi lido depois da 1ª fala (endereço, tempo ou km noutro quadro); texto vazio = nada novo. */
    fun late(o: EvaluatedOffer, layout: VoiceLayout, said: Set<VoiceItem>): Spoken {
        val fresh = layout.items.filter { it !in said && it !in NOT_LATE }
            .mapNotNull { item -> text(item, o, layout)?.let { item to it } }
        return Spoken(sentence(fresh.map { it.second }), fresh.map { it.first }.toSet())
    }

    /** Alertas das zonas com aviso ligado, perigosas primeiro; null = nenhuma. */
    fun zones(hits: List<ZoneHit>): String? = hits
        .filter { it.zone.alertEnabled }
        .sortedBy { if (it.zone.type == ZoneType.DANGER) 0 else 1 }
        .map { hit ->
            val where = if (hit.role == PointRole.PICKUP) "Coleta" else "Destino"
            when (hit.zone.type) {
                ZoneType.DANGER -> "Atenção! $where em zona perigosa: ${hit.zone.name}"
                ZoneType.HIGH_DEMAND -> "$where em alta demanda: ${hit.zone.name}"
                ZoneType.CUSTOM -> "$where na zona ${hit.zone.name}"
            }
        }
        .takeIf { it.isNotEmpty() }?.joinToString(". ")

    fun sentence(parts: List<String>): String = if (parts.isEmpty()) "" else parts.joinToString(". ", postfix = ".")

    /** Texto falado do item; null = não lido na tela. */
    private fun text(item: VoiceItem, o: EvaluatedOffer, layout: VoiceLayout): String? {
        val raw = o.raw
        val m = o.metrics
        return when (item) {
            VoiceItem.SIGNAL -> when (o.signal) {
                Signal.GREEN -> "Verde"
                Signal.YELLOW -> "Amarelo"
                Signal.RED -> "Vermelho"
            }
            VoiceItem.PLATFORM -> raw.platform.label
            VoiceItem.KIND -> raw.category
            VoiceItem.EXCLUSIVE -> if (CardValues.isExclusive(o)) "Exclusiva" else null
            VoiceItem.PRICE -> reais(raw.price)
            VoiceItem.PER_KM -> m.perKm?.let { reais(it) + " o quilômetro" }
            VoiceItem.PER_HOUR -> m.perHour?.let { wholeReais(it) + " por hora" }
            VoiceItem.PER_MIN -> CardValues.perMin(o)?.let { reais(it) + " por minuto" }
            VoiceItem.NET -> m.netProfit?.let { gain(it) + reais(abs(it)) }
            VoiceItem.NET_PER_HOUR -> CardValues.netPerHour(o)?.let { gain(it) + wholeReais(abs(it)) + " por hora" }
            VoiceItem.TOTAL_KM -> m.totalKm?.let { km(it) + " no total" }
            VoiceItem.TOTAL_TIME -> m.totalMin?.let { time(it) + " no total" }
            VoiceItem.PICKUP -> leg("Busca de ", raw.pickupKm, raw.pickupMin)
            VoiceItem.TRIP -> leg("Viagem de ", raw.tripKm, raw.tripMin)
            VoiceItem.RATING -> raw.passengerRating?.let { "Nota " + CardValues.num(it, 2) }
            VoiceItem.PICKUP_AREA -> area(raw.pickupAddress, VoiceItem.PICKUP_STREET in layout)?.let { "Coleta, $it" }
            VoiceItem.DROPOFF_AREA -> area(raw.dropoffAddress, VoiceItem.DROPOFF_STREET in layout)?.let { "Destino, $it" }
            VoiceItem.PICKUP_STREET -> SpokenAddress.street(raw.pickupAddress)?.let { "Coleta, $it" }
            VoiceItem.DROPOFF_STREET -> SpokenAddress.street(raw.dropoffAddress)?.let { "Destino, $it" }
            VoiceItem.STOPS -> RideRoute.stopsLabel(raw)?.let { "Com $it" }
            VoiceItem.FILTERS, VoiceItem.ZONES -> null
        }
    }

    /** Bairro; sem bairro no texto, a rua (se ela já não for falada por outro item). */
    private fun area(address: String?, streetToo: Boolean): String? =
        SpokenAddress.area(address) ?: if (streetToo) null else SpokenAddress.street(address)

    private fun gain(v: Double) = if (v < 0) "Prejuízo de " else "Lucro de "

    private fun leg(name: String, km: Double?, min: Int?): String? =
        listOfNotNull(km?.let(::km), min?.let(::time)).takeIf { it.isNotEmpty() }?.joinToString(", ", name)

    /** "28,96 reais", "12 reais" (sem falar "vírgula zero zero"), "1 real". */
    private fun reais(v: Double): String {
        val cents = Math.round(v * 100)
        return when {
            cents == 100L -> "1 real"
            cents % 100 == 0L -> "${cents / 100} reais"
            else -> CardValues.num(v, 2) + " reais"
        }
    }

    private fun wholeReais(v: Double): String = Math.round(v).let { if (it == 1L) "1 real" else "$it reais" }

    private fun km(v: Double): String {
        val tenths = Math.round(v * 10)
        val number = if (tenths % 10 == 0L) "${tenths / 10}" else CardValues.num(v, 1)
        return number + if (tenths < 20) " quilômetro" else " quilômetros"
    }

    private fun time(min: Int): String {
        val minutes = if (min % 60 == 1) "1 minuto" else "${min % 60} minutos"
        if (min < 60) return minutes
        val hours = if (min / 60 == 1) "1 hora" else "${min / 60} horas"
        return if (min % 60 == 0) hours else "$hours e $minutes"
    }
}
