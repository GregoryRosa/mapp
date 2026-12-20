package br.com.mapp.core.shift

import br.com.mapp.core.repo.OfferRecord
import kotlin.math.abs

/**
 * Corrida que ficou **em andamento numa jornada já encerrada** (pedido do dono, 20/12/2026): a jornada
 * foi encerrada com a corrida aberta e ela ficou presa no "1 em andamento · soma no ganho ao finalizar",
 * sem jeito de finalizar — o ✓/✕ das Atividades só mexe na jornada aberta. Desde então o encerramento
 * é recusado com corrida aberta ([ManualRide.endBlocked]); esta parte resolve as que já ficaram presas.
 */
data class StrandedRide(
    /** Início da jornada encerrada que tem a corrida (identifica a jornada no histórico). */
    val shiftStartedAt: Long,
    val trip: ShiftTrip,
) {
    /** "UberX · R$ 23,40". */
    val label: String get() = ManualRide.label(trip).orEmpty()
}

object StrandedRides {

    /** Corridas abertas nas jornadas encerradas, da mais nova para a mais antiga. */
    fun of(history: List<Shift>): List<StrandedRide> =
        history.flatMap { s -> s.trips.filter { !it.finished }.map { StrandedRide(s.startedAt, it) } }
            .sortedByDescending { it.trip.atMillis }

    /**
     * Fecha [ride] na jornada dela: [finished] = true entra no ganho/lucro daquela jornada (com a % dos
     * custos fixos gravada nela); false sai da jornada. As outras jornadas não mudam.
     */
    fun close(history: List<Shift>, ride: StrandedRide, finished: Boolean): List<Shift> =
        history.map {
            if (it.startedAt == ride.shiftStartedAt) it.closeTrip(ride.trip.atMillis, ride.trip.platform, finished) else it
        }

    /**
     * Oferta aceita do histórico que virou esta corrida (mesmo app e valor, vista de 60 min antes a 1 min
     * depois da contagem — a regra do [Shift.tripIndexFor]), a mais perto. Usada para tirar a marca de
     * aceita quando a corrida "não aconteceu". null = nenhuma.
     */
    fun offerFor(ride: StrandedRide, offers: List<OfferRecord>): OfferRecord? {
        val t = ride.trip
        return offers.asSequence()
            .filter { it.accepted == true }
            .filter { it.evaluated.raw.platform == t.platform && abs(it.evaluated.raw.price - t.price) < 0.005 }
            .filter { it.evaluated.raw.capturedAt in (t.atMillis - Shift.MATCH_AFTER_MS)..(t.atMillis + Shift.MATCH_BEFORE_MS) }
            .minByOrNull { abs(it.evaluated.raw.capturedAt - t.atMillis) }
    }
}
