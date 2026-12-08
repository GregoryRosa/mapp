package br.com.mapp.core.bus

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Conta as telas do MApp abertas na frente: [started] no `onStart`, [stopped] no `onStop`. Duas ao mesmo
 * tempo (a nova abre antes de a velha parar) continuam "aberto"; [stopped] a mais nunca fica negativo.
 * Em **janela flutuante ou tela dividida** ([windowed]) o MApp não cobre a tela — com a janela flutuante
 * minimizada na bolha do celular ele nem aparece, mas o Android continua com a tela "aberta" — e o "M"
 * fica à vista (08/12/2026: com o MApp numa janela flutuante, o "M" podia ficar escondido por cima da Uber).
 */
class ScreenCounter {
    private var count = 0
    private var inWindow = false
    private val state = MutableStateFlow(false)
    val open: StateFlow<Boolean> = state.asStateFlow()

    @Synchronized
    fun started(windowed: Boolean = false) {
        count++
        inWindow = windowed
        publish()
    }

    @Synchronized
    fun stopped() {
        count = (count - 1).coerceAtLeast(0)
        publish()
    }

    /** Entrou ou saiu da janela flutuante / tela dividida com a tela aberta. */
    @Synchronized
    fun windowed(on: Boolean) {
        inWindow = on
        publish()
    }

    private fun publish() {
        state.value = count > 0 && !inWindow
    }
}

/**
 * **Tela do MApp na frente** (pedido do dono, 06/12/2026): o ícone flutuante "M" some com zoom quando o app
 * abre e volta com zoom quando ele sai da tela (minimizado, Uber na frente), como o ícone da Uber.
 * `ui/MainActivity` avisa no onStart/onStop e na troca de janela flutuante/tela dividida — só a tela
 * principal: a `NavLinkActivity` invisível não conta — e o `overlay/OverlayService` escuta [open] (regras do
 * tempo em `core/bubble/BubbleHide`). Em janela flutuante ou tela dividida o "M" continua à vista.
 */
object AppScreen {
    private val counter = ScreenCounter()
    val open: StateFlow<Boolean> get() = counter.open

    fun started(windowed: Boolean = false) = counter.started(windowed)

    fun stopped() = counter.stopped()

    fun windowed(on: Boolean) = counter.windowed(on)
}
