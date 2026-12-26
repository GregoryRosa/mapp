package br.com.mapp.core

import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.PointRole
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.model.Zone
import br.com.mapp.core.model.ZoneHit
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.voice.SpokenAddress
import br.com.mapp.core.voice.VoiceItem
import br.com.mapp.core.voice.VoiceLayout
import br.com.mapp.core.voice.VoicePhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePhraseTest {
    private val raw = RawOffer(
        Platform.UBER, 28.96, tripKm = 7.2, tripMin = 14, pickupKm = 0.3, pickupMin = 1, passengerRating = 4.85,
        pickupAddress = "Rua Major-Polícia Militar Antônio Pompílio da Fonseca, Vila Ipiranga, Porto Alegre",
        dropoffAddress = "Estação Salgado Filho (Aeromóvel), São João, Porto Alegre", category = "Black",
    )

    private fun eval(r: RawOffer = raw) =
        OfferEvaluator.evaluate(r, FilterProfile(), VehicleCostConfig()).copy(signal = Signal.GREEN)

    private fun say(o: EvaluatedOffer, vararg items: VoiceItem, filters: List<String> = emptyList()) =
        VoicePhrase.first(o, VoiceLayout(items.toList()), filters).text

    private fun hit(type: ZoneType, name: String, role: PointRole, alert: Boolean = true) =
        ZoneHit(Zone(name = name, type = type, polygon = listOf(GeoPoint(0.0, 0.0)), alertEnabled = alert), role)

    @Test fun padrao_fala_igual_a_antes() {
        val d = VoiceLayout.DEFAULT
        assertEquals("Verde. 3,86 reais o quilômetro.", VoicePhrase.first(eval(), d, emptyList()).text)
        val cheia = eval(raw.copy(stopCount = 1)).copy(
            zoneHits = listOf(
                hit(ZoneType.HIGH_DEMAND, "Centro", PointRole.PICKUP),
                hit(ZoneType.DANGER, "Bom Jesus", PointRole.DROPOFF),
                hit(ZoneType.CUSTOM, "Muda", PointRole.PICKUP, alert = false),
            ),
        )
        assertEquals(
            "Verde. 3,86 reais o quilômetro. Com 1 parada. Longa. Atenção! Destino em zona perigosa: Bom Jesus. " +
                "Coleta em alta demanda: Centro.",
            VoicePhrase.first(cheia, d, listOf("Longa")).text,
        )
        // Km não lido: o valor entra no lugar.
        val semKm = eval(raw.copy(tripKm = null, tripMin = null, pickupKm = null, pickupMin = null))
        assertEquals("Verde. Corrida de 28,96 reais.", VoicePhrase.first(semKm, d, emptyList()).text)
    }

    @Test fun fala_so_o_escolhido_na_ordem_escolhida() {
        assertEquals(
            "Destino, São João. 28,96 reais. 116 reais por hora. Verde.",
            say(eval(), VoiceItem.DROPOFF_AREA, VoiceItem.PRICE, VoiceItem.PER_HOUR, VoiceItem.SIGNAL),
        )
        assertEquals(
            "Black. Busca de 0,3 quilômetro, 1 minuto. Viagem de 7,2 quilômetros, 14 minutos. Nota 4,85.",
            say(eval(), VoiceItem.KIND, VoiceItem.PICKUP, VoiceItem.TRIP, VoiceItem.RATING),
        )
        assertEquals("", say(eval(), filters = listOf("Longa")))
        // Filtro fora da lista não é falado.
        assertEquals("Verde.", say(eval(), VoiceItem.SIGNAL, filters = listOf("Longa")))
    }

    @Test fun numeros_falados() {
        val redondo = eval(raw.copy(price = 12.0, tripKm = 10.0, tripMin = 64, pickupKm = 2.0, pickupMin = 1))
        assertEquals("12 reais. 1 real o quilômetro.", say(redondo, VoiceItem.PRICE, VoiceItem.PER_KM))
        assertEquals("12 quilômetros no total. 1 hora e 5 minutos no total.", say(redondo, VoiceItem.TOTAL_KM, VoiceItem.TOTAL_TIME))
        val ganho = eval().let { it.copy(metrics = it.metrics.copy(netProfit = 8.14)) }
        assertEquals("Lucro de 8,14 reais. Lucro de 33 reais por hora.", say(ganho, VoiceItem.NET, VoiceItem.NET_PER_HOUR))
        val perda = eval().let { it.copy(metrics = it.metrics.copy(netProfit = -3.2)) }
        assertEquals("Prejuízo de 3,20 reais.", say(perda, VoiceItem.NET))
    }

    @Test fun lido_depois_e_dito_uma_vez() {
        val layout = VoiceLayout(listOf(VoiceItem.SIGNAL, VoiceItem.PER_KM, VoiceItem.DROPOFF_AREA))
        val primeira = VoicePhrase.first(eval(raw.copy(dropoffAddress = null)), layout, emptyList())
        assertEquals("Verde. 3,86 reais o quilômetro.", primeira.text)
        val depois = VoicePhrase.late(eval(), layout, primeira.items)
        assertEquals("Destino, São João.", depois.text)
        assertEquals("", VoicePhrase.late(eval(), layout, primeira.items + depois.items).text)
        // Cor nova, filtro e zona não passam por aqui.
        assertEquals("", VoicePhrase.late(eval(), VoiceLayout.DEFAULT, setOf(VoiceItem.PER_KM)).text)
    }

    @Test fun bairro_do_texto_da_oferta() {
        assertEquals("Vila Ipiranga", SpokenAddress.area(raw.pickupAddress))
        assertEquals("São João", SpokenAddress.area(raw.dropoffAddress))
        assertEquals("Jardim Itu", SpokenAddress.area("Avenida Bpo. João Scalabrini, 329, Jardim Itu"))
        assertEquals("Cristo Redentor", SpokenAddress.area("Avenida Assis Brasil, Cristo Redentor, Porto Alegre"))
        assertEquals("Consolação", SpokenAddress.area("R. Augusta, 1200 - Consolação, São Paulo - SP, 01304-001, Brasil"))
        assertEquals("Passo do Sabão", SpokenAddress.area("Av. Sen. Salgado Filho, Passo do Sabão, Viamão"))
        // Nome do lugar antes da rua: o bairro é o que vem depois da rua.
        assertEquals("Cristo Redentor", SpokenAddress.area("Hospital Conceição - HNSC, Avenida Francisco Trein, 596, Cristo Redentor"))
        assertNull(SpokenAddress.area("Hospital Conceição - HNSC, Avenida Franc…"))
        assertNull(SpokenAddress.area("Rua A, 123"))
        assertNull(SpokenAddress.area(null))
    }

    @Test fun rua_e_abreviacoes_por_extenso() {
        assertEquals("Avenida Senador Salgado Filho", SpokenAddress.street("Av. Sen. Salgado Filho, Passo do Sabão, Viamão"))
        assertEquals("Avenida Bispo João Scalabrini", SpokenAddress.street("Avenida Bpo. João Scalabrini, 329, Jardim Itu"))
        assertEquals("Estação Salgado Filho", SpokenAddress.street(raw.dropoffAddress))
        // Sem bairro no texto fala a rua — e não duas vezes quando a rua também foi escolhida.
        val semBairro = eval(raw.copy(dropoffAddress = "Rua A, 123"))
        assertEquals("Destino, Rua A.", say(semBairro, VoiceItem.DROPOFF_AREA))
        assertEquals("Destino, Rua A.", say(semBairro, VoiceItem.DROPOFF_AREA, VoiceItem.DROPOFF_STREET))
    }

    @Test fun ordem_e_codec() {
        val d = VoiceLayout.DEFAULT
        assertEquals(VoiceItem.PER_KM, d.move(VoiceItem.PER_KM, -1).items.first())
        assertEquals(d, d.move(VoiceItem.SIGNAL, -1))
        assertEquals(d, d.move(VoiceItem.ZONES, 1))
        assertEquals(VoiceItem.NET, d.add(VoiceItem.NET).items.last())
        assertEquals(d, d.add(VoiceItem.SIGNAL))
        assertFalse(VoiceItem.SIGNAL in d.remove(VoiceItem.SIGNAL))
        val l = d.add(VoiceItem.NET).move(VoiceItem.NET, -2)
        assertEquals(l, VoiceLayout.decode(l.encode()))
        assertEquals(d, VoiceLayout.decode(null))
        assertEquals(d, VoiceLayout.decode("lixo"))
        assertTrue(VoiceLayout.decode("v1:").items.isEmpty()) // tudo tirado: não fala nada
        assertEquals(listOf(VoiceItem.PRICE), VoiceLayout.decode("v1:price,nada,price").items)
    }
}
