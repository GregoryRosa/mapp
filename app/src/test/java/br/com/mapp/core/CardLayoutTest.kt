package br.com.mapp.core

import br.com.mapp.core.card.AddressItem
import br.com.mapp.core.card.CardLayout
import br.com.mapp.core.card.CardLine
import br.com.mapp.core.card.CardMetric
import br.com.mapp.core.card.CardMetric.NET_PERCENT
import br.com.mapp.core.card.CardMetric.NET_PROFIT
import br.com.mapp.core.card.CardMetric.PER_HOUR
import br.com.mapp.core.card.CardMetric.PER_KM
import br.com.mapp.core.card.CardMetric.PER_MIN
import br.com.mapp.core.card.CardMetric.PICKUP
import br.com.mapp.core.card.CardMetric.PRICE
import br.com.mapp.core.card.CardMetric.RATING
import br.com.mapp.core.card.CardMetric.TOTAL_TIME
import br.com.mapp.core.card.CardValues
import br.com.mapp.core.card.ExclusiveLook
import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.route.StopKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardLayoutTest {

    private val def = CardLayout.DEFAULT

    @Test
    fun `padrao igual ao Rota PRO`() {
        assertEquals(listOf(PRICE, TOTAL_TIME, RATING), def.top)
        assertEquals(listOf(PER_KM, PER_HOUR, NET_PROFIT), def.bottom)
        assertEquals(false, PER_MIN in def.top + def.bottom)
        assertEquals(true, PER_MIN in def.available)
    }

    @Test
    fun `disponivel vai para espaco vazio no fim da linha`() {
        val l = def.place(PER_MIN, CardLine.BOTTOM, 3)
        assertEquals(listOf(PER_KM, PER_HOUR, NET_PROFIT, PER_MIN), l.bottom)
        // Linha cheia: não entra em espaço vazio.
        assertEquals(l, l.place(NET_PERCENT, CardLine.BOTTOM, 4))
    }

    @Test
    fun `disponivel em espaco ocupado substitui e devolve o antigo`() {
        val l = def.place(PER_MIN, CardLine.TOP, 1)
        assertEquals(listOf(PRICE, PER_MIN, RATING), l.top)
        assertEquals(true, TOTAL_TIME in l.available)
    }

    @Test
    fun `mover entre linhas troca de lugar`() {
        val l = def.place(PER_KM, CardLine.TOP, 0)
        assertEquals(listOf(PER_KM, TOTAL_TIME, RATING), l.top)
        assertEquals(listOf(PRICE, PER_HOUR, NET_PROFIT), l.bottom)
    }

    @Test
    fun `reordenar na mesma linha`() {
        assertEquals(listOf(NET_PROFIT, PER_HOUR, PER_KM), def.place(PER_KM, CardLine.BOTTOM, 2).bottom)
        // Para um espaço vazio da mesma linha: vai para o fim.
        assertEquals(listOf(PER_HOUR, NET_PROFIT, PER_KM), def.place(PER_KM, CardLine.BOTTOM, 3).bottom)
    }

    @Test
    fun `mover para espaco vazio de outra linha`() {
        val l = def.remove(RATING).place(PER_HOUR, CardLine.TOP, 2)
        assertEquals(listOf(PRICE, TOTAL_TIME, PER_HOUR), l.top)
        assertEquals(listOf(PER_KM, NET_PROFIT), l.bottom)
    }

    @Test
    fun `salvar e ler`() {
        val l = def.place(PER_MIN, CardLine.BOTTOM, 3).remove(RATING).copy(showPlatform = false)
        assertEquals(l, CardLayout.decode(l.encode()))
        assertEquals(def, CardLayout.decode(null))
        assertEquals(def, CardLayout.decode("lixo"))
        // Item repetido ou desconhecido é ignorado.
        val odd = CardLayout.decode("top=price,price,xyz;bottom=price,per_km;platform=1")
        assertEquals(listOf(PRICE), odd.top)
        assertEquals(listOf(PER_KM), odd.bottom)
    }

    @Test
    fun `valores e cores`() {
        val raw = RawOffer(Platform.UBER, 29.20, tripKm = 22.0, tripMin = 45, pickupKm = 5.8, pickupMin = 15, passengerRating = 4.2)
        val profile = FilterProfile(minPerKm = 1.5, goodPerKm = 2.0, minPerHour = 30.0, goodPerHour = 45.0, maxPickupKm = 4.0)
        val o = OfferEvaluator.evaluate(raw, profile, VehicleCostConfig())
        assertEquals("R$ 29,20", CardValues.full(PRICE, o))
        assertEquals("1h00m", CardValues.full(TOTAL_TIME, o))
        assertEquals("★ 4,20", CardValues.full(RATING, o))
        assertEquals("1,05", CardValues.compact(PER_KM, o))
        assertEquals("29", CardValues.compact(PER_HOUR, o))
        assertEquals(Signal.RED, CardValues.tone(PER_KM, o, profile))
        assertEquals(Signal.RED, CardValues.tone(PER_HOUR, o, profile))
        assertNull(CardValues.tone(RATING, o, profile)) // sem nota mínima no perfil
        assertEquals("9 min", CardValues.duration(9))
    }

    @Test
    fun `tempo estimado aparece com til`() {
        // Corrida de 13/11 07:03: tempo da viagem ilegível → estimado pela velocidade da busca.
        val raw = RawOffer(Platform.UBER, 10.08, tripKm = 3.4, tripMin = null, pickupKm = 1.3, pickupMin = 4)
        val o = OfferEvaluator.evaluate(raw, FilterProfile(), VehicleCostConfig())
        assertEquals("~R$ 42/h", CardValues.full(PER_HOUR, o))
        assertEquals("~42", CardValues.compact(PER_HOUR, o))
        assertEquals("~14 min", CardValues.full(TOTAL_TIME, o))
        assertEquals("2,14", CardValues.compact(PER_KM, o)) // km lidos: sem til
        assertEquals(false, CardValues.full(NET_PROFIT, o).contains("~"))
    }

    @Test
    fun `corrida otima so com tudo verde no Card`() {
        val profile = FilterProfile(minRating = 4.7)
        val great = RawOffer(Platform.UBER, 30.0, tripKm = 10.0, tripMin = 15, pickupKm = 1.0, pickupMin = 3, passengerRating = 4.95)
        val o = OfferEvaluator.evaluate(great, profile, VehicleCostConfig())
        assertEquals(Signal.GREEN, o.signal)
        assertEquals(true, CardValues.allGreen(o, profile, def))
        // R$/km amarelo: não é ótima.
        val yellow = OfferEvaluator.evaluate(great.copy(price = 20.0), profile, VehicleCostConfig())
        assertEquals(false, CardValues.allGreen(yellow, profile, def))
        // Semáforo verde, mas o lucro no Card está vermelho (custo do carro alto).
        val easy = FilterProfile(minPerKm = 0.4, goodPerKm = 0.5, minPerHour = 5.0, goodPerHour = 10.0)
        val costly = VehicleCostConfig(fuelPricePerUnit = 6.0, kmPerUnit = 1.0)
        val red = OfferEvaluator.evaluate(great, easy, costly)
        assertEquals(Signal.GREEN, red.signal)
        assertEquals(false, CardValues.allGreen(red, easy, def))
        assertEquals(true, CardValues.allGreen(red, easy, def.remove(NET_PROFIT)))
        // Sem km lido não dá para saber.
        val unknown = OfferEvaluator.evaluate(RawOffer(Platform.UBER, 30.0), profile, VehicleCostConfig())
        assertEquals(false, CardValues.allGreen(unknown, profile, def))
    }

    @Test
    fun `valor, nota e busca tambem ficam amarelos`() {
        val profile = FilterProfile(
            minPrice = 8.0, goodPrice = 30.0,
            minRating = 4.7, goodRating = 4.9,
            maxPickupKm = 4.0, goodPickupKm = 2.0,
            maxPickupMin = 8, goodPickupMin = 5,
        )
        val raw = RawOffer(Platform.UBER, 25.0, tripKm = 9.0, tripMin = 15, pickupKm = 3.0, pickupMin = 4, passengerRating = 4.8)
        fun tone(metric: CardMetric, r: RawOffer = raw, p: FilterProfile = profile) =
            CardValues.tone(metric, OfferEvaluator.evaluate(r, p, VehicleCostConfig()), p)

        assertEquals(Signal.YELLOW, tone(PRICE))
        assertEquals(Signal.RED, tone(PRICE, raw.copy(price = 7.0)))
        assertEquals(Signal.GREEN, tone(PRICE, raw.copy(price = 30.0)))
        assertEquals(Signal.YELLOW, tone(RATING))
        assertEquals(Signal.RED, tone(RATING, raw.copy(passengerRating = 4.5)))
        assertEquals(Signal.GREEN, tone(RATING, raw.copy(passengerRating = 4.95)))
        // Busca: vale a pior entre km e minutos.
        assertEquals(Signal.YELLOW, tone(PICKUP)) // km amarelo, minutos verde
        assertEquals(Signal.YELLOW, tone(PICKUP, raw.copy(pickupKm = 1.0, pickupMin = 6))) // km verde, minutos amarelo
        assertEquals(Signal.RED, tone(PICKUP, raw.copy(pickupKm = 1.0, pickupMin = 9))) // minutos acima do máximo
        assertEquals(Signal.RED, tone(PICKUP, raw.copy(pickupKm = 4.5, pickupMin = 4)))
        assertEquals(Signal.GREEN, tone(PICKUP, raw.copy(pickupKm = 2.0, pickupMin = 5)))
        // Só a marca verde: acima dela é amarelo, nunca vermelho.
        val soBom = FilterProfile(maxPickupKm = null, goodPickupKm = 2.0)
        assertEquals(Signal.YELLOW, tone(PICKUP, raw.copy(pickupKm = 9.0), soBom))
        // Sem limite de busca, ou busca não lida: sem barrinha.
        assertNull(tone(PICKUP, raw, FilterProfile(maxPickupKm = null)))
        assertNull(tone(PICKUP, raw.copy(pickupKm = null), FilterProfile()))
        // Perfil antigo (só o máximo): verde até ele.
        assertEquals(Signal.GREEN, tone(PICKUP, raw, FilterProfile()))
        assertNull(tone(PRICE, raw, FilterProfile()))
    }

    @Test
    fun `lucro liquido com as marcas do perfil e sem elas pelo sinal`() {
        // Custo 0,70/km, sem fixo: 10 km = R$ 7.
        val cost = VehicleCostConfig(fuelPricePerUnit = 6.0, kmPerUnit = 12.0, maintenance = 0.1, depreciation = 0.1)
        val raw = RawOffer(Platform.UBER, 15.0, tripKm = 9.0, tripMin = 15, pickupKm = 1.0, pickupMin = 3) // lucro R$ 8
        val profile = FilterProfile(minProfit = 5.0, goodProfit = 10.0)
        fun tone(r: RawOffer = raw, p: FilterProfile = profile, c: VehicleCostConfig = cost) =
            CardValues.tone(NET_PROFIT, OfferEvaluator.evaluate(r, p, c), p)

        assertEquals(Signal.YELLOW, tone())
        assertEquals(Signal.RED, tone(raw.copy(price = 11.5))) // R$ 4,50
        assertEquals(Signal.GREEN, tone(raw.copy(price = 17.5))) // R$ 10,50
        // O mesmo lucro de R$ 4,50 sem as marcas fica verde pelo sinal (positivo).
        assertEquals(Signal.GREEN, tone(raw.copy(price = 11.5), FilterProfile()))
        // Sem marcas de lucro: como antes, negativo vermelho, senão verde.
        assertEquals(Signal.GREEN, tone(p = FilterProfile()))
        assertEquals(Signal.RED, tone(p = FilterProfile(), c = VehicleCostConfig(fuelPricePerUnit = 6.0, kmPerUnit = 1.0)))
        assertEquals(Signal.GREEN, CardValues.tone(NET_PROFIT, OfferEvaluator.evaluate(raw, FilterProfile(), cost), null))
        // Lucro não calculado (sem km): sem barrinha.
        assertNull(tone(RawOffer(Platform.UBER, 15.0)))
        // Lucro amarelo no Card: não é corrida ótima.
        val easy = profile.copy(minPerKm = 0.4, goodPerKm = 0.5, minPerHour = 5.0, goodPerHour = 10.0)
        assertEquals(false, CardValues.allGreen(OfferEvaluator.evaluate(raw, easy, cost), easy, def))
        assertEquals(true, CardValues.allGreen(OfferEvaluator.evaluate(raw.copy(price = 17.5), easy, cost), easy, def))
    }

    @Test
    fun `tamanho das letras salva, limita e le texto antigo`() {
        val l = def.withFont(CardLine.TOP, 130).withFont(CardLine.BOTTOM, 500)
        assertEquals(130, l.topFont)
        assertEquals(CardLayout.FONT_MAX, l.bottomFont)
        assertEquals(CardLayout.FONT_MIN, def.withFont(CardLine.TOP, 10).topFont)
        assertEquals(120, def.withFont(CardLine.TOP, 117).topFont) // passos de 10%
        assertEquals(l, CardLayout.decode(l.encode()))
        val antigo = CardLayout.decode("top=price;bottom=per_km;platform=1")
        assertEquals(100, antigo.topFont)
        assertEquals(100, antigo.bottomFont)
    }

    @Test
    fun `linha de enderecos comeca vazia, salva e le texto antigo`() {
        assertEquals(emptyList<AddressItem>(), def.address)
        assertEquals(AddressItem.entries, def.availableAddress)
        val l = def.placeAddress(AddressItem.ADDRESS, 0).placeAddress(AddressItem.TIME, 1).withAddressFont(80)
        assertEquals(listOf(AddressItem.ADDRESS, AddressItem.TIME), l.address)
        assertEquals(listOf(AddressItem.DISTANCE), l.availableAddress)
        assertEquals(l, CardLayout.decode(l.encode()))
        val antigo = CardLayout.decode("top=price;bottom=per_km;platform=1;topfont=100;bottomfont=100")
        assertEquals(emptyList<AddressItem>(), antigo.address)
        assertEquals(100, antigo.addressFont)
        assertEquals(listOf(AddressItem.TIME), CardLayout.decode("top=;bottom=;address=time,time,xyz").address)
    }

    @Test
    fun `linha de enderecos troca, substitui e tira`() {
        val l = def.placeAddress(AddressItem.ADDRESS, 0).placeAddress(AddressItem.DISTANCE, 1).placeAddress(AddressItem.TIME, 2)
        assertEquals(listOf(AddressItem.ADDRESS, AddressItem.DISTANCE, AddressItem.TIME), l.address)
        // Mover para outro espaço ocupado: troca de lugar.
        assertEquals(listOf(AddressItem.TIME, AddressItem.DISTANCE, AddressItem.ADDRESS), l.placeAddress(AddressItem.TIME, 0).address)
        // Disponível em espaço ocupado: substitui e o antigo volta para os disponíveis.
        val two = def.placeAddress(AddressItem.ADDRESS, 0).placeAddress(AddressItem.DISTANCE, 1)
        val replaced = two.placeAddress(AddressItem.TIME, 0)
        assertEquals(listOf(AddressItem.TIME, AddressItem.DISTANCE), replaced.address)
        assertEquals(listOf(AddressItem.ADDRESS), replaced.availableAddress)
        assertEquals(listOf(AddressItem.DISTANCE), two.removeAddress(AddressItem.ADDRESS).address)
    }

    @Test
    fun `uma linha de endereco por ponto A, paradas e destino`() {
        val items = listOf(AddressItem.ADDRESS, AddressItem.DISTANCE, AddressItem.TIME)
        val raw = RawOffer(
            Platform.UBER, 21.90, tripKm = 9.5, tripMin = 22, pickupKm = 2.1, pickupMin = 6,
            pickupAddress = "Rua Augusta, 1200", dropoffAddress = "Av. Paulista, 900",
        )
        val o = OfferEvaluator.evaluate(raw, FilterProfile(), VehicleCostConfig())
        val rows = CardValues.addressRows(o, items)
        assertEquals(listOf("A", "B"), rows.map { it.letter })
        assertEquals(listOf("Rua Augusta, 1200", "2,1 km", "6 min"), rows[0].cells.map { it.text })
        assertEquals(listOf("Av. Paulista, 900", "9,5 km", "22 min"), rows[1].cells.map { it.text })
        // Linha vazia: nada no Card.
        assertEquals(emptyList<Any>(), CardValues.addressRows(o, emptyList()))

        // Com 1 parada (Uber não mostra o endereço): A coleta, B parada, C destino; tempo da viagem ilegível.
        val withStop = OfferEvaluator.evaluate(raw.copy(stopCount = 1, tripMin = null), FilterProfile(), VehicleCostConfig())
        val r = CardValues.addressRows(withStop, listOf(AddressItem.TIME, AddressItem.ADDRESS))
        assertEquals(listOf("A", "B", "C"), r.map { it.letter })
        assertEquals(listOf(StopKind.PICKUP, StopKind.STOP, StopKind.DROPOFF), r.map { it.kind })
        assertEquals(listOf("6 min", "Rua Augusta, 1200"), r[0].cells.map { it.text })
        assertEquals(listOf("Parada no caminho"), r[1].cells.map { it.text })
        assertEquals("~", r[2].cells[0].text.take(1)) // tempo estimado pela velocidade
        // Só distância/tempo: a parada ainda aparece.
        assertEquals(listOf("Parada no caminho"), CardValues.addressRows(withStop, listOf(AddressItem.DISTANCE))[1].cells.map { it.text })
        // Sem endereço lido.
        assertEquals("Endereço não lido", CardValues.addressRows(OfferEvaluator.evaluate(raw.copy(dropoffAddress = null), FilterProfile(), VehicleCostConfig()), items)[1].cells[0].text)
    }

    @Test
    fun `tag Exclusivo vai para qualquer linha, salva e so aparece com o selo`() {
        val l = def.place(CardMetric.EXCLUSIVE, CardLine.BOTTOM, 3)
        assertEquals(listOf(PER_KM, PER_HOUR, NET_PROFIT, CardMetric.EXCLUSIVE), l.bottom)
        assertEquals(l, CardLayout.decode(l.encode()))
        val top = def.place(CardMetric.EXCLUSIVE, CardLine.TOP, 1)
        assertEquals(listOf(PRICE, CardMetric.EXCLUSIVE, RATING), top.top)

        val raw = RawOffer(Platform.UBER, 12.0, tripKm = 4.0, tripMin = 10, pickupKm = 1.0, pickupMin = 3)
        val exclusive = OfferEvaluator.evaluate(raw.copy(rawText = "UberX Exclusivo R$ 12,00"), FilterProfile(), VehicleCostConfig())
        val common = OfferEvaluator.evaluate(raw.copy(rawText = "UberX R$ 12,00"), FilterProfile(), VehicleCostConfig())
        assertEquals(true, CardValues.isExclusive(exclusive))
        assertEquals(false, CardValues.isExclusive(common))
        assertEquals("Exclusivo", CardValues.full(CardMetric.EXCLUSIVE, exclusive))
        assertEquals("Exclusivo", CardValues.compact(CardMetric.EXCLUSIVE, exclusive))
        assertEquals("", CardValues.full(CardMetric.EXCLUSIVE, common))
        // Sem cor de semáforo: não muda a corrida ótima.
        assertNull(CardValues.tone(CardMetric.EXCLUSIVE, exclusive, FilterProfile()))
    }

    @Test
    fun `cores da exclusiva salvam e leem`() {
        val def = ExclusiveLook.DEFAULT
        assertEquals(ExclusiveLook.DEFAULT_BORDER, def.border)
        assertNull(def.background)
        assertEquals(def, ExclusiveLook.decode(def.encode()))
        val custom = ExclusiveLook(border = null, background = 0xFF7B1FA2.toInt())
        assertEquals(custom, ExclusiveLook.decode(custom.encode()))
        // Sem borda, a tag fica no azul padrão.
        assertEquals(ExclusiveLook.DEFAULT_BORDER, custom.tagColor)
        assertEquals(0xFFFFD600.toInt(), ExclusiveLook(border = 0xFFFFD600.toInt()).tagColor)
        // Texto estranho volta ao padrão.
        assertEquals(def, ExclusiveLook.decode(null))
        assertEquals(def, ExclusiveLook.decode("lixo"))
        assertEquals(ExclusiveLook.DEFAULT_BORDER, ExclusiveLook.COLORS.first())
        assertEquals(ExclusiveLook.COLORS.distinct(), ExclusiveLook.COLORS)
    }
}
