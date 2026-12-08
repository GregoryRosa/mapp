package br.com.mapp.core

import br.com.mapp.core.bubble.BubbleHide
import br.com.mapp.core.bus.ScreenCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleHideTest {

    @Test
    fun `abrir o app esconde na hora e sair espera para nao piscar`() {
        assertEquals(0L, BubbleHide.delayMs(appOpen = true))
        assertEquals(BubbleHide.SHOW_DELAY_MS, BubbleHide.delayMs(appOpen = false))
        assertTrue(BubbleHide.SHOW_DELAY_MS > BubbleHide.HIDE_MS)
    }

    @Test
    fun `contador de telas abertas`() {
        val c = ScreenCounter()
        assertFalse(c.open.value)
        c.started()
        assertTrue(c.open.value)
        // Tela nova abre antes de a velha parar: continua aberto.
        c.started()
        c.stopped()
        assertTrue(c.open.value)
        c.stopped()
        assertFalse(c.open.value)
        // onStop a mais não deixa o contador negativo (o próximo onStart abre de novo).
        c.stopped()
        c.started()
        assertTrue(c.open.value)
    }

    @Test
    fun `janela flutuante ou tela dividida nao esconde o M`() {
        val c = ScreenCounter()
        // Tela aberta numa janela flutuante (minimizada na bolha do celular): o "M" continua à vista.
        c.started(windowed = true)
        assertFalse(c.open.value)
        // Abriu em tela cheia: esconde.
        c.windowed(false)
        assertTrue(c.open.value)
        // Voltou para a janela flutuante: aparece.
        c.windowed(true)
        assertFalse(c.open.value)
        c.stopped()
        c.started()
        assertTrue(c.open.value)
    }
}
