package br.com.mapp.reader

import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.TripStage
import br.com.mapp.reader.parser.NinetyNineParser
import br.com.mapp.reader.parser.TripScreens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Telas da 99 transcritas dos prints do dono (25/12/2026). A oferta usada aqui é de exemplo: falta o print dela. */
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
}
