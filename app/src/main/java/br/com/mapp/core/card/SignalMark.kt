package br.com.mapp.core.card

import br.com.mapp.core.model.Signal

/**
 * Semáforo também pela **forma**, não só pela cor (tarefa 9, 08/12/2026 — daltonismo): quem confunde
 * verde, amarelo e vermelho lê a decisão pelo símbolo. Usado no selo do Card, nas barrinhas de cada
 * informação e no título da notificação/Atividades.
 */
object SignalMark {
    /** Símbolo do selo e das barrinhas do Card: ✓ verde, ! amarelo, ✕ vermelho. */
    fun symbol(signal: Signal): String = when (signal) {
        Signal.GREEN -> "✓"
        Signal.YELLOW -> "!"
        Signal.RED -> "✕"
    }

    /** No título da notificação (emoji com forma diferente em cada cor, no lugar das bolinhas 🟢🟡🔴). */
    fun emoji(signal: Signal): String = when (signal) {
        Signal.GREEN -> "✅"
        Signal.YELLOW -> "⚠️"
        Signal.RED -> "❌"
    }

    /** Para leitor de tela (TalkBack) e textos. */
    fun label(signal: Signal): String = when (signal) {
        Signal.GREEN -> "Corrida boa"
        Signal.YELLOW -> "Atenção"
        Signal.RED -> "Corrida ruim"
    }
}
