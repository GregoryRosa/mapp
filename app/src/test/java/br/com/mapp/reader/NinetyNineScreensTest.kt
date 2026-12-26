package br.com.mapp.reader

import br.com.mapp.core.copilot.OnlineApps
import br.com.mapp.core.copilot.OnlineScreen
import br.com.mapp.core.copilot.OnlineState
import br.com.mapp.core.copilot.RideOnline
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.TripStage
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.TripEvent
import br.com.mapp.core.shift.TripMatcher
import br.com.mapp.reader.parser.NinetyNineParser
import br.com.mapp.reader.parser.NinetyNineScreen
import br.com.mapp.reader.parser.NinetyNineTrip
import br.com.mapp.reader.parser.TripStageTracker
import br.com.mapp.reader.parser.TripScreens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telas da 99 transcritas dos prints do dono (25/12/2026). [offer] é de exemplo; [real] veio do print de 26/12/2026. */
class NinetyNineScreensTest {

    private val fuel = listOf(
        "99 Abastece", "Mais", "Posto Trapézio Alm 09", "R$5,54", "R$6,49",
        "Av. Luiz Pasteur, 4791 - Santo In...", "6.5km",
    )
    private val home = listOf("R$0,00", "Aeroporto Internacional Sa", "NAVEGANTES", "Av. Sertório") + fuel + "Buscando"
    private val navigation = listOf(
        "837 m", "Acesso Seis Trevo Carrion J...", "Tempo semelhante", "Distância semelhante", "Av. dos Estados",
        "33", "0", "km/h", "Av. Farrapos", "4 min · 1,6 km", "Chegada prevista: 19:30",
    )
    private val offer = listOf(
        "99Pop", "R$ 14,90", "3 min · 0,9 km", "Rua C, 45 - Centro", "18 min · 9,4 km", "Av. D, 2000 - Jardim", "Aceitar",
    )

    @Test
    fun `anuncio do 99 Abastece nao e corrida`() {
        for (ocr in listOf(false, true)) {
            assertNull(NinetyNineParser.parse(home, ocr))
            assertNull(NinetyNineParser.parse(fuel, ocr))
            // Título fora da tela (rolagem) ou não lido: valor + endereço + distância continua não sendo corrida.
            assertNull(NinetyNineParser.parse(home - "99 Abastece", ocr))
            // Distância na mesma linha do endereço e tela da navegação junto.
            assertNull(NinetyNineParser.parse(fuel.take(5) + "Av. Luiz Pasteur, 4791 - Santo In... 6.5km" + navigation, ocr))
            assertNull(NinetyNineParser.parse(home + navigation, ocr))
        }
    }

    @Test
    fun `lista de postos com tempo e km nao e corrida`() {
        val list = listOf("99 Abastece", "Posto A", "R$ 5,54", "Av. X, 10 - Centro", "12 min · 6,5 km")
        assertNull(NinetyNineParser.parse(list))
        assertNull(NinetyNineParser.parse(list, fromOcr = true))
    }

    @Test
    fun `oferta por cima da tela inicial le o valor da corrida, nao o do posto`() {
        for (ocr in listOf(false, true)) for (screen in listOf(home + offer, offer + home, offer, offer.dropLast(1))) {
            val o = NinetyNineParser.parse(screen, ocr)!!
            assertEquals(14.90, o.price, 0.001)
            assertEquals(0.9, o.pickupKm!!, 0.001)
            assertEquals(9.4, o.tripKm!!, 0.001)
            assertEquals("Rua C, 45 - Centro", o.pickupAddress)
        }
        // Título do anúncio seguido direto da oferta: nada da oferta é cortado.
        assertEquals(14.90, NinetyNineParser.parse(listOf("99 Abastece") + offer)!!.price, 0.001)
    }

    @Test
    fun `navegacao da 99 nao e corrida nem etapa`() {
        assertNull(NinetyNineParser.parse(navigation))
        assertNull(NinetyNineParser.parse(navigation, fromOcr = true))
        assertNull(TripScreens.detect(navigation, fromOcr = true, platform = Platform.NINETY_NINE))
        assertNull(TripScreens.detect(navigation + "Buscando", fromOcr = true, platform = Platform.NINETY_NINE))
    }

    @Test
    fun `Buscando e a tela inicial so na 99 e so pela imagem`() {
        assertEquals(TripStage.IDLE, TripScreens.detect(home, fromOcr = true, platform = Platform.NINETY_NINE)?.stage)
        assertNull(TripScreens.detect(home, platform = Platform.NINETY_NINE))
        assertNull(TripScreens.detect(home, fromOcr = true, platform = Platform.UBER))
        assertNull(TripScreens.detect(listOf("Buscando passageiro"), fromOcr = true, platform = Platform.NINETY_NINE))
    }

    // ------------------------------------------------------------------ corrida real (prints de 26/12/2026)

    private val real = listOf(
        "VILA IPIRANGA", "Plus • Pgto. no app", "R$14,30", "1,3x", "R$1,90/km", "R$2,42 Tarifa base dinâmica incl.",
        "4,89 • 891 corridas", "Perfil Premium", "8 min (3 km)", "Avenida Bpo. João Scalabrini, 329,", "Jardim Itu",
        "9 min (4,5 km)", "Hospital Nossa Senhora da", "Conceição - HNSC, Avenida Francis…",
    )
    private val pickup = listOf(
        "9 m", "R. Carlos Silveira Martins Pa...", "Avenida Bpo. João Scalabrini, 329, Jardim", "Itu, Porto Alegre - RS, 91225-120, Brasil",
        "Bourbon Sh", "0", "km/h", "7 min • 3 km", "Chegada prevista: 06:45", "Eduarda >", "4,89★ • 891 corridas", "Cheguei no embarque",
    )
    private val waiting = listOf(
        "Avenida Bpo. João Scalabrini, 329, Jardim", "Street View", "Passageiro a caminho. Entre em", "contato para avisar que você chegou.",
        "Por favor, aguarde", "1:57", "Uma taxa de espera será cobrada", "depois que a contagem regressiva ...",
        "Eduarda >", "4,89★ • 891 corridas", "Iniciar com PIN",
    )
    private val riding = listOf(
        "92 m", "R. Dona Adda Mascarenhas ...", "Hospital Nossa Senhora da Conceição -", "Tempo semelhante", "594 m mais curto",
        "22", "km/h", "10 min • 4,4 km", "Chegada prevista: 06:56", "Finalizar corrida",
    )
    private val rating = listOf("R. Sapé", "Como foi sua corrida com Eduarda?", "Avaliar como anônimo", "Pular")

    /** Painel recolhido: sem nome e sem botão. */
    private fun nav(eta: String) = listOf("9 m", "R. Carlos Silveira", "0", "km/h", eta, "Chegada prevista: 06:45")

    @Test
    fun `oferta real da 99`() {
        for (ocr in listOf(false, true)) {
            // Sem "Perfil Premium", a linha "891 corridas" fica colada na busca e não pode virar rótulo de viagem.
            for (lines in listOf(real, real - "Perfil Premium", home + real)) {
                val o = NinetyNineParser.parse(lines, ocr)!!
                assertEquals(14.30, o.price, 0.001)
                assertEquals(3.0, o.pickupKm!!, 0.001)
                assertEquals(8, o.pickupMin)
                assertEquals(4.5, o.tripKm!!, 0.001)
                assertEquals(9, o.tripMin)
                assertEquals(4.89, o.passengerRating!!, 0.001)
                assertEquals("Plus", o.category)
            }
        }
        val o = NinetyNineParser.parse(real, fromOcr = true)!!
        assertEquals("Avenida Bpo. João Scalabrini, 329, Jardim Itu", o.pickupAddress)
        assertEquals("Hospital Nossa Senhora da Conceição - HNSC, Avenida Francis…", o.dropoffAddress)
        assertEquals("Pop", NinetyNineParser.categoryOf("99Pop • Dinheiro"))
    }

    @Test
    fun `destino lido pela metade e completado no quadro seguinte`() {
        var shown: RawOffer? = null
        val t = OfferTracker(true, { shown = it }, { shown = null })
        t.onImage(OfferTracker.Mode.WINDOW, NinetyNineParser.parse(real.dropLast(1), true), 0) { true }
        assertEquals("Hospital Nossa Senhora da", shown!!.dropoffAddress)
        t.onImage(OfferTracker.Mode.WINDOW, NinetyNineParser.parse(real, true), 1_200) { true }
        assertTrue(shown!!.dropoffAddress!!.startsWith("Hospital Nossa Senhora da Conceição"))
    }

    @Test
    fun `telas com o botao a vista`() {
        for (ocr in listOf(false, true)) {
            assertEquals(NinetyNineScreen(NinetyNineScreen.Kind.PICKUP, "eduarda", 3.0), NinetyNineScreen.detect(pickup, ocr))
            assertEquals(NinetyNineScreen(NinetyNineScreen.Kind.WAITING, "eduarda"), NinetyNineScreen.detect(waiting, ocr))
            assertEquals(NinetyNineScreen(NinetyNineScreen.Kind.RIDING, null, 4.4), NinetyNineScreen.detect(riding, ocr))
        }
        assertEquals(TripStage.FINISHED, TripScreens.detect(rating, true, Platform.NINETY_NINE)?.stage)
        assertNull(NinetyNineScreen.detect(home, true))
        for (screen in listOf(pickup, waiting, riding, rating)) assertNull(NinetyNineParser.parse(screen, true))
    }

    /** Leitor + acompanhamento, como no aparelho: cada tela é lida 3 vezes, a cada 1,2 s. */
    private inner class Phone {
        val trip = NinetyNineTrip()
        val stages = TripStageTracker()
        val matcher = TripMatcher<String>()
        val log = ArrayList<String>()

        fun offer(key: String, now: Long, raw: RawOffer = NinetyNineParser.parse(real, true)!!) {
            trip.onOffer(raw, now)
            matcher.offerSeen(key, now, raw.pickupKm, raw.tripKm, 17 * min, Platform.NINETY_NINE, raw.pickupMin)
        }

        fun see(lines: List<String>, at: Long) = repeat(3) { i ->
            val now = at + i * 1_200L
            val event = trip.read(
                TripScreens.detect(lines, true, Platform.NINETY_NINE)?.copy(platform = Platform.NINETY_NINE),
                NinetyNineScreen.detect(lines, true), now,
            )
            for (e: TripEvent in stages.read(event, now)) {
                val r = matcher.onStage(e, now)
                r.count?.let { matcher.markCounted(it); log += "conta $it" }
                if (r.started) log += "embarcou"
                if (e.stage == TripStage.FINISHED) log += if (r.lateFinish) "atrasada" else "fim"
                if (r.cancelledPickup) log += "cancelada"
                repeat(r.finishedUnseen) { log += "fim" }
            }
        }
    }

    private val min = 60_000L

    @Test
    fun `corrida inteira com o painel aberto`() {
        val p = Phone()
        p.see(home, -10_000)
        p.offer("a", 0)
        p.see(pickup, 20_000); p.see(waiting, 8 * min); p.see(riding, 9 * min); p.see(rating, 18 * min); p.see(home, 19 * min)
        assertEquals(listOf("conta a", "embarcou", "fim"), p.log)
        assertEquals(0, p.matcher.openRides)
    }

    @Test
    fun `corrida inteira com o painel recolhido, sem botao nem nome`() {
        val p = Phone()
        p.offer("a", 0)
        p.see(nav("7 min • 3 km"), 20_000); p.see(nav("2 min • 852 m"), 6 * min)
        assertEquals(listOf("conta a"), p.log)
        p.see(waiting, 8 * min); p.see(nav("10 min • 4,4 km"), 9 * min); p.see(nav("1 min • 200 m"), 17 * min)
        p.see(rating, 18 * min)
        assertEquals(listOf("conta a", "embarcou", "fim"), p.log)
    }

    @Test
    fun `espera nao lida, embarque pelo salto dos km`() {
        val p = Phone()
        p.offer("a", 0)
        p.see(nav("7 min • 3 km"), 20_000); p.see(nav("1 min • 150 m"), 8 * min); p.see(nav("10 min • 4,4 km"), 9 * min)
        assertEquals(listOf("conta a", "embarcou"), p.log)
    }

    @Test
    fun `painel aberto e recolhido no meio nao conta duas vezes`() {
        val p = Phone()
        p.offer("a", 0)
        p.see(nav("7 min • 3 km"), 20_000); p.see(pickup, 60_000); p.see(nav("5 min • 2 km"), 2 * min); p.see(pickup, 4 * min)
        p.see(waiting, 8 * min); p.see(riding, 9 * min); p.see(nav("8 min • 4 km"), 10 * min); p.see(riding, 12 * min)
        p.see(rating, 18 * min)
        assertEquals(listOf("conta a", "embarcou", "fim"), p.log)
    }

    @Test
    fun `corrida aceita durante a outra comeca depois do fim`() {
        val p = Phone()
        p.offer("a", 0)
        p.see(nav("7 min • 3 km"), 20_000); p.see(waiting, 8 * min); p.see(nav("10 min • 4,4 km"), 9 * min)
        p.offer("b", 14 * min)
        p.see(nav("3 min • 1 km"), 15 * min)
        assertEquals(listOf("conta a", "embarcou"), p.log)
        p.see(rating, 18 * min); p.see(nav("4 min • 2 km"), 19 * min)
        assertEquals(listOf("conta a", "embarcou", "fim", "conta b"), p.log)
    }

    @Test
    fun `navegacao sem corrida e oferta recusada nao contam`() {
        val p = Phone()
        p.see(nav("5 min • 2,3 km"), 0)
        p.offer("a", 1 * min)
        p.see(home, 70_000) // recusou: voltou a buscar
        p.see(nav("5 min • 2,3 km"), 90_000)
        p.offer("b", 5 * min)
        p.see(nav("30 min • 20 km"), 5 * min + 10_000) // longe demais para ser a busca da oferta
        assertEquals(emptyList<String>(), p.log)
    }

    @Test
    fun `motorista cancela e a 99 volta a buscar`() {
        val p = Phone()
        p.offer("a", 0)
        p.see(nav("7 min • 3 km"), 20_000)
        p.see(home, 60_000); p.see(home, 64_000)
        assertEquals(listOf("conta a", "cancelada"), p.log)
    }

    @Test
    fun `corrida so lida com o passageiro a bordo ainda conta`() {
        val p = Phone()
        p.offer("a", 0)
        p.see(riding, 9 * min); p.see(rating, 18 * min)
        assertEquals(listOf("conta a", "embarcou", "fim"), p.log)
    }

    // ------------------------------------------------------------------ offline (print de 26/12/2026)

    private val offline = listOf(
        "R$14,30", "RIO BRANCO", "Aeroporto Internacional Salgad...", "Av. Ceará", "Deseja", "adicionar c...", "Compartilhar", "Conectar",
    )

    @Test
    fun `Conectar e offline, Buscando e online`() {
        assertEquals(OnlineState.OFFLINE, OnlineScreen.detect(Platform.NINETY_NINE, offline))
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.NINETY_NINE, home))
        assertNull(OnlineScreen.detect(Platform.NINETY_NINE, home + offline))
        for (s in listOf(real, pickup, waiting, riding, rating)) assertNull(OnlineScreen.detect(Platform.NINETY_NINE, s))
        assertNull(OnlineScreen.detect(Platform.UBER, offline))
        assertNull(OnlineScreen.detect(Platform.INDRIVE, offline))
        assertNull(NinetyNineParser.parse(offline, true))
        assertEquals(TripStage.IDLE, TripScreens.detect(offline, true, Platform.NINETY_NINE)?.stage)
    }

    @Test
    fun `offline num app com o outro online continua trabalhando`() {
        val apps = OnlineApps()
        val uber = Platform.UBER
        val n99 = Platform.NINETY_NINE
        assertFalse(apps.read(RideOnline(uber, OnlineState.OFFLINE), 0)) // já estava offline: não é troca
        apps.read(RideOnline(uber, OnlineState.ONLINE), 0)
        apps.read(RideOnline(n99, OnlineState.ONLINE), 1 * min)
        assertTrue(apps.read(RideOnline(uber, OnlineState.OFFLINE), 2 * min))
        assertTrue(apps.otherOnline(uber, 20 * min))
        assertFalse(apps.otherOnline(uber, 32 * min)) // 99 fechada há muito tempo
        assertTrue(apps.read(RideOnline(n99, OnlineState.OFFLINE), 33 * min))
        assertFalse(apps.otherOnline(n99, 33 * min))
        assertFalse(apps.otherOnline(uber, 33 * min))
        assertTrue(apps.isOffline(uber))
        // Uber online segura a jornada até a tela offline dela ser lida, por mais que demore.
        apps.read(RideOnline(uber, OnlineState.ONLINE), 40 * min)
        assertFalse(apps.isOffline(uber))
        assertTrue(apps.otherOnline(n99, 200 * min))
    }
}
