package br.com.mapp.core.sound

/** Som tocado quando uma oferta aparece no Card. */
enum class OfferSound { STOP, GREAT, EXCLUSIVE }

/**
 * Qual som toca para a oferta (um só, antes da voz):
 * - **parada no caminho** ("1 parada" no cartão da Uber) com o aviso ligado → som de parada, para o
 *   motorista decidir se recusa (o MApp nunca recusa sozinho);
 * - senão, tudo verde no Card → som de corrida ótima;
 * - senão, **corrida exclusiva** (selo "Exclusivo" da Uber, a que conta na taxa de aceitação — pedido do
 *   dono, 10/12/2026) com o aviso ligado → som de exclusiva.
 * O aviso de parada vem antes: corrida ótima com parada toca só o aviso de parada. Corrida ótima vale mais
 * que a exclusiva: ela já é para aceitar, e o aviso de exclusiva serve para a corrida que dá vontade de recusar.
 */
object OfferSounds {
    /** Som padrão do aviso de parada (diferente do Sino da corrida ótima). */
    val STOP_DEFAULT: GreatSound = GreatSound.DOUBLE_BEEP

    /** Som padrão do aviso de corrida exclusiva (diferente dos outros dois). */
    val EXCLUSIVE_DEFAULT: GreatSound = GreatSound.RISE

    fun pick(
        hasStops: Boolean,
        allGreen: Boolean,
        stopSound: GreatSound,
        exclusive: Boolean = false,
        exclusiveSound: GreatSound = GreatSound.OFF,
    ): OfferSound? = when {
        hasStops && stopSound != GreatSound.OFF -> OfferSound.STOP
        allGreen -> OfferSound.GREAT
        exclusive && exclusiveSound != GreatSound.OFF -> OfferSound.EXCLUSIVE
        else -> null
    }
}
