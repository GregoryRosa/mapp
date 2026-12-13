package br.com.mapp.core.zone

import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.geo.Geo
import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToLong

/**
 * Faixa de horário de uma zona de atuação, em minutos do dia (0 = 00:00 … 1439 = 23:59).
 * [from] entra, [to] não (06:00–22:00: chegar às 22:00 já é fora). [from] > [to] vira a meia-noite
 * (18:00–02:00). [from] == [to] = o dia todo.
 */
data class WorkHours(val from: Int, val to: Int) {
    init {
        require(from in 0 until DAY && to in 0 until DAY) { "minuto do dia fora de 0..1439" }
    }

    val isAllDay: Boolean get() = from == to

    fun contains(minuteOfDay: Int): Boolean = when {
        isAllDay -> true
        from < to -> minuteOfDay in from until to
        else -> minuteOfDay >= from || minuteOfDay < to
    }

    val label: String get() = if (isAllDay) "Dia todo" else "${hhmm(from)}–${hhmm(to)}"

    companion object {
        const val DAY = 24 * 60

        fun hhmm(minuteOfDay: Int): String {
            val m = ((minuteOfDay % DAY) + DAY) % DAY
            return "%02d:%02d".format(m / 60, m % 60)
        }
    }
}

/**
 * **Zona de atuação** (Zonas → Zonas de atuação, pedido do dono, 13/12/2026): área desenhada no mapa
 * onde o motorista quer terminar as corridas. Com pelo menos uma ligada, o Card só fica verde se o
 * destino cair dentro de uma delas e a chegada estiver na faixa de horário dela ([hours]; null = dia
 * todo). [id] = momento da criação (ms). [polygon] em ordem, sem repetir o 1º ponto no fim.
 */
data class WorkZone(
    val id: Long,
    val name: String,
    val polygon: List<GeoPoint>,
    val hours: WorkHours? = null,
    val enabled: Boolean = true,
) {
    val hoursLabel: String get() = hours?.label ?: "Dia todo"
}

/** O que as zonas de atuação dizem do destino da oferta. */
sealed interface WorkCheck {
    /** Nenhuma zona ligada: o semáforo fica como sempre. */
    data object Off : WorkCheck

    /** Destino ainda não localizado (1ª etapa, ou endereço que o Geocoder não achou): não fica verde. */
    data object Unknown : WorkCheck

    /** Destino dentro de [zone], chegando no horário dela. */
    data class Inside(val zone: WorkZone) : WorkCheck

    /** Destino dentro de [zone], mas a chegada prevista ([arrival], ms) fica fora do horário dela. */
    data class OutOfHours(val zone: WorkZone, val arrival: Long) : WorkCheck

    /** Destino fora de todas as zonas ligadas. */
    data object Outside : WorkCheck
}

/** Como o Card mostra o motivo gerado aqui ([WorkZones.kindOf]). */
enum class WorkReason { INSIDE, BAD, PENDING }

object WorkZones {

    /** Zonas que valem: ligadas e com área (3+ pontos). */
    fun active(zones: List<WorkZone>): List<WorkZone> = zones.filter { it.enabled && it.polygon.size >= 3 }

    /**
     * Chegada prevista ao destino: hora da oferta + busca + viagem (minutos do Card; o que faltar sai
     * da velocidade, como no [OfferEvaluator.legs]). Sem nenhum tempo = a hora da oferta.
     */
    fun arrivalAt(raw: RawOffer): Long {
        val minutes = (OfferEvaluator.pickupLeg(raw).minutes ?: 0.0) + (OfferEvaluator.tripLeg(raw).minutes ?: 0.0)
        return raw.capturedAt + (minutes * 60_000).roundToLong()
    }

    fun minuteOfDay(at: Long, zone: ZoneId): Int {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        return t.hour * 60 + t.minute
    }

    /**
     * Confere o destino ([dropoff]) com as zonas ligadas: dentro de alguma no horário = [WorkCheck.Inside];
     * dentro só de zona fora do horário = [WorkCheck.OutOfHours] (a 1ª que contém); fora de todas =
     * [WorkCheck.Outside].
     */
    fun check(zones: List<WorkZone>, dropoff: GeoPoint?, arrival: Long, zone: ZoneId): WorkCheck {
        val on = active(zones)
        if (on.isEmpty()) return WorkCheck.Off
        if (dropoff == null) return WorkCheck.Unknown
        val containing = on.filter { Geo.contains(it.polygon, dropoff) }
        if (containing.isEmpty()) return WorkCheck.Outside
        val minute = minuteOfDay(arrival, zone)
        containing.firstOrNull { it.hours?.contains(minute) ?: true }?.let { return WorkCheck.Inside(it) }
        return WorkCheck.OutOfHours(containing.first(), arrival)
    }

    fun check(zones: List<WorkZone>, offer: EvaluatedOffer, zone: ZoneId): WorkCheck =
        check(zones, offer.dropoff, arrivalAt(offer.raw), zone)

    /**
     * Semáforo com as zonas de atuação: fora da zona ou do horário = **vermelho** (motivo no topo);
     * destino ainda não localizado = no máximo amarelo; dentro e no horário = o semáforo de sempre
     * (verde só se o perfil também der verde). Sem zona ligada, a oferta volta igual.
     */
    fun apply(offer: EvaluatedOffer, zones: List<WorkZone>, zone: ZoneId): EvaluatedOffer {
        val check = check(zones, offer, zone)
        val reason = reason(check, zone) ?: return offer
        return when (check) {
            WorkCheck.Off -> offer
            is WorkCheck.Inside -> offer.copy(reasons = offer.reasons + reason)
            WorkCheck.Unknown -> offer.copy(
                signal = if (offer.signal == Signal.GREEN) Signal.YELLOW else offer.signal,
                reasons = offer.reasons + reason,
            )
            WorkCheck.Outside, is WorkCheck.OutOfHours -> offer.copy(signal = Signal.RED, reasons = listOf(reason) + offer.reasons)
        }
    }

    const val OUTSIDE = "Destino fora das zonas de atuação"
    const val PENDING = "Zona de atuação: destino ainda não localizado"
    private const val INSIDE_PREFIX = "Destino na zona de atuação "
    private const val HOURS_MARK = "fora do horário da zona de atuação "

    /** Motivo mostrado no Card e no histórico (null = sem zona ligada). */
    fun reason(check: WorkCheck, zone: ZoneId): String? = when (check) {
        WorkCheck.Off -> null
        WorkCheck.Unknown -> PENDING
        WorkCheck.Outside -> OUTSIDE
        is WorkCheck.Inside -> INSIDE_PREFIX + check.zone.name
        is WorkCheck.OutOfHours ->
            "Chega ~${WorkHours.hhmm(minuteOfDay(check.arrival, zone))}: $HOURS_MARK${check.zone.name} (${check.zone.hoursLabel})"
    }

    /** Qual dos motivos acima é [reason] (null = não é de zona de atuação). */
    fun kindOf(reason: String): WorkReason? = when {
        reason == OUTSIDE || reason.contains(HOURS_MARK) -> WorkReason.BAD
        reason == PENDING -> WorkReason.PENDING
        reason.startsWith(INSIDE_PREFIX) -> WorkReason.INSIDE
        else -> null
    }

    /**
     * Frase da voz quando o destino é localizado depois do 1º aviso (que, com zona ligada, sai sempre
     * sem o destino): fora = "Vermelho…", dentro com o Card verde = "Verde…"; dentro e amarelo/vermelho
     * pelo perfil ou ainda sem destino = nada (o 1º aviso já disse a cor).
     */
    fun spoken(check: WorkCheck, signal: Signal): String? = when (check) {
        WorkCheck.Outside -> "Vermelho. Destino fora da zona de atuação"
        is WorkCheck.OutOfHours -> "Vermelho. Chega fora do horário da zona ${check.zone.name}"
        is WorkCheck.Inside -> if (signal == Signal.GREEN) "Verde. Destino na zona ${check.zone.name}" else null
        WorkCheck.Off, WorkCheck.Unknown -> null
    }

    fun upsert(zones: List<WorkZone>, zone: WorkZone): List<WorkZone> =
        if (zones.any { it.id == zone.id }) zones.map { if (it.id == zone.id) zone else it } else zones + zone

    fun remove(zones: List<WorkZone>, id: Long): List<WorkZone> = zones.filterNot { it.id == id }

    /** Nome sem tabulação nem quebra de linha (o [WorkZoneCodec] usa as duas), máx. 60 letras. */
    fun cleanName(name: String): String =
        name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(MAX_NAME)

    const val MAX_NAME = 60
}

/**
 * Texto salvo no aparelho: uma linha por zona,
 * "v1<TAB>id<TAB>ligada(1/0)<TAB>de<TAB>até<TAB>nome<TAB>lat,lon;lat,lon;…" (de/até vazios = dia todo).
 */
object WorkZoneCodec {
    private const val SEP = "\t"

    fun encode(zones: List<WorkZone>): String = zones.joinToString("\n") { z ->
        listOf(
            "v1",
            z.id.toString(),
            if (z.enabled) "1" else "0",
            z.hours?.from?.toString() ?: "",
            z.hours?.to?.toString() ?: "",
            WorkZones.cleanName(z.name),
            z.polygon.joinToString(";") { "${it.lat},${it.lon}" },
        ).joinToString(SEP)
    }

    /** Linhas inválidas são ignoradas (não derrubam as outras). */
    fun decode(text: String?): List<WorkZone> {
        if (text.isNullOrBlank()) return emptyList()
        return text.split('\n').mapNotNull { row ->
            val c = row.split(SEP)
            if (c.size < 7 || c[0] != "v1") return@mapNotNull null
            val id = c[1].toLongOrNull() ?: return@mapNotNull null
            val from = c[3].toIntOrNull()
            val to = c[4].toIntOrNull()
            val hours = if (from != null && to != null && from in 0 until WorkHours.DAY && to in 0 until WorkHours.DAY) {
                WorkHours(from, to)
            } else {
                null
            }
            val polygon = c[6].split(';').mapNotNull { p ->
                val ll = p.split(',')
                val lat = ll.getOrNull(0)?.toDoubleOrNull()
                val lon = ll.getOrNull(1)?.toDoubleOrNull()
                if (lat != null && lon != null) GeoPoint(lat, lon) else null
            }
            if (polygon.size < 3) return@mapNotNull null
            WorkZone(id = id, name = c[5], polygon = polygon, hours = hours, enabled = c[2] != "0")
        }
    }
}
