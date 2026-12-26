package br.com.mapp.core

import br.com.mapp.core.card.AddressItem
import br.com.mapp.core.card.OfferListAddress
import br.com.mapp.core.card.OfferListItem
import br.com.mapp.core.card.OfferListLayout
import br.com.mapp.core.card.OfferListLine
import br.com.mapp.core.card.OfferListValues
import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.VehicleCostConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class OfferListLayoutTest {
    private val d = OfferListLayout.DEFAULT
    private val zone = ZoneId.of("America/Sao_Paulo")

    /** A corrida Black do print do dono (26/12/2026). */
    private val black = RawOffer(
        Platform.UBER, 28.96, tripKm = 7.2, tripMin = 14, pickupKm = 0.3, pickupMin = 1, passengerRating = 4.85,
        pickupAddress = "Rua Major Pompílio, Vila Ipiranga", dropoffAddress = "Estação Salgado Filho, São João",
        capturedAt = LocalDateTime.of(2026, 12, 26, 7, 10).atZone(zone).toInstant().toEpochMilli(),
        category = "Black",
    )

    private fun eval(raw: RawOffer) = OfferEvaluator.evaluate(raw, FilterProfile(), VehicleCostConfig())

    private fun texts(raw: RawOffer, layout: OfferListLayout, accepted: Boolean = true) =
        OfferListValues.rows(eval(raw), accepted, layout, zone).map { row -> row.map { it.text } }

    @Test fun padrao_igual_a_lista_de_antes() {
        assertEquals(
            listOf(
                listOf("Black", "✓ Aceita", "R$ 28,96", "26/12 07:10"),
                listOf("R$ 3,86/km", "R$ 115,84/h", "7,5 km", "15 min"),
            ),
            texts(black, d),
        )
        assertEquals("Black", texts(black, d, accepted = false)[0][0])
        assertFalse("✓ Aceita" in texts(black, d, accepted = false)[0])
        val e = eval(black)
        val a = OfferListValues.address(e, OfferListAddress.FIRST, d.address(OfferListAddress.FIRST))!!
        val b = OfferListValues.address(e, OfferListAddress.SECOND, d.address(OfferListAddress.SECOND))!!
        assertEquals("A" to listOf("Rua Major Pompílio, Vila Ipiranga"), a.letter to a.cells.map { it.text })
        assertEquals("B" to listOf("Estação Salgado Filho, São João"), b.letter to b.cells.map { it.text })
    }

    @Test fun linha_3_recebe_itens_e_linha_vazia_nao_aparece() {
        val l = d.place(OfferListItem.PICKUP, OfferListLine.LINE3, 0)
            .place(OfferListItem.TRIP, OfferListLine.LINE3, 3) // espaço vazio: vai para o fim
            .place(OfferListItem.RATING, OfferListLine.LINE3, 2)
        assertEquals(listOf("Busca 0,3 km / 1 min", "Viagem 7,2 km / 14 min", "★ 4,85"), texts(black, l)[2])
        val semLinha1 = OfferListLine.LINE1.let { line -> l.line(line).fold(l) { acc, i -> acc.remove(i) } }
        assertEquals("R$ 3,86/km", texts(black, semLinha1)[0][0]) // a linha 2 sobe para o topo
        // Sem leitura: o item some em vez de mostrar traço.
        val semNota = black.copy(passengerRating = null, pickupKm = null, pickupMin = null)
        assertEquals(listOf("Viagem 7,2 km / 14 min"), texts(semNota, l)[2])
    }

    @Test fun mover_trocar_e_tirar() {
        // Entre linhas, em espaço ocupado: os dois trocam.
        val a = d.place(OfferListItem.PER_KM, OfferListLine.LINE1, 3)
        assertEquals(OfferListItem.PER_KM, a.line(OfferListLine.LINE1)[3])
        assertEquals(OfferListItem.DATE_TIME, a.line(OfferListLine.LINE2)[0])
        // Dentro da mesma linha.
        val b = d.place(OfferListItem.PRICE, OfferListLine.LINE1, 0)
        assertEquals(OfferListItem.PRICE, b.line(OfferListLine.LINE1)[0])
        assertEquals(OfferListItem.KIND, b.line(OfferListLine.LINE1)[2])
        // Disponível em espaço ocupado: o ocupante volta para os disponíveis.
        val c = d.place(OfferListItem.HOUR, OfferListLine.LINE1, 3)
        assertTrue(OfferListItem.DATE_TIME in c.available)
        // Linha cheia não recebe; mesmo item no mesmo lugar não muda.
        assertEquals(d, d.place(OfferListItem.NET, OfferListLine.LINE1, 4))
        assertEquals(d, d.place(OfferListItem.KIND, OfferListLine.LINE1, 0))
        // Para um espaço vazio de outra linha: sai de onde estava.
        val e = d.place(OfferListItem.PRICE, OfferListLine.LINE3, 1)
        assertEquals(listOf(OfferListItem.PRICE), e.line(OfferListLine.LINE3))
        assertFalse(OfferListItem.PRICE in e.line(OfferListLine.LINE1))
        assertTrue(OfferListItem.PRICE in e.remove(OfferListItem.PRICE).available)
    }

    @Test fun enderecos_com_distancia_e_tempo() {
        val l = d.toggleAddress(OfferListAddress.FIRST, AddressItem.TIME).toggleAddress(OfferListAddress.FIRST, AddressItem.DISTANCE)
        val e = eval(black)
        val a = OfferListValues.address(e, OfferListAddress.FIRST, l.address(OfferListAddress.FIRST))!!
        assertEquals(listOf("Rua Major Pompílio, Vila Ipiranga", "0,3 km", "1 min"), a.cells.map { it.text })
        // Tudo desligado: a linha some.
        val off = d.toggleAddress(OfferListAddress.SECOND, AddressItem.ADDRESS)
        assertNull(OfferListValues.address(e, OfferListAddress.SECOND, off.address(OfferListAddress.SECOND)))
        // Busca sem leitura (viagem inserida à mão): só o endereço.
        val manual = eval(black.copy(pickupKm = null, pickupMin = null))
        val m = OfferListValues.address(manual, OfferListAddress.FIRST, l.address(OfferListAddress.FIRST))!!
        assertEquals(listOf(AddressItem.ADDRESS), m.cells.map { it.item })
    }

    @Test fun sem_tipo_mostra_o_app_uma_vez_so() {
        val semTipo = black.copy(platform = Platform.NINETY_NINE, category = null)
        assertEquals("99", texts(semTipo, d)[0][0])
        val comApp = d.place(OfferListItem.PLATFORM, OfferListLine.LINE3, 0)
        assertEquals("✓ Aceita", texts(semTipo, comApp)[0][0])
        assertEquals(listOf("99"), texts(semTipo, comApp)[2])
    }

    @Test fun codec_ida_volta_e_texto_estranho() {
        val l = d.place(OfferListItem.NET, OfferListLine.LINE3, 0).toggleAddress(OfferListAddress.SECOND, AddressItem.ADDRESS)
        assertEquals(l, OfferListLayout.decode(l.encode()))
        assertEquals(d, OfferListLayout.decode(d.encode()))
        assertEquals(d, OfferListLayout.decode(null))
        assertEquals(d, OfferListLayout.decode("lixo"))
        val r = OfferListLayout.decode("v1;l1=price,price,nada,kind;l2=price,net;a1=address")
        assertEquals(listOf(OfferListItem.PRICE, OfferListItem.KIND), r.line(OfferListLine.LINE1))
        assertEquals(listOf(OfferListItem.NET), r.line(OfferListLine.LINE2))
        assertTrue(r.address(OfferListAddress.SECOND).isEmpty())
    }
}
