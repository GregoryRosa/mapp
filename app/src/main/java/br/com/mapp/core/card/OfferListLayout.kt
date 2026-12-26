package br.com.mapp.core.card

import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.route.StopKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Informações que podem ir para as linhas de cada oferta da lista (Ofertas → ⚙). */
enum class OfferListItem(val id: String, val label: String) {
    KIND("kind", "Tipo (UberX…)"),
    ACCEPTED("accepted", "Tag Aceita"),
    PRICE("price", "Valor"),
    DATE_TIME("date_time", "Data e hora"),
    HOUR("hour", "Só a hora"),
    PER_KM("per_km", "R$/Km"),
    PER_HOUR("per_hour", "R$/Hora"),
    PER_MIN("per_min", "R$/Min"),
    TOTAL_KM("total_km", "Distância total"),
    TOTAL_TIME("total_time", "Tempo total"),
    PICKUP("pickup", "Busca km / min"),
    TRIP("trip", "Viagem km / min"),
    NET("net", "Lucro (R$)"),
    NET_PER_KM("net_km", "Lucro/Km"),
    NET_PER_HOUR("net_hour", "Lucro/Hora"),
    NET_PERCENT("net_pct", "Lucro %"),
    RATING("rating", "Nota"),
    PLATFORM("platform", "App (Uber/99)"),
    EXCLUSIVE("exclusive", "Tag Exclusivo");

    /** Data ou hora: no fim da 1ª linha, fica encostada à direita. */
    val isWhen: Boolean get() = this == DATE_TIME || this == HOUR

    companion object {
        fun fromId(id: String): OfferListItem? = entries.firstOrNull { it.id == id }
    }
}

enum class OfferListLine(val id: String, val label: String, val slots: Int = 4) {
    LINE1("l1", "Linha 1"),
    LINE2("l2", "Linha 2"),
    LINE3("l3", "Linha 3"),
}

/** Linhas de endereço da oferta: a 1ª é a coleta (distância e tempo da busca), a 2ª o destino (da viagem). */
enum class OfferListAddress(val id: String, val label: String, val kind: StopKind) {
    FIRST("a1", "Endereço 1 · coleta", StopKind.PICKUP),
    SECOND("a2", "Endereço 2 · destino", StopKind.DROPOFF),
}

/**
 * O que aparece em cada oferta do Histórico de ofertas (pedido do dono, 26/12/2026): 3 linhas de
 * informações, sem repetir item (igual ao [CardLayout]: listas sem buracos, a posição é a ordem), e as
 * 2 linhas de endereço, cada uma com os itens ligados. Linha vazia ou sem valor lido não ocupa espaço.
 * Tocar na oferta continua abrindo todos os detalhes.
 */
data class OfferListLayout(
    val lines: Map<OfferListLine, List<OfferListItem>>,
    val addresses: Map<OfferListAddress, Set<AddressItem>>,
) {
    fun line(line: OfferListLine): List<OfferListItem> = lines[line].orEmpty()

    /** Itens da linha de endereço, sempre na ordem endereço, distância, tempo. */
    fun address(which: OfferListAddress): List<AddressItem> =
        addresses[which].orEmpty().let { on -> AddressItem.entries.filter { it in on } }

    /** Itens que ainda não estão em nenhuma linha. */
    val available: List<OfferListItem>
        get() = OfferListItem.entries.filter { item -> OfferListLine.entries.none { item in line(it) } }

    /**
     * Coloca [item] no espaço [index] de [line]. Espaço vazio: vai para o fim da linha. Ocupado: troca de
     * lugar com quem estava lá (se [item] vinha de outro espaço) ou devolve o ocupante aos disponíveis.
     */
    fun place(item: OfferListItem, line: OfferListLine, index: Int): OfferListLayout {
        val from = OfferListLine.entries.firstOrNull { item in line(it) }
        val lists = OfferListLine.entries.associateWith { line(it).toMutableList() }
        val target = lists.getValue(line)
        val occupant = target.getOrNull(index)
        when {
            occupant == item -> return this
            occupant == null -> {
                if (target.size >= line.slots && from != line) return this
                from?.let { lists.getValue(it).remove(item) }
                target.add(item)
            }
            from != null -> {
                val source = lists.getValue(from)
                source[source.indexOf(item)] = occupant
                target[index] = item
            }
            else -> target[index] = item
        }
        return copy(lines = lists)
    }

    fun remove(item: OfferListItem): OfferListLayout = copy(lines = lines.mapValues { it.value - item })

    /** Liga ou desliga um item da linha de endereço; todos desligados = a linha não aparece. */
    fun toggleAddress(which: OfferListAddress, item: AddressItem): OfferListLayout {
        val on = addresses[which].orEmpty()
        return copy(addresses = addresses + (which to if (item in on) on - item else on + item))
    }

    fun encode(): String = buildString {
        append("v1")
        OfferListLine.entries.forEach { l -> append(';').append(l.id).append('=').append(line(l).joinToString(",") { it.id }) }
        OfferListAddress.entries.forEach { a -> append(';').append(a.id).append('=').append(address(a).joinToString(",") { it.id }) }
    }

    companion object {
        /** A lista como era, com a coleta e o destino em linhas separadas (antes o destino saía cortado). */
        val DEFAULT = OfferListLayout(
            lines = mapOf(
                OfferListLine.LINE1 to listOf(
                    OfferListItem.KIND, OfferListItem.ACCEPTED, OfferListItem.PRICE, OfferListItem.DATE_TIME,
                ),
                OfferListLine.LINE2 to listOf(
                    OfferListItem.PER_KM, OfferListItem.PER_HOUR, OfferListItem.TOTAL_KM, OfferListItem.TOTAL_TIME,
                ),
                OfferListLine.LINE3 to emptyList(),
            ),
            addresses = OfferListAddress.entries.associateWith { setOf(AddressItem.ADDRESS) },
        )

        /** Lê o texto salvo; qualquer coisa estranha volta para o [DEFAULT]. */
        fun decode(text: String?): OfferListLayout {
            val parts = text.orEmpty().split(';')
            if (parts.first() != "v1") return DEFAULT
            val map = parts.drop(1).mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
            }.toMap()
            if (OfferListLine.entries.none { it.id in map }) return DEFAULT
            val used = mutableSetOf<OfferListItem>()
            return OfferListLayout(
                lines = OfferListLine.entries.associateWith { l ->
                    map[l.id].orEmpty().split(',').mapNotNull { OfferListItem.fromId(it.trim()) }
                        .distinct().filter { it !in used }.take(l.slots).also { used += it }
                },
                addresses = OfferListAddress.entries.associateWith { a ->
                    map[a.id].orEmpty().split(',').mapNotNull { AddressItem.fromId(it.trim()) }.toSet()
                },
            )
        }
    }
}

/** Texto de um item numa linha da oferta. */
data class OfferListCell(val item: OfferListItem, val text: String)

/** Textos das linhas de uma oferta da lista. */
object OfferListValues {
    private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
    private val dateTime = DateTimeFormatter.ofPattern("dd/MM HH:mm", PT_BR)
    private val hour = DateTimeFormatter.ofPattern("HH:mm", PT_BR)

    /** Linhas com algum valor, na ordem; a 1ª vai ao lado da cor do semáforo. */
    fun rows(o: EvaluatedOffer, accepted: Boolean, layout: OfferListLayout, zone: ZoneId): List<List<OfferListCell>> {
        val hasPlatform = OfferListItem.PLATFORM !in layout.available
        return OfferListLine.entries.map { l ->
            layout.line(l).mapNotNull { item ->
                // Sem tipo lido o item mostra o app; com o app já na lista, não repete.
                if (item == OfferListItem.KIND && o.raw.category == null && hasPlatform) return@mapNotNull null
                text(item, o, accepted, zone)?.let { OfferListCell(item, it) }
            }
        }.filter { it.isNotEmpty() }
    }

    /** Texto do item; null = sem valor lido (não aparece). */
    fun text(item: OfferListItem, o: EvaluatedOffer, accepted: Boolean, zone: ZoneId): String? {
        val m = o.metrics
        val raw = o.raw
        return when (item) {
            OfferListItem.KIND -> raw.category ?: raw.platform.label
            OfferListItem.PLATFORM -> raw.platform.label
            OfferListItem.ACCEPTED -> if (accepted) "✓ Aceita" else null
            OfferListItem.EXCLUSIVE -> if (CardValues.isExclusive(o)) CardValues.EXCLUSIVE_TAG else null
            OfferListItem.PRICE -> money(raw.price)
            OfferListItem.DATE_TIME -> dateTime.format(Instant.ofEpochMilli(raw.capturedAt).atZone(zone))
            OfferListItem.HOUR -> hour.format(Instant.ofEpochMilli(raw.capturedAt).atZone(zone))
            OfferListItem.PER_KM -> m.perKm?.let { money(it) + "/km" }
            OfferListItem.PER_HOUR -> m.perHour?.let { money(it) + "/h" }
            OfferListItem.PER_MIN -> CardValues.perMin(o)?.let { money(it) + "/min" }
            OfferListItem.TOTAL_KM -> m.totalKm?.let(::km)
            OfferListItem.TOTAL_TIME -> m.totalMin?.let { CardValues.duration(it) }
            OfferListItem.PICKUP -> leg("Busca", raw.pickupKm, raw.pickupMin)
            OfferListItem.TRIP -> leg("Viagem", raw.tripKm, raw.tripMin)
            OfferListItem.NET -> m.netProfit?.let { "Lucro " + money(it) }
            OfferListItem.NET_PER_KM -> m.netPerKm?.let { "Lucro " + money(it) + "/km" }
            OfferListItem.NET_PER_HOUR -> CardValues.netPerHour(o)?.let { "Lucro " + money(it) + "/h" }
            OfferListItem.NET_PERCENT -> CardValues.netPercent(o)?.let { "Lucro " + CardValues.num(it, 0) + "%" }
            OfferListItem.RATING -> raw.passengerRating?.let { "★ " + CardValues.num(it, 2) }
        }
    }

    /**
     * Linha de endereço com a letra do mapa (A = coleta, última = destino) e os itens ligados, pela mesma
     * regra do Card ([CardValues.addressRows]). Distância ou tempo sem leitura some; null = nada a mostrar.
     */
    fun address(o: EvaluatedOffer, which: OfferListAddress, items: List<AddressItem>): AddressRow? {
        val row = CardValues.addressRows(o, items).firstOrNull { it.kind == which.kind } ?: return null
        val cells = row.cells.filter { it.item == AddressItem.ADDRESS || '—' !in it.text }
        return if (cells.isEmpty()) null else row.copy(cells = cells)
    }

    private fun leg(name: String, km: Double?, min: Int?): String? =
        listOfNotNull(km?.let(::km), min?.let { "$it min" }).takeIf { it.isNotEmpty() }?.joinToString(" / ", "$name ")

    private fun km(v: Double) = CardValues.num(v, 1) + " km"

    /** "R$ 28,96" / "-R$ 5,00". */
    private fun money(v: Double): String =
        CardValues.money(kotlin.math.abs(v)).let { if (v < 0 && !it.endsWith(" 0,00")) "-$it" else it }
}
