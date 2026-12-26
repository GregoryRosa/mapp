package br.com.mapp.reader.parser

import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.TripEvent
import br.com.mapp.core.model.TripStage

/**
 * Tela da 99 durante a corrida (prints do dono, 26/12/2026). O botão verde/azul/amarelo diz a etapa, mas
 * na 99 ele **fica escondido**: o motorista precisa arrastar o painel de baixo para cima. Com o painel
 * recolhido sobra só a navegação ("7 min · 3 km", "Chegada prevista: 06:45"), igual na busca e na viagem.
 */
data class NinetyNineScreen(val kind: Kind, val passenger: String? = null, val km: Double? = null) {
    enum class Kind {
        /** "Cheguei no embarque": indo buscar. */
        PICKUP,
        /** "Por favor, aguarde" / "Iniciar com PIN" / "Iniciar corrida": no local, esperando. */
        WAITING,
        /** "Finalizar corrida": passageiro a bordo. */
        RIDING,
        /** Só a navegação: busca ou viagem — quem decide é o [NinetyNineTrip], pelo que veio antes. */
        NAVIGATION,
    }

    companion object {
        /** "4,89★ • 891 corridas": a linha logo abaixo do nome do passageiro. */
        private val RIDES = Regex("""\b\d[\d.]*\s*corridas?\b""")
        private val NAME = Regex("""^\p{Lu}[\p{L}'’]+(?:\s+\p{L}[\p{L}'’.]*){0,3}$""")

        /** [fromOcr] = imagem (o que está visível). A navegação sozinha só vale pela imagem. */
        fun detect(lines: List<String>, fromOcr: Boolean): NinetyNineScreen? {
            val keys = lines.map { l -> ParseUtils.fold(l).filter { it.isLetterOrDigit() } }
            fun has(vararg words: String) = keys.any { k -> words.any { k.startsWith(it) } }
            val kind = when {
                has("chegueinoembarque", "chegueiaoembarque") -> Kind.PICKUP
                has("porfavoraguarde", "iniciarcompin", "iniciarcorrida") -> Kind.WAITING
                has("finalizarcorrida") -> Kind.RIDING
                fromOcr && keys.any { it.contains("chegadaprevista") } -> Kind.NAVIGATION
                else -> return null
            }
            return NinetyNineScreen(kind, passengerName(lines), if (kind == Kind.WAITING) null else remainingKm(lines))
        }

        private fun passengerName(lines: List<String>): String? {
            val at = lines.indexOfFirst { RIDES.containsMatchIn(ParseUtils.fold(it)) }
            for (i in at - 1 downTo maxOf(0, at - 3)) {
                val text = ParseUtils.normalize(lines[i]).trim { !it.isLetterOrDigit() }
                if (text.none { it.isLetter() }) continue // nota sozinha ("4,89")
                return if (NAME.matches(text)) ParseUtils.fold(text).takeWhile { it.isLetter() }.takeIf { it.length >= 2 } else null
            }
            return null
        }

        /** "7 min · 3 km" do painel — não a distância da próxima curva ("9 m"). */
        private fun remainingKm(lines: List<String>): Double? = lines.firstNotNullOfOrNull { raw ->
            val line = ParseUtils.cleanOcrLine(raw)
            if (ParseUtils.findDurations(line).isEmpty()) null else ParseUtils.findDistances(line).firstOrNull()?.value
        }
    }
}

/**
 * Transforma as telas da 99 em etapas da corrida, também com o painel recolhido (sem botão nem nome):
 *  - navegação logo depois de uma oferta (ou da corrida anterior, com oferta vista durante ela) = indo buscar;
 *  - navegação depois da espera no embarque = passageiro a bordo; sem ter lido a espera, vale o salto dos
 *    km (chegou a ≤ [NEAR_KM] da coleta e a rota passou a ter bem mais);
 *  - navegação sem nada disso não diz nada (a 99 também navega sem corrida).
 * Usado só na main thread. Kotlin puro: testes em NinetyNineScreensTest.
 */
class NinetyNineTrip {
    private enum class State { NONE, PICKUP, WAITING, RIDING }

    private var state = State.NONE
    private var offerAt: Long? = null
    private var offerPickupKm: Double? = null
    /** A última oferta apareceu com passageiro a bordo: se aceita, começa depois do fim desta corrida. */
    private var queued = false
    private var idleFrom: Long? = null
    private var idleReads = 0
    private var minKm: Double? = null
    private var jumps = 0

    /** Oferta da 99 no Card. */
    fun onOffer(offer: RawOffer, now: Long) {
        if (offer.platform != Platform.NINETY_NINE) return
        offerAt = now
        offerPickupKm = offer.pickupKm
        queued = state != State.NONE
        idleReads = 0
        idleFrom = null
    }

    /** [stage] = fim, cancelamento ou tela inicial (`TripScreens`); [screen] = tela da corrida. */
    fun read(stage: TripEvent?, screen: NinetyNineScreen?, now: Long): TripEvent? {
        when (stage?.stage) {
            TripStage.FINISHED, TripStage.CANCELLED -> {
                moveTo(State.NONE)
                return stage
            }
            TripStage.IDLE -> {
                val from = idleFrom ?: now.also { idleFrom = it }
                // Voltou a buscar: a oferta foi recusada ou expirou. Parada nela: não há corrida.
                if (++idleReads >= 2) offerAt = null
                if (now - from >= IDLE_MS) moveTo(State.NONE)
                return stage
            }
            else -> Unit
        }
        if (screen == null) return null
        idleFrom = null
        idleReads = 0
        when (screen.kind) {
            NinetyNineScreen.Kind.PICKUP -> moveTo(State.PICKUP)
            NinetyNineScreen.Kind.WAITING -> moveTo(State.WAITING)
            NinetyNineScreen.Kind.RIDING -> moveTo(State.RIDING)
            NinetyNineScreen.Kind.NAVIGATION -> when (state) {
                State.WAITING -> moveTo(State.RIDING)
                State.PICKUP -> if (leftPickup(screen.km)) moveTo(State.RIDING)
                State.NONE -> if (screen.passenger != null || accepted(screen.km, now)) moveTo(State.PICKUP)
                State.RIDING -> Unit
            }
        }
        val out = when (state) {
            State.NONE -> return null
            State.RIDING -> TripStage.ON_TRIP
            else -> TripStage.ACCEPTED
        }
        if (state == State.PICKUP) screen.km?.let { minKm = minOf(minKm ?: it, it) }
        return TripEvent(out, screen.passenger, screen.km, Platform.NINETY_NINE)
    }

    fun reset() {
        moveTo(State.NONE)
        offerAt = null
    }

    private fun moveTo(next: State) {
        if (next == state) return
        // Corrida começou: a oferta dela já foi usada (a que vier com passageiro a bordo é a da fila).
        if (state == State.NONE && next != State.NONE) offerAt = null
        state = next
        minKm = null
        jumps = 0
    }

    private fun accepted(km: Double?, now: Long): Boolean {
        val at = offerAt ?: return false
        if (now - at > (if (queued) QUEUED_MS else FRESH_MS)) return false
        val pickup = offerPickupKm
        // Rota bem mais longa que a busca da oferta: é a 99 navegando para outro lugar.
        return queued || km == null || pickup == null || km <= pickup * 1.5 + 1.0
    }

    /** Dois quadros seguidos com o salto: um "0,2 km" mal lido não embarca ninguém. */
    private fun leftPickup(km: Double?): Boolean {
        val near = minKm ?: return false
        if (km == null) return false
        jumps = if (near <= NEAR_KM && km >= near + JUMP_KM) jumps + 1 else 0
        return jumps >= 2
    }

    companion object {
        const val FRESH_MS = 90_000L
        const val QUEUED_MS = 60 * 60_000L
        const val IDLE_MS = 10_000L
        const val NEAR_KM = 0.3
        const val JUMP_KM = 1.5
    }
}
