package br.com.mapp.core.copilot

import br.com.mapp.core.model.Platform

/**
 * Online/offline de cada app de corrida, pela última tela inicial lida. O motorista roda em mais de um
 * (Uber e 99): ficar offline num deles não é parar de trabalhar se o outro continua online.
 *
 * Na Uber, online vale até a tela offline ser lida (na dúvida, a jornada não pausa). Nos outros apps vale
 * por [FRESH_MS] desde a última leitura: app fechado sem passar pela tela offline não segura para sempre.
 */
class OnlineApps {
    private class Seen(val state: OnlineState, val at: Long)

    private val seen = HashMap<Platform, Seen>()

    /** Guarda a leitura; true = o app acabou de ficar offline (não estava antes). */
    fun read(reading: RideOnline, now: Long): Boolean {
        val was = seen.put(reading.platform, Seen(reading.state, now))
        return reading.state == OnlineState.OFFLINE && was?.state == OnlineState.ONLINE
    }

    /** Outro app, fora [platform], está online? */
    fun otherOnline(platform: Platform, now: Long): Boolean =
        seen.any { (app, s) -> app != platform && s.state == OnlineState.ONLINE && (app == Platform.UBER || now - s.at < FRESH_MS) }

    /** A última tela inicial lida de [platform] era offline? (nunca lida = não) */
    fun isOffline(platform: Platform): Boolean = seen[platform]?.state == OnlineState.OFFLINE

    companion object {
        const val FRESH_MS = 30 * 60_000L
    }
}
