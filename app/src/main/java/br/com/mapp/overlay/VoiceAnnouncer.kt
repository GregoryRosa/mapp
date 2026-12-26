package br.com.mapp.overlay

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.util.Log
import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.ZoneHit
import br.com.mapp.core.voice.VoiceItem
import br.com.mapp.core.voice.VoicePhrase
import java.util.Locale

/**
 * Aviso por voz da oferta: fala os itens escolhidos em Card → Voz, na ordem escolhida
 * ([VoicePhrase], `OverlayPrefs.voiceLayout`); de fábrica "Verde. 2,10 reais o quilômetro." + alertas (R5).
 */
class VoiceAnnouncer(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private var ready = false
    private var failed = false

    /** Texto do botão Ouvir tocado antes de a voz do celular ficar pronta. */
    private var pending: String? = null

    /** Itens já ditos da oferta na tela: o que for lido depois é dito uma vez só. */
    private var said: Set<VoiceItem> = emptySet()
    private val tts: TextToSpeech = TextToSpeech(appContext, this)

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "TextToSpeech indisponível ($status)")
            failed = true
            return
        }
        val lang = tts.setLanguage(PT_BR)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.w(TAG, "Voz pt-BR não instalada; usando idioma padrão do TTS")
        }
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        ready = true
        pending?.let { say(it) }
        pending = null
    }

    /**
     * [delayMs] = espera antes de falar (som de corrida ótima tocando). [filters] = nomes dos filtros
     * do Card que casaram e têm "falar o nome" (Card → Filtros).
     */
    fun announce(offer: EvaluatedOffer, delayMs: Long = 0, filters: List<String> = emptyList()) {
        val phrase = VoicePhrase.first(offer, OverlayPrefs.voiceLayout(appContext), filters)
        said = phrase.items
        if (!isOn() || phrase.text.isEmpty()) return
        if (delayMs > 0) {
            tts.playSilentUtterance(delayMs, TextToSpeech.QUEUE_FLUSH, "$UTTERANCE_ID-pausa")
            tts.speak(phrase.text, TextToSpeech.QUEUE_ADD, null, UTTERANCE_ID)
        } else {
            tts.speak(phrase.text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        }
    }

    /**
     * Mesma oferta completada por outro quadro (endereço, tempo ou km que faltava): fala só o item
     * escolhido que ainda não tinha sido dito, sem cortar a fala. [delayMs] como no [announce].
     */
    fun announceLate(offer: EvaluatedOffer, delayMs: Long = 0) {
        val phrase = VoicePhrase.late(offer, OverlayPrefs.voiceLayout(appContext), said)
        if (phrase.text.isEmpty()) return
        said = said + phrase.items
        if (!isOn()) return
        if (delayMs > 0) tts.playSilentUtterance(delayMs, TextToSpeech.QUEUE_ADD, "$UTTERANCE_ID-pausa")
        tts.speak(phrase.text, TextToSpeech.QUEUE_ADD, null, "$UTTERANCE_ID-depois")
    }

    /** Filtro que só casou depois do 1º aviso (endereço lido noutro quadro): entra na fila, não corta a fala. */
    fun announceFilters(names: List<String>) {
        if (names.isEmpty() || !isOn() || VoiceItem.FILTERS !in OverlayPrefs.voiceLayout(appContext)) return
        tts.speak(VoicePhrase.sentence(names), TextToSpeech.QUEUE_ADD, null, "$UTTERANCE_ID-filtro")
    }

    /** Alerta de zona que só ficou conhecido depois do 1º aviso (entra na fila, não corta a fala). */
    fun announceZones(hits: List<ZoneHit>) {
        if (!isOn() || VoiceItem.ZONES !in OverlayPrefs.voiceLayout(appContext)) return
        val text = VoicePhrase.zones(hits) ?: return
        tts.speak("$text.", TextToSpeech.QUEUE_ADD, null, UTTERANCE_ID + "-zona")
    }

    /** Cor nova pela zona de atuação, com o destino localizado depois ("Vermelho. Destino fora da zona…"). */
    fun announceWorkZone(text: String) {
        val layout = OverlayPrefs.voiceLayout(appContext)
        if (!isOn() || (VoiceItem.SIGNAL !in layout && VoiceItem.ZONES !in layout)) return
        tts.speak("$text.", TextToSpeech.QUEUE_ADD, null, UTTERANCE_ID + "-atuacao")
    }

    /** Botão Ouvir (Card → Voz): fala mesmo com a voz desligada. false = o celular não tem voz instalada. */
    fun say(text: String): Boolean {
        if (ready) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "$UTTERANCE_ID-teste") else pending = text
        return !failed
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    private fun isOn(): Boolean = ready && OverlayPrefs.isVoiceEnabled(appContext)

    private companion object {
        const val TAG = "MApp/Voice"
        const val UTTERANCE_ID = "mapp-offer"
        val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
    }
}
