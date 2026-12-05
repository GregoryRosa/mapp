package br.com.mapp.core

import br.com.mapp.core.accept.RateTone
import br.com.mapp.core.accept.RideRate
import br.com.mapp.core.bubble.BubbleInfo
import br.com.mapp.core.bubble.BubbleLines
import br.com.mapp.core.bubble.BubbleSide
import br.com.mapp.core.bubble.BubbleTexts
import br.com.mapp.core.bubble.BubbleTone
import br.com.mapp.core.bubble.BubbleValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleLinesTest {

    private val d = BubbleLines.DEFAULT

    @Test fun padrao_igual_ao_de_antes() {
        // Do "M" para fora: custo colado em cima e km acima dele; bruto colado embaixo e a meta abaixo.
        assertEquals(listOf(BubbleInfo.CAR_COST, BubbleInfo.KM, null), d.top)
        assertEquals(listOf(BubbleInfo.GROSS, BubbleInfo.GOAL, null), d.bottom)
        assertTrue(BubbleInfo.ACCEPTANCE in d.available)
        assertTrue(BubbleInfo.CANCELLATION in d.available)
        assertEquals(listOf(BubbleInfo.NET, BubbleInfo.GOAL, null), BubbleLines.legacy(showNet = true).bottom)
    }

    @Test fun cada_linha_e_uma_posicao_e_pode_ficar_em_branco() {
        // Só a linha de fora em cima e nada embaixo: as outras ficam em branco, sem puxar o item para o "M".
        val empty = BubbleLines(emptyList(), emptyList())
        assertTrue(empty.isEmpty)
        val outer = empty.place(BubbleInfo.ACCEPTANCE, BubbleSide.TOP, 2)
        assertEquals(listOf(null, null, BubbleInfo.ACCEPTANCE), outer.top)
        assertEquals(listOf(null, null, null), outer.bottom)
        // Os dois de cima, embaixo em branco.
        val two = outer.place(BubbleInfo.KM, BubbleSide.TOP, 0)
        assertEquals(listOf(BubbleInfo.KM, null, BubbleInfo.ACCEPTANCE), two.top)
        // Mover para outra linha vazia deixa a de antes em branco; as outras não mudam de lugar.
        val moved = two.place(BubbleInfo.KM, BubbleSide.BOTTOM, 1)
        assertEquals(listOf(null, null, BubbleInfo.ACCEPTANCE), moved.top)
        assertEquals(listOf(null, BubbleInfo.KM, null), moved.bottom)
        // Tirar um item só esvazia a linha dele.
        assertEquals(listOf(BubbleInfo.CAR_COST, null, null), d.remove(BubbleInfo.KM).top)
        assertEquals(listOf(null, BubbleInfo.GOAL, null), d.remove(BubbleInfo.GROSS).bottom)
        // Fora das 3 linhas não faz nada.
        assertSame(d, d.place(BubbleInfo.RIDES, BubbleSide.TOP, 3))
    }

    @Test fun colocar_no_ocupado_troca_ou_substitui() {
        // Vindo dos disponíveis: substitui e o ocupante volta para os disponíveis.
        val sub = d.place(BubbleInfo.NET, BubbleSide.BOTTOM, 0)
        assertEquals(listOf(BubbleInfo.NET, BubbleInfo.GOAL, null), sub.bottom)
        assertTrue(BubbleInfo.GROSS in sub.available)
        // Vindo de outro espaço: trocam de lugar.
        val swap = d.place(BubbleInfo.KM, BubbleSide.BOTTOM, 0)
        assertEquals(listOf(BubbleInfo.CAR_COST, BubbleInfo.GROSS, null), swap.top)
        assertEquals(listOf(BubbleInfo.KM, BubbleInfo.GOAL, null), swap.bottom)
        // Mudar de lado para um espaço vazio: a linha de onde saiu fica em branco.
        val moved = d.place(BubbleInfo.CAR_COST, BubbleSide.BOTTOM, 2)
        assertEquals(listOf(null, BubbleInfo.KM, null), moved.top)
        assertEquals(listOf(BubbleInfo.GROSS, BubbleInfo.GOAL, BubbleInfo.CAR_COST), moved.bottom)
        assertSame(d, d.place(BubbleInfo.KM, BubbleSide.TOP, 1))
    }

    @Test fun tirar_e_codec() {
        val l = d.remove(BubbleInfo.KM).remove(BubbleInfo.GROSS)
        assertEquals(listOf(BubbleInfo.CAR_COST, null, null), l.top)
        assertEquals(listOf(null, BubbleInfo.GOAL, null), l.bottom)
        assertEquals(",goal,", l.encode().substringAfter('|'))
        assertEquals(l, BubbleLines.decode(l.encode()))
        assertEquals(d, BubbleLines.decode(d.encode()))
        assertEquals(BubbleLines(emptyList(), emptyList()), BubbleLines.decode("|"))
        // Texto das versões anteriores (sem brancos) lê igual ao de antes.
        assertEquals(d, BubbleLines.decode("cost,km|gross,goal"))
        // Repetido e desconhecido viram linha em branco no lugar; passando de 3 é cortado.
        val messy = BubbleLines.decode("km,km,xyz,cost|km,rides")!!
        assertEquals(listOf(BubbleInfo.KM, null, null), messy.top)
        assertEquals(listOf(null, BubbleInfo.RIDES, null), messy.bottom)
        assertNull(BubbleLines.decode(null))
        assertNull(BubbleLines.decode("km,cost"))
    }

    @Test fun textos_e_cores() {
        val v = BubbleValues(
            km = 123.44, carCost = 45.6, gross = 210.0, net = -5.0, goal = 250.0, rides = 7, perKm = 1.7, perHour = 32.4,
            acceptance = RideRate(87.4, 87, 100), acceptanceTone = RateTone.GOOD,
            cancellation = RideRate(9.6, 9, 100), cancellationTone = RateTone.NEAR,
        )
        val (top, bottom) = BubbleTexts.of(d, v)
        assertEquals(listOf("45,60", "123,4", null), top.map { it?.text })
        assertEquals(listOf("210,00", "meta 250", null), bottom.map { it?.text })
        assertEquals(BubbleTone.VALUE, bottom[0]!!.tone)
        assertEquals(BubbleTone.TARGET, bottom[1]!!.tone)

        fun one(info: BubbleInfo, lines: BubbleLines = d, values: BubbleValues = v) = BubbleTexts.text(info, lines, values)!!
        assertEquals("aceit. 87%", one(BubbleInfo.ACCEPTANCE).text)
        assertEquals(BubbleTone.GOOD, one(BubbleInfo.ACCEPTANCE).tone)
        assertEquals("canc. 10%", one(BubbleInfo.CANCELLATION).text)
        assertEquals(BubbleTone.NEAR, one(BubbleInfo.CANCELLATION).tone)
        assertEquals("aceit. —", one(BubbleInfo.ACCEPTANCE, values = BubbleValues()).text)
        assertEquals("7 corr.", one(BubbleInfo.RIDES).text)
        assertEquals("1,70/km", one(BubbleInfo.PER_KM).text)
        assertEquals("32/h", one(BubbleInfo.PER_HOUR).text)
        assertEquals("—/h", one(BubbleInfo.PER_HOUR, values = BubbleValues()).text)
        // Líquido sozinho: só o número (vermelho se negativo); com o bruto junto, "líq".
        val netOnly = BubbleLines.legacy(showNet = true)
        assertEquals("-5,00", one(BubbleInfo.NET, netOnly).text)
        assertEquals(BubbleTone.NEGATIVE, one(BubbleInfo.NET, netOnly).tone)
        val both = d.place(BubbleInfo.NET, BubbleSide.BOTTOM, 2)
        assertEquals("líq -5,00", one(BubbleInfo.NET, both).text)
    }

    @Test fun meta_sem_valor_deixa_a_linha_em_branco_e_meta_batida_pinta_de_lilas() {
        val lines = BubbleLines(emptyList(), listOf(BubbleInfo.GOAL, BubbleInfo.GROSS))
        val (_, bottom) = BubbleTexts.of(lines, BubbleValues(gross = 100.0, goal = null))
        assertEquals(listOf(null, "100,00", null), bottom.map { it?.text })
        // Meta batida: o bruto fica lilás quando o líquido não está nas linhas; com ele, só o líquido.
        val reached = BubbleValues(gross = 300.0, net = 260.0, goal = 250.0, goalReached = true)
        assertEquals(BubbleTone.GOAL_REACHED, BubbleTexts.text(BubbleInfo.GROSS, d, reached)!!.tone)
        val both = d.place(BubbleInfo.NET, BubbleSide.TOP, 2)
        assertEquals(BubbleTone.VALUE, BubbleTexts.text(BubbleInfo.GROSS, both, reached)!!.tone)
        assertEquals(BubbleTone.GOAL_REACHED, BubbleTexts.text(BubbleInfo.NET, both, reached)!!.tone)
    }
}
