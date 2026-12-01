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
        assertEquals(listOf(BubbleInfo.CAR_COST, BubbleInfo.KM), d.top)
        assertEquals(listOf(BubbleInfo.GROSS, BubbleInfo.GOAL), d.bottom)
        assertTrue(BubbleInfo.ACCEPTANCE in d.available)
        assertTrue(BubbleInfo.CANCELLATION in d.available)
        assertEquals(listOf(BubbleInfo.NET, BubbleInfo.GOAL), BubbleLines.legacy(showNet = true).bottom)
    }

    @Test fun colocar_no_vazio_vai_para_a_proxima_linha() {
        val l = d.place(BubbleInfo.ACCEPTANCE, BubbleSide.TOP, 2)
        assertEquals(listOf(BubbleInfo.CAR_COST, BubbleInfo.KM, BubbleInfo.ACCEPTANCE), l.top)
        // Lado cheio: item novo não entra num espaço vazio (não há).
        assertSame(l, l.place(BubbleInfo.RIDES, BubbleSide.TOP, 3))
    }

    @Test fun colocar_no_ocupado_troca_ou_substitui() {
        // Vindo dos disponíveis: substitui e o ocupante volta para os disponíveis.
        val sub = d.place(BubbleInfo.NET, BubbleSide.BOTTOM, 0)
        assertEquals(listOf(BubbleInfo.NET, BubbleInfo.GOAL), sub.bottom)
        assertTrue(BubbleInfo.GROSS in sub.available)
        // Vindo de outro espaço: trocam de lugar.
        val swap = d.place(BubbleInfo.KM, BubbleSide.BOTTOM, 0)
        assertEquals(listOf(BubbleInfo.CAR_COST, BubbleInfo.GROSS), swap.top)
        assertEquals(listOf(BubbleInfo.KM, BubbleInfo.GOAL), swap.bottom)
        // Mudar de lado para um espaço vazio: sai de onde estava, sem buraco.
        val moved = d.place(BubbleInfo.CAR_COST, BubbleSide.BOTTOM, 2)
        assertEquals(listOf(BubbleInfo.KM), moved.top)
        assertEquals(listOf(BubbleInfo.GROSS, BubbleInfo.GOAL, BubbleInfo.CAR_COST), moved.bottom)
        assertSame(d, d.place(BubbleInfo.KM, BubbleSide.TOP, 1))
    }

    @Test fun tirar_e_codec() {
        val l = d.remove(BubbleInfo.KM).remove(BubbleInfo.GOAL)
        assertEquals(listOf(BubbleInfo.CAR_COST), l.top)
        assertEquals(listOf(BubbleInfo.GROSS), l.bottom)
        assertEquals(l, BubbleLines.decode(l.encode()))
        assertEquals(d, BubbleLines.decode(d.encode()))
        assertEquals(BubbleLines(emptyList(), emptyList()), BubbleLines.decode("|"))
        // Repetido, desconhecido e passando de 3: limpos.
        val messy = BubbleLines.decode("km,km,xyz,cost,goal,net|km,rides")!!
        assertEquals(listOf(BubbleInfo.KM, BubbleInfo.CAR_COST, BubbleInfo.GOAL), messy.top)
        assertEquals(listOf(BubbleInfo.RIDES), messy.bottom)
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
        assertEquals(listOf("45,60", "123,4"), top.map { it.text })
        assertEquals(listOf("210,00", "meta 250"), bottom.map { it.text })
        assertEquals(BubbleTone.VALUE, bottom[0].tone)
        assertEquals(BubbleTone.TARGET, bottom[1].tone)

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

    @Test fun meta_sem_valor_nao_ocupa_linha_e_meta_batida_pinta_de_lilas() {
        val lines = BubbleLines(emptyList(), listOf(BubbleInfo.GOAL, BubbleInfo.GROSS))
        val (_, bottom) = BubbleTexts.of(lines, BubbleValues(gross = 100.0, goal = null))
        assertEquals(listOf("100,00"), bottom.map { it.text })
        // Meta batida: o bruto fica lilás quando o líquido não está nas linhas; com ele, só o líquido.
        val reached = BubbleValues(gross = 300.0, net = 260.0, goal = 250.0, goalReached = true)
        assertEquals(BubbleTone.GOAL_REACHED, BubbleTexts.text(BubbleInfo.GROSS, d, reached)!!.tone)
        val both = d.place(BubbleInfo.NET, BubbleSide.TOP, 2)
        assertEquals(BubbleTone.VALUE, BubbleTexts.text(BubbleInfo.GROSS, both, reached)!!.tone)
        assertEquals(BubbleTone.GOAL_REACHED, BubbleTexts.text(BubbleInfo.NET, both, reached)!!.tone)
    }
}
