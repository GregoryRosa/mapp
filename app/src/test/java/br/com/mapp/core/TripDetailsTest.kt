package br.com.mapp.core

import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.OfferMetrics
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import br.com.mapp.core.repo.OfferRecord
import br.com.mapp.core.trip.ManualTrip
import br.com.mapp.core.trip.TripCapture
import br.com.mapp.core.trip.TripDetails
import br.com.mapp.core.trip.TripDetailsScreen
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripDetailsTest {

    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private val pickup = "Rua Coronel Bordini, Mont'Serrat - Porto Alegre - RS, 90440-003, Brasil"
    private val dropoff = "R. Ramiro Barcelos, Moinhos de Vento - Porto Alegre - RS, 90035-001, Brasil"

    // Tela "Detalhes da viagem" da Uber (print de 27/11/2026) como chega pela Acessibilidade.
    private val tree = listOf(
        "Detalhes da viagem", "Electric • 27 de nov. de 2026 • 6:35", "R$ 6,47", "Preço antecipado: R$ 6,47",
        "Duração", "4 min 49 segundos", "Distância", "1.95 km", pickup, dropoff,
        "Pontos ganhos: 1 ponto", "Seus ganhos",
    )

    // A mesma tela pelo OCR: nomes do mapa, rótulos na mesma linha e endereço quebrado em duas.
    private val ocr = listOf(
        "Detalhes da viagem", "Electric • 27 de nov. de 2026 • 6:35", "R$ 6,47", "Preço antecipado: R$ 6,47",
        "Hospital Moinhos", "Vento", "Parque Moinhos", "de Vento", "Banco de Leite",
        "Duração Distância", "4 min 49 segundos 1.95 km",
        "Rua Coronel Bordini, Mont'Serrat -", "Porto Alegre - RS, 90440-003, Brasil",
        "R. Ramiro Barcelos, Moinhos de Vento -", "Porto Alegre - RS, 90035-001, Brasil",
        "Pontos ganhos: 1 ponto", "Seus ganhos",
    )

    @After fun reset() {
        TripCapture.cancel()
        TripCapture.consume()
    }

    @Test fun le_a_tela_pelo_texto() {
        val d = TripDetailsScreen.read(Platform.UBER, tree, zone = zone)!!
        assertEquals(6.47, d.price!!, 1e-9)
        assertEquals("Electric", d.category)
        assertEquals(at(2026, 11, 27, 6, 35), d.atMillis)
        assertEquals(1.95, d.km!!, 1e-9)
        assertEquals(289, d.seconds)
        assertEquals(5, d.minutes)
        assertEquals(pickup, d.pickup)
        assertEquals(dropoff, d.dropoff)
        assertTrue(d.stops.isEmpty())
        assertTrue(d.complete)
    }

    @Test fun le_a_tela_pela_imagem() {
        val d = TripDetailsScreen.read(Platform.UBER, ocr, fromOcr = true, zone = zone)!!
        assertEquals(6.47, d.price!!, 1e-9)
        assertEquals(1.95, d.km!!, 1e-9)
        assertEquals(289, d.seconds)
        assertEquals(pickup, d.pickup)
        assertEquals(dropoff, d.dropoff)
        assertTrue(d.complete)
    }

    @Test fun outras_telas_e_outros_apps_nao_contam() {
        assertNull(TripDetailsScreen.read(Platform.UBER, listOf("Página inicial", "R$ 0,00", "HOJE"), zone = zone))
        assertNull(TripDetailsScreen.read(Platform.NINETY_NINE, tree, zone = zone))
        // Tela certa, mas o valor ainda não carregou.
        assertNull(TripDetailsScreen.read(Platform.UBER, listOf("Detalhes da viagem", "Duração"), zone = zone))
    }

    @Test fun formatos_variados() {
        val d = TripDetailsScreen.read(
            Platform.UBER,
            listOf(
                "Detalhes da viagem", "UberX · 3 de dez. de 2026 · 11:05 PM", "R$ 1.234,50",
                "1 h 12 min", "38,4 km", "Av. Ipiranga, 1000, Porto Alegre", "Rua X, 10, Canoas",
                "Rua Y, 20, Esteio",
            ),
            zone = zone,
        )!!
        assertEquals(1234.5, d.price!!, 1e-9)
        assertEquals("UberX", d.category)
        assertEquals(at(2026, 12, 3, 23, 5), d.atMillis)
        assertEquals(38.4, d.km!!, 1e-9)
        assertEquals(72 * 60, d.seconds)
        assertEquals("Av. Ipiranga, 1000, Porto Alegre", d.pickup)
        assertEquals(listOf("Rua X, 10, Canoas"), d.stops)
        assertEquals("Rua Y, 20, Esteio", d.dropoff)
    }

    @Test fun captura_so_armada_e_completa_na_hora() {
        val d = TripDetailsScreen.read(Platform.UBER, tree, zone = zone)!!
        assertFalse(TripCapture.offer(d, 1_000))
        assertNull(TripCapture.result.value)

        TripCapture.arm(1_000)
        assertTrue(TripCapture.isArmed(2_000))
        assertTrue(TripCapture.offer(d, 2_000))
        assertFalse(TripCapture.isArmed(2_001))
        assertEquals(d, TripCapture.consume())
        assertNull(TripCapture.result.value)
    }

    @Test fun captura_incompleta_espera_e_fica_com_a_melhor() {
        TripCapture.arm(0)
        val partial = TripDetails(price = 6.47, atMillis = 5L)
        val better = partial.copy(km = 1.95, pickup = "Rua A, 1, POA")
        assertFalse(TripCapture.offer(partial, 100))
        assertFalse(TripCapture.offer(better, 1_000))
        assertTrue(TripCapture.offer(partial, 100 + TripCapture.PARTIAL_WAIT_MS))
        assertEquals(better, TripCapture.consume())
    }

    @Test fun captura_vence() {
        TripCapture.arm(0)
        val d = TripDetailsScreen.read(Platform.UBER, tree, zone = zone)!!
        assertFalse(TripCapture.offer(d, TripCapture.ARM_MS + 1))
        TripCapture.arm(0)
        TripCapture.cancel()
        assertFalse(TripCapture.offer(d, 10))
    }

    private fun record(id: Long, price: Double, at: Long, platform: Platform = Platform.UBER, accepted: Boolean? = null) =
        OfferRecord(
            id,
            EvaluatedOffer(
                RawOffer(platform, price, capturedAt = at),
                OfferMetrics(null, null, null, null, null, null),
                Signal.GREEN,
                emptyList(),
            ),
            accepted,
        )

    @Test fun acha_a_oferta_da_mesma_viagem() {
        val t = at(2026, 11, 27, 6, 35)
        val d = TripDetails(price = 6.47, atMillis = t)
        val offers = listOf(
            record(1, 6.47, t - 40 * 60_000), // longe demais
            record(2, 6.47, t - 3 * 60_000),
            record(3, 6.47, t - 60_000, platform = Platform.NINETY_NINE),
            record(4, 7.10, t - 30_000),
            record(5, 6.47, t + 10 * 60_000),
        )
        assertEquals(2L, ManualTrip.match(d, offers)?.id)
        assertNull(ManualTrip.match(d.copy(price = 9.0), offers))
        assertNull(ManualTrip.match(d.copy(atMillis = null), offers))
    }

    @Test fun oferta_e_horario_digitado() {
        val t = ManualTrip.parseDateTime("27/11/2026 06:35", zone)!!
        assertEquals(at(2026, 11, 27, 6, 35), t)
        assertEquals("27/11/2026 06:35", ManualTrip.formatDateTime(t, zone))
        assertNull(ManualTrip.parseDateTime("31/02/2026 06:35", zone))
        assertNull(ManualTrip.parseDateTime("ontem", zone))

        val d = TripDetailsScreen.read(Platform.UBER, tree, zone = zone)!!
        val raw = ManualTrip.offer(d, t)
        assertEquals(6.47, raw.price, 1e-9)
        assertEquals(1.95, raw.tripKm!!, 1e-9)
        assertEquals(5, raw.tripMin)
        assertNull(raw.pickupKm)
        assertEquals("Electric", raw.category)
        assertEquals(pickup, raw.pickupAddress)
        assertEquals(t, raw.capturedAt)
        assertEquals(ManualTrip.TAG, raw.rawText)
        assertNotNull(raw.dropoffAddress)
    }

    // ------------------------------------------------------------------ 99 (print de 26/12/2026)

    private val tree99 = listOf(
        "Detalhes da corrida", "Você ganhou", "R$14,30", "Duração", "10m7s", "Distância", "4,5 km",
        "Tipo de corrida", "Plus", "Método de pagamento", "Online", "Seus ganhos", "Fare", "R$14,30", "Total", "R$14,30",
        "Pago pelo passageiro", "Total", "R$17,30", "Taxa99", "Total", "-R$3,00",
    )

    @Test fun le_a_tela_da_99() {
        // Pela imagem: rótulos e valores lado a lado, título coberto pelo ícone "M".
        val ocr99 = listOf("etalhes da corrida", "Você ganhou", "R$14,30", "Duração", "Distância", "10m7s 4,5 km", "Tipo de corrida Plus") + tree99.drop(9)
        val semTitulo = tree99.drop(1)
        for ((lines, ocr) in listOf(tree99 to false, ocr99 to true, semTitulo to true)) {
            val d = TripDetailsScreen.read(Platform.NINETY_NINE, lines, fromOcr = ocr, zone = zone)!!
            assertEquals(Platform.NINETY_NINE, d.platform)
            assertEquals(14.30, d.price!!, 1e-9)
            assertEquals(4.5, d.km!!, 1e-9)
            assertEquals(607, d.seconds)
            assertEquals(10, d.minutes)
            assertEquals("Plus", d.category)
            assertNull(d.atMillis)
            assertNull(d.pickup)
            assertFalse(d.complete) // a data está no fim da tela
        }
        fun read(vararg change: Pair<String, String>) =
            TripDetailsScreen.read(Platform.NINETY_NINE, tree99.map { t -> change.toMap()[t] ?: t }, zone = zone)!!
        assertEquals(3900, read("10m7s" to "1h5m").seconds)
        assertEquals(12 * 60, read("10m7s" to "12m").seconds)
        assertEquals(607, read("10m7s" to "10m75").seconds) // OCR leu o "s" como "5"
        assertEquals("Pop", read("Plus" to "99Pop").category)
        // Tela da 99 não vale para a Uber; outras telas da 99 não valem.
        assertNull(TripDetailsScreen.read(Platform.UBER, tree99, zone = zone))
        assertNull(TripDetailsScreen.read(Platform.NINETY_NINE, listOf("R$14,30", "Conectar"), zone = zone))
    }

    @Test fun viagem_da_99_sem_data_acha_a_oferta() {
        val d = TripDetailsScreen.read(Platform.NINETY_NINE, tree99, zone = zone)!!
        val n99 = Platform.NINETY_NINE
        fun km(r: OfferRecord, km: Double) = r.copy(evaluated = r.evaluated.copy(raw = r.evaluated.raw.copy(tripKm = km)))
        val offers = listOf(
            km(record(1, 14.30, 100, n99), 4.5),
            km(record(2, 14.30, 200, n99), 4.6),
            km(record(3, 14.30, 300, n99), 9.0), // mesmo valor, outra corrida
            km(record(4, 14.30, 400), 4.5), // Uber
            km(record(5, 14.30, 500, n99, accepted = true), 4.5), // já contada
        )
        assertEquals(2L, ManualTrip.guess(d, offers)?.id)
        assertEquals(5L, ManualTrip.guess(d, offers.takeLast(1))?.id)
        assertNull(ManualTrip.guess(d, offers.subList(2, 4)))
    }

    private val pickup99 = "Avenida Bpo. João Scalabrini, Jardim Itu, Porto Alegre - RS"
    private val dropoff99 = "Hospital Nossa Senhora da Conceição - Avenida Francisco Trein, Cristo Redentor, Porto Al"

    // O fim da mesma tela, depois de rolar (print de 26/12/2026).
    private val end99 = listOf(
        "Detalhes da corrida", "Total", "R$17,30", "Taxa99", "Total", "-R$3,00", "Detalhes da corrida", "Eduarda",
        "26/12/2026 06:45:44", pickup99, dropoff99, "Atalhos do teclado", "Dados cartográficos ©2026 Google", "Termos",
    )
    private val endOcr99 = end99.take(9) + listOf(
        "Avenida Bpo. João Scalabrini, Jardim Itu, Porto", "Alegre - RS",
        "Hospital Nossa Senhora da Conceição - Avenida", "Francisco Trein, Cristo Redentor, Porto Al",
        "Aeroporto", "SARANDI", "SANTA ROSA", "Internacional", "Parque", "Google", "Atalhos do teclado",
    )

    @Test fun le_a_data_e_os_enderecos_no_fim_da_tela_da_99() {
        for ((lines, ocr) in listOf(end99 to false, endOcr99 to true)) {
            val d = TripDetailsScreen.read(Platform.NINETY_NINE, lines, fromOcr = ocr, zone = zone)!!
            assertNull(d.price) // nunca o pago pelo passageiro nem a taxa
            assertEquals(at(2026, 12, 26, 6, 45), d.atMillis)
            assertEquals(pickup99, d.pickup)
            assertEquals(dropoff99, d.dropoff)
            assertTrue(d.stops.isEmpty())
        }
        // 1ª linha coberta pelo ícone "M": o pedaço que sobra não vira endereço.
        val covered = TripDetailsScreen.read(Platform.NINETY_NINE, endOcr99 - endOcr99[9], fromOcr = true, zone = zone)!!
        assertNull(covered.pickup)
        assertEquals(dropoff99, covered.dropoff)
        // Texto inteiro de uma vez (partes fora da vista entregues pelo app).
        val whole = TripDetailsScreen.read(Platform.NINETY_NINE, tree99 + end99.drop(6), zone = zone)!!
        assertTrue(whole.complete)
        assertEquals(14.30, whole.price!!, 1e-9)
    }

    @Test fun captura_da_99_junta_o_topo_e_o_fim() {
        val top = TripDetailsScreen.read(Platform.NINETY_NINE, tree99, zone = zone)!!
        val end = TripDetailsScreen.read(Platform.NINETY_NINE, endOcr99, fromOcr = true, zone = zone)!!
        TripCapture.arm(0)
        assertFalse(TripCapture.offer(top, 100))
        assertFalse(TripCapture.takeScrollHint(200))
        assertFalse(TripCapture.offer(top, 2_000))
        assertTrue(TripCapture.takeScrollHint(2_000))
        assertFalse(TripCapture.takeScrollHint(2_100)) // avisa uma vez só
        assertTrue(TripCapture.offer(end, 6_000))
        val d = TripCapture.consume()!!
        assertEquals(14.30, d.price!!, 1e-9)
        assertEquals(at(2026, 12, 26, 6, 45), d.atMillis)
        assertEquals(pickup99, d.pickup)
        assertEquals("Plus", d.category)

        // Não rolou: entrega sem a data depois da espera.
        TripCapture.arm(0)
        assertFalse(TripCapture.offer(top, 100))
        assertTrue(TripCapture.offer(top, 100 + TripCapture.SCROLL_WAIT_MS))
        assertNull(TripCapture.consume()!!.atMillis)

        // Abriu outra corrida no meio: não mistura.
        TripCapture.arm(0)
        assertFalse(TripCapture.offer(top.copy(price = 9.9, km = 1.0), 100))
        assertFalse(TripCapture.offer(top, 1_000))
        assertTrue(TripCapture.offer(end, 2_000))
        assertEquals(4.5, TripCapture.consume()!!.km!!, 1e-9)
    }
}
