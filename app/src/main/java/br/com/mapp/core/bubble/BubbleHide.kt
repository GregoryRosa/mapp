package br.com.mapp.core.bubble

/**
 * O "M" flutuante **some com o MApp aberto** e volta quando o app sai da tela (pedido do dono, 06/12/2026,
 * igual ao ícone da Uber): zoom para dentro ao abrir, zoom para fora — passando um pouco do tamanho e
 * voltando — ao sair. Escondido, o ícone não recebe toques nem redesenha (anel e seta parados).
 */
object BubbleHide {
    /** Zoom para dentro ao abrir o MApp. */
    const val HIDE_MS = 180L

    /** Zoom para fora ao sair do MApp. */
    const val SHOW_MS = 280L

    /** Os números em volta do "M" voltam um pouco depois do botão. */
    const val LABELS_DELAY_MS = 90L

    /** Quanto o zoom de volta passa do tamanho antes de assentar (interpolador "overshoot"). */
    const val OVERSHOOT = 1.6f

    /**
     * Espera antes de mostrar de novo: girar a tela (ou trocar de tela dentro do app) fecha e reabre a tela
     * do MApp em milissegundos, e o "M" não pode piscar. Esconder é na hora.
     */
    const val SHOW_DELAY_MS = 350L

    /** Espera antes de aplicar o estado novo: abrir o app esconde na hora; sair espera [SHOW_DELAY_MS]. */
    fun delayMs(appOpen: Boolean): Long = if (appOpen) 0L else SHOW_DELAY_MS
}
