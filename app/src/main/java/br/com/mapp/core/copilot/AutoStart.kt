package br.com.mapp.core.copilot

import br.com.mapp.core.model.Platform
import java.text.Normalizer

/** Motorista online ou offline, lido na tela inicial do app de corrida. */
enum class OnlineState { ONLINE, OFFLINE }

/** Leitura da tela inicial: [platform] com o motorista [state] (publicado pelo leitor no `OfferBus`). */
data class RideOnline(val platform: Platform, val state: OnlineState)

/**
 * Online/offline nos textos da tela (árvore de Acessibilidade). A Uber entrega a tela inicial como texto
 * ("Página inicial", "R$ 0,00", "Você está online") — só o cartão da oferta é que não vem. A tela nova
 * (print de 08/12/2026) só tem "Procurando viagens" embaixo; valem as mesmas variações da tela inicial
 * do `reader/parser/TripScreens` (procurando/pesquisando/buscando viagem ou corrida).
 * 99 (prints de 25 e 26/12/2026): botão "Conectar" = offline, "Buscando" = online — só a palavra inteira.
 * inDrive ainda sem print da tela inicial: null.
 */
object OnlineScreen {

    /** Comparadas só com as letras, sem acento e sem espaço ("viage" pega viagem e viagens). */
    private val UBER_ONLINE = listOf(
        "voceestaonline", "youreonline", "youareonline",
        "procurandoviage", "procurandocorrida", "pesquisandoviage", "pesquisandocorrida",
        "buscandoviage", "buscandocorrida", "encontrandoviage",
        "findingtrips", "lookingfortrips", "searchingfortrips",
    )
    private val UBER_OFFLINE = listOf("voceestaoffline", "youreoffline", "youareoffline")

    fun detect(platform: Platform, texts: List<String>): OnlineState? {
        if (platform == Platform.INDRIVE) return null
        var online = false
        var offline = false
        if (platform == Platform.NINETY_NINE) {
            val words = texts.map(::compact)
            online = "buscando" in words
            offline = "conectar" in words
        }
        if (platform == Platform.UBER) for (text in texts) {
            val t = compact(text)
            if (UBER_ONLINE.any { t.contains(it) }) online = true
            if (UBER_OFFLINE.any { t.contains(it) }) offline = true
        }
        return when {
            online && !offline -> OnlineState.ONLINE
            offline && !online -> OnlineState.OFFLINE
            else -> null // os dois na tela (transição) ou nenhum: não decide nada
        }
    }

    /** Só as letras: "Você está  online" → "voceestaonline", "You’re online" → "youreonline". */
    private fun compact(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z]"), "")
}

enum class AutoStartAction {
    /** Ligar o copiloto agora. */
    START,
    /** Motorista ficou offline: a pausa do "parei à mão" acaba (próximo online liga de novo). */
    WAKE,
    NONE,
}

/** Por que o copiloto automático não ligou com a Uber online (aparece no Registro e nos Ajustes). */
enum class AutoStartWait {
    /** Chave *Ligar sozinho com a Uber online* desligada. */
    DISABLED,
    /** Copiloto já ligado. */
    RUNNING,
    /** Parado à mão há pouco ([AutoStart.snoozed]). */
    SNOOZED,
    /** Tentou há menos de [AutoStart.RETRY_MS]. */
    RETRY,
}

/**
 * Copiloto automático: a Uber aberta com o motorista online liga o copiloto sozinho.
 *
 * Parar o copiloto à mão (segurar o "M", "Parar" na notificação ou na tela inicial) **pausa** o
 * automático — senão o copiloto voltaria na hora, com a Uber ainda mostrando "Você está online". A pausa
 * acaba quando o motorista fica offline na Uber, quando liga o copiloto à mão, quando a Uber fica
 * [AWAY_MS] sem aparecer online depois da parada (fechou a Uber, foi embora, outro dia) ou, no máximo,
 * em [SNOOZE_MS].
 */
object AutoStart {

    /** Pausa do "parei à mão" vale no máximo isto (dia seguinte liga normalmente). */
    const val SNOOZE_MS = 12 * 60 * 60_000L

    /**
     * Uber sem aparecer online por isto depois da parada à mão: a pausa acaba e a próxima tela online liga
     * (08/12/2026: a pausa só acabava lendo "Você está offline", e quem fechava a Uber sem passar pela
     * tela offline ficava até 12 h sem o copiloto ligar sozinho).
     */
    const val AWAY_MS = 30 * 60_000L

    /** Tentativa que não ligou (assinatura, Android recusou): só tenta de novo depois disto. */
    const val RETRY_MS = 30_000L

    /**
     * @param snoozedAt quando o copiloto foi parado à mão (0 = sem pausa).
     * @param lastTryAt última tentativa de ligar sozinho (0 = nenhuma).
     * @param lastSeenAt leitura anterior da tela inicial desse app (online ou offline; 0 = nenhuma desde
     *   que o MApp abriu). Padrão: agora (a Uber não saiu da tela).
     */
    fun decide(
        enabled: Boolean,
        state: OnlineState,
        copilotRunning: Boolean,
        snoozedAt: Long,
        lastTryAt: Long,
        now: Long,
        lastSeenAt: Long = now,
    ): AutoStartAction = when {
        state == OnlineState.OFFLINE -> if (snoozedAt > 0L) AutoStartAction.WAKE else AutoStartAction.NONE
        waitReason(enabled, copilotRunning, snoozedAt, lastTryAt, now, lastSeenAt) != null -> AutoStartAction.NONE
        else -> AutoStartAction.START
    }

    /** Com a Uber online: o que segura o copiloto automático (null = liga). */
    fun waitReason(
        enabled: Boolean,
        copilotRunning: Boolean,
        snoozedAt: Long,
        lastTryAt: Long,
        now: Long,
        lastSeenAt: Long = now,
    ): AutoStartWait? = when {
        !enabled -> AutoStartWait.DISABLED
        copilotRunning -> AutoStartWait.RUNNING
        snoozed(snoozedAt, now, lastSeenAt) -> AutoStartWait.SNOOZED
        lastTryAt > 0L && now - lastTryAt in 0 until RETRY_MS -> AutoStartWait.RETRY
        else -> null
    }

    /** Pausa do "parei à mão" ainda valendo (ver [AWAY_MS] e [SNOOZE_MS]). */
    fun snoozed(snoozedAt: Long, now: Long, lastSeenAt: Long = now): Boolean =
        snoozedAt > 0L && now - snoozedAt in 0 until SNOOZE_MS && !awayAfterStop(snoozedAt, now, lastSeenAt)

    /** A Uber ficou [AWAY_MS] sem aparecer online depois da parada (leitura anterior ou a parada, a mais nova). */
    fun awayAfterStop(snoozedAt: Long, now: Long, lastSeenAt: Long): Boolean =
        now - maxOf(snoozedAt, lastSeenAt) >= AWAY_MS
}
