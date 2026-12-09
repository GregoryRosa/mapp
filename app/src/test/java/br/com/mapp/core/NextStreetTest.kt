package br.com.mapp.core

import br.com.mapp.core.geo.StreetView
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.nav.MoveFix
import br.com.mapp.core.nav.NavInstruction
import br.com.mapp.core.nav.NavInstructions
import br.com.mapp.core.nav.NavText
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.core.nav.NextFetch
import br.com.mapp.core.geo.StreetFraming
import br.com.mapp.core.geo.StreetZoom
import br.com.mapp.core.nav.NextStreetSize
import br.com.mapp.core.nav.NextStreet
import br.com.mapp.core.nav.TurnSide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Foto da próxima rua: leitura da instrução do Waze/Google Maps e onde fotografar. */
class NextStreetTest {

    // ------------------------------------------------------------------ leitura da instrução

    @Test
    fun googleMapsBannerFromTree() {
        // Print do dono (09/12/2026): banner "450 m / R. Leme", "Depois," e a barra de baixo.
        val i = NavInstructions.parseTexts(listOf("450 m", "R. Leme", "Depois,", "Uber", "2min", "700 m • 20:18"))
        assertNotNull(i)
        assertEquals("R. Leme", i!!.street)
        assertEquals(450, i.meters)
        assertEquals(TurnSide.UNKNOWN, i.turn)
        assertEquals("➜ R. Leme · 450 m", i.label)
    }

    @Test
    fun phraseGivesSideAndDistanceNextToIt() {
        val i = NavInstructions.parseTexts(listOf("Vire à direita em direção a R. Leme", "450 m"))!!
        assertEquals("R. Leme", i.street)
        assertEquals(450, i.meters)
        assertEquals(TurnSide.RIGHT, i.turn)
        assertEquals("↱ R. Leme · 450 m", i.label)
    }

    @Test
    fun phraseWithDistanceInside() {
        val i = NavInstructions.parseTexts(listOf("Em 1,2 km, vire à esquerda na Av. Eduardo Prado"))!!
        assertEquals("Av. Eduardo Prado", i.street)
        assertEquals(1200, i.meters)
        assertEquals(TurnSide.LEFT, i.turn)
    }

    @Test
    fun streetNameDoesNotDecideTheSide() {
        val i = NavInstructions.parseTexts(listOf("Vire à esquerda na Rua Direita", "200 m"))!!
        assertEquals("Rua Direita", i.street)
        assertEquals(TurnSide.LEFT, i.turn)
        val banner = NavInstructions.parseTexts(listOf("150 m", "Rua Direita"))!!
        assertEquals(TurnSide.UNKNOWN, banner.turn)
    }

    @Test
    fun nextStepLineIsIgnored() {
        val i = NavInstructions.parseTexts(listOf("300 m", "Av. Brasil", "Depois, vire à direita na R. Augusta"))!!
        assertEquals("Av. Brasil", i.street)
        assertEquals(300, i.meters)
        assertEquals(TurnSide.UNKNOWN, i.turn)
    }

    @Test
    fun slightAndSharpTurns() {
        assertEquals(TurnSide.SLIGHT_RIGHT, NavInstructions.parseTexts(listOf("Mantenha-se à direita na Marginal Pinheiros", "1 km"))!!.turn)
        assertEquals(TurnSide.SHARP_LEFT, NavInstructions.turnOf("Vire acentuadamente à esquerda"))
        assertEquals(TurnSide.U_TURN, NavInstructions.turnOf("Faça o retorno"))
        assertEquals(TurnSide.ROUNDABOUT, NavInstructions.turnOf("Na rotatória, pegue a 2ª saída"))
    }

    @Test
    fun continueStraightIsNotATurn() {
        val i = NavInstructions.parseTexts(listOf("Siga pela Marginal Pinheiros por 3 km"))!!
        assertEquals("Marginal Pinheiros", i.street)
        assertEquals(TurnSide.STRAIGHT, i.turn)
        assertFalse(NextStreet.wantsPhoto(i.copy(meters = 200)))
        assertNull(NavInstructions.parseTexts(listOf("Siga por 2 km", "12 min", "20:18")))
    }

    @Test
    fun imageBannerIsTheBiggestStreetNearTheDistance() {
        // OCR da parte de cima do Google Maps: nomes do mapa pequenos, banner grande, número do MApp fora.
        val texts = listOf(
            NavText("Av. Juca Batista", height = 18, top = 10),
            NavText("JLH DISTRIBUIDORA DE GÁS", height = 16, top = 40),
            NavText("450 m", height = 50, top = 150),
            NavText("Uber", height = 34, top = 160),
            NavText("R. Leme", height = 56, top = 215),
            NavText("Depois,", height = 40, top = 330),
            NavText("Posto Shell", height = 20, top = 420),
            NavText("Av. Eduardo Prado", height = 22, top = 480),
        )
        val i = NavInstructions.parse(texts, fromImage = true)!!
        assertEquals("R. Leme", i.street)
        assertEquals(450, i.meters)
    }

    @Test
    fun imageWithoutDistanceNeedsABannerSizedName() {
        val banner = listOf(NavText("Rua Leme", height = 60, top = 100), NavText("Av. Brasil", height = 20, top = 400))
        assertEquals("Rua Leme", NavInstructions.parse(banner, fromImage = true)!!.street)
        val mapOnly = listOf(NavText("Rua Leme", height = 22, top = 100), NavText("Av. Brasil", height = 20, top = 400))
        assertNull(NavInstructions.parse(mapOnly, fromImage = true))
    }

    @Test
    fun numberAndUnitInSeparateTexts() {
        val i = NavInstructions.parse(
            listOf(NavText("450", 50, 100), NavText("m", 30, 110), NavText("Rua Leme", 50, 100, left = 300)),
            fromImage = true,
        )!!
        assertEquals(450, i.meters)
        assertEquals("Rua Leme", i.street)
    }

    @Test
    fun distances() {
        assertEquals(450, NavInstructions.standaloneDistance("450 m"))
        assertEquals(450, NavInstructions.standaloneDistance("450m"))
        assertEquals(1200, NavInstructions.standaloneDistance("1,2 km"))
        assertEquals(1200, NavInstructions.standaloneDistance("1.2 km"))
        assertEquals(1200, NavInstructions.standaloneDistance("1.200 m"))
        assertEquals(300, NavInstructions.standaloneDistance("Em 300 metros"))
        assertNull(NavInstructions.standaloneDistance("2 min"))
        assertNull(NavInstructions.standaloneDistance("700 m • 20:18"))
        assertNull(NavInstructions.standaloneDistance("R. Leme"))
        assertEquals("1,2 km", NavInstructions.formatMeters(1200))
        assertEquals("2 km", NavInstructions.formatMeters(2000))
        assertEquals("80 m", NavInstructions.formatMeters(80))
    }

    @Test
    fun streetNames() {
        assertTrue(NavInstructions.looksLikeStreet("R. Leme"))
        assertTrue(NavInstructions.looksLikeStreet("Rua Érico Veríssimo"))
        assertTrue(NavInstructions.looksLikeStreet("Av. Eduardo Prado"))
        assertTrue(NavInstructions.looksLikeStreet("SP-280"))
        assertTrue(NavInstructions.looksLikeStreet("Estr. do Campo Limpo"))
        assertFalse(NavInstructions.looksLikeStreet("Uber"))
        assertFalse(NavInstructions.looksLikeStreet("Posto Shell"))
        assertFalse(NavInstructions.looksLikeStreet("Rua"))
        assertEquals(NextStreet.key(NavInstruction("R. Leme", 300, TurnSide.RIGHT)), NextStreet.key(NavInstruction("R Leme", 120, TurnSide.RIGHT)))
    }

    // ------------------------------------------------------------------ onde fotografar

    private val here = GeoPoint(-23.6500, -46.7000)

    @Test
    fun whenToAskForThePhoto() {
        // Qualquer distância (pedido do dono, 09/12/2026): a foto sai assim que a próxima rua aparece.
        assertTrue(NextStreet.wantsPhoto(NavInstruction("R. Leme", 2_400, TurnSide.RIGHT)))
        assertTrue(NextStreet.wantsPhoto(NavInstruction("R. Leme", 300, TurnSide.UNKNOWN)))
        assertTrue(NextStreet.wantsPhoto(NavInstruction("R. Leme", 5, TurnSide.RIGHT)))
        assertTrue(NextStreet.wantsPhoto(NavInstruction("R. Leme", null, TurnSide.RIGHT)))
        assertFalse(NextStreet.wantsPhoto(NavInstruction("R. Leme", 300, TurnSide.STRAIGHT)))
    }

    @Test
    fun turnPointAheadAndCameraIntoTheNewStreet() {
        val shot = NextStreet.plan(here, 0.0, NavInstruction("R. Leme", 300, TurnSide.RIGHT))!!
        assertEquals(300.0, StreetView.metersBetween(here, shot.turnPoint), 1.0)
        assertTrue(shot.turnPoint.lat > here.lat)
        assertEquals(90.0, shot.heading, 0.01)
        assertFalse(shot.ahead)
        assertEquals(NextStreet.INTO_STREET_M, StreetView.metersBetween(shot.turnPoint, shot.lookFrom), 0.5)
        assertTrue(shot.lookFrom.lon > shot.turnPoint.lon)

        // Foto do Google já dentro da rua nova: olha ao longo dela.
        val inside = NextStreet.destination(shot.turnPoint, 90.0, 25.0)
        assertEquals(90.0, NextStreet.cameraHeading(shot, inside), 0.01)
        // Foto antes da esquina (na via de onde se vem): olha para a entrada da rua nova.
        val before = NextStreet.destination(shot.turnPoint, 180.0, 15.0)
        val aim = NextStreet.cameraHeading(shot, before)
        assertTrue("rumo $aim", aim in 30.0..80.0)
        assertEquals(90.0, NextStreet.cameraHeading(shot, null), 0.01)
    }

    @Test
    fun leftTurnHeadingWrapsAround() {
        val shot = NextStreet.plan(here, 30.0, NavInstruction("R. Leme", 200, TurnSide.LEFT))!!
        assertEquals(300.0, shot.heading, 0.01)
    }

    @Test
    fun unknownSideUsesTheStreetPointOrLooksAtTheCorner() {
        val instruction = NavInstruction("R. Leme", 200, TurnSide.UNKNOWN)
        val turn = NextStreet.destination(here, 0.0, 200.0)
        val west = NextStreet.destination(turn, 270.0, 300.0)
        val byGeocoder = NextStreet.plan(here, 0.0, instruction, west)!!
        assertFalse(byGeocoder.ahead)
        assertEquals(270.0, byGeocoder.heading, 0.5)

        val far = NextStreet.destination(turn, 270.0, 5_000.0)
        val ahead = NextStreet.plan(here, 0.0, instruction, far)!!
        assertTrue(ahead.ahead)
        assertEquals(0.0, ahead.heading, 0.01)
        assertTrue(ahead.lookFrom.lat < ahead.turnPoint.lat)
        assertNull(NextStreet.plan(here, 0.0, instruction.copy(meters = null)))
    }

    @Test
    fun carHeading() {
        val a = MoveFix(here, bearing = null, speed = null, at = 0)
        val north = MoveFix(NextStreet.destination(here, 0.0, 20.0), bearing = null, speed = null, at = 2_000)
        assertEquals(0.0, NextStreet.angleDiff(NextStreet.heading(a, north)!!, 0.0), 0.5)
        // Parado: o rumo do GPS não vale e o deslocamento é pequeno demais.
        val still = MoveFix(NextStreet.destination(here, 0.0, 2.0), bearing = 200.0, speed = 0.2, at = 2_000)
        assertNull(NextStreet.heading(a, still))
        val moving = MoveFix(here, bearing = 95.0, speed = 8.0, at = 2_000)
        assertEquals(95.0, NextStreet.heading(null, moving)!!, 0.01)
        assertEquals(10.0, NextStreet.angleDiff(355.0, 5.0), 0.001)
    }

    // ------------------------------------------------------------------ teste (Ajustes → Testar com o Google Maps)

    @Test
    fun photoComesAsSoonAsTheNextStreetAppears() {
        val far = NavInstruction("Av. Protásio Alves", 1_800, TurnSide.RIGHT)
        val near = NavInstruction("R. Leme", 300, TurnSide.RIGHT)
        // Longe da curva: pelo nome, na hora (antes esperava chegar a 350 m).
        assertEquals(NextFetch.BY_NAME, NextStreet.fetchMode(far, hasPosition = true, hasFix = true, hasHeading = true, sinceSeenMs = 0))
        // Perto e andando: esquina estimada pelo GPS.
        assertEquals(NextFetch.PRECISE, NextStreet.fetchMode(near, hasPosition = true, hasFix = true, hasHeading = true, sinceSeenMs = 0))
        // Perto, GPS acabou de ligar e o rumo não veio: espera um pouco; depois vai pelo nome.
        assertEquals(NextFetch.WAIT, NextStreet.fetchMode(near, hasPosition = true, hasFix = true, hasHeading = false, sinceSeenMs = 1_000))
        assertEquals(
            NextFetch.BY_NAME,
            NextStreet.fetchMode(near, hasPosition = true, hasFix = true, hasHeading = false, sinceSeenMs = NextStreet.HEADING_WAIT_MS),
        )
        // Sem posição nenhuma: espera.
        assertEquals(NextFetch.WAIT, NextStreet.fetchMode(far, hasPosition = false, hasFix = false, hasHeading = false, sinceSeenMs = 60_000))
        // "Siga em frente" não tem foto; no teste dos Ajustes tem, e sem esperar.
        val straight = NavInstruction("Av. Ipiranga", 300, TurnSide.STRAIGHT)
        assertEquals(NextFetch.NONE, NextStreet.fetchMode(straight, hasPosition = true, hasFix = true, hasHeading = true, sinceSeenMs = 0))
        assertEquals(NextFetch.BY_NAME, NextStreet.fetchMode(near, hasPosition = true, hasFix = true, hasHeading = false, sinceSeenMs = 0, test = true))
    }

    @Test
    fun cameraIsTheCardOne() {
        val shot = NextStreet.plan(here, 0.0, NavInstruction("R. Leme", 100, TurnSide.RIGHT))!!
        // Foto de dentro da rua nova, a ~30 m da esquina.
        val inside = NextStreet.destination(shot.turnPoint, 90.0, 30.0)
        val street = NextStreet.camera(shot, inside, StreetFraming.STREET, 20, StreetZoom.X1)
        assertEquals(90.0, street.heading, 0.5)
        assertEquals(20, street.pitchDown)
        assertEquals(StreetZoom.X1.fov, street.fov)
        // Fachada: virada para o ponto pedido, reta, com o zoom do Card.
        val before = NextStreet.destination(shot.turnPoint, 180.0, 25.0)
        val facade = NextStreet.camera(shot, before, StreetFraming.FACADE, 20, StreetZoom.X2)
        assertEquals(StreetView.bearing(before, shot.lookFrom), facade.heading, 0.5)
        assertEquals(0, facade.pitchDown)
        assertEquals(StreetZoom.X2.fov, facade.fov)
        // Mista: o mesmo rumo, com a inclinação.
        assertEquals(25, NextStreet.camera(shot, before, StreetFraming.MIXED, 25, StreetZoom.X1).pitchDown)
    }

    @Test
    fun testReadsWithoutCopilot() {
        val saved = NavTurns.wanted to NavTurns.testUntil
        try {
            NavTurns.wanted = false
            NavTurns.testUntil = 0L
            assertFalse(NavTurns.reads(1_000L, copilotOn = true))
            NavTurns.wanted = true
            assertTrue(NavTurns.reads(1_000L, copilotOn = true))
            assertFalse(NavTurns.reads(1_000L, copilotOn = false))
            NavTurns.wanted = false
            NavTurns.testUntil = 1_000L + NavTurns.TEST_MS
            assertTrue(NavTurns.reads(1_000L, copilotOn = false))
            assertFalse(NavTurns.reads(1_000L + NavTurns.TEST_MS, copilotOn = false))
        } finally {
            NavTurns.wanted = saved.first
            NavTurns.testUntil = saved.second
        }
    }

    @Test
    fun testTimeLeft() {
        assertEquals("5:00", NavTurns.testLeft(0L, NavTurns.TEST_MS))
        assertEquals("0:05", NavTurns.testLeft(0L, 4_200L))
        assertNull(NavTurns.testLeft(10_000L, 10_000L))
        assertNull(NavTurns.testLeft(10_000L, 0L))
    }

    @Test
    fun tapCyclesTheFourSizes() {
        assertEquals(listOf(0.30, 0.45, 0.75, 1.00), NextStreetSize.entries.map { it.widthFraction })
        assertEquals(NextStreetSize.SMALL, NextStreetSize.TINY.next())
        assertEquals(NextStreetSize.MEDIUM, NextStreetSize.SMALL.next())
        assertEquals(NextStreetSize.LARGE, NextStreetSize.MEDIUM.next())
        assertEquals(NextStreetSize.TINY, NextStreetSize.LARGE.next())
        assertEquals("100%", NextStreetSize.LARGE.percent)
        assertEquals(NextStreetSize.SMALL, NextStreetSize.fromId(null))
        assertEquals(NextStreetSize.MEDIUM, NextStreetSize.fromId(NextStreetSize.MEDIUM.id))
        // Salvo pela versão de 3 tamanhos: vira o mais perto.
        assertEquals(NextStreetSize.TINY, NextStreetSize.fromId("p"))
        assertEquals(NextStreetSize.SMALL, NextStreetSize.fromId("m"))
        assertEquals(NextStreetSize.MEDIUM, NextStreetSize.fromId("g"))
    }
}
