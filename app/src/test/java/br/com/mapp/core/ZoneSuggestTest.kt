package br.com.mapp.core

import br.com.mapp.core.heat.HeatGrid
import br.com.mapp.core.heat.HeatHours
import br.com.mapp.core.heat.HeatPlane
import br.com.mapp.core.heat.HeatPoint
import br.com.mapp.core.heat.MyPlace
import br.com.mapp.core.heat.MyPlaces
import br.com.mapp.core.heat.PlaceKind
import br.com.mapp.core.heat.SuggestResult
import br.com.mapp.core.heat.ZoneAsk
import br.com.mapp.core.heat.ZoneInfo
import br.com.mapp.core.heat.ZoneSuggest
import br.com.mapp.core.geo.Geo
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Zone
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.pin.ZonePin
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavHold
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Ir para lá?": zona quente mais próxima que vale a pena, toque no hexágono e quando perguntar. */
class ZoneSuggestTest {

    private val tz = ZoneId.of("America/Sao_Paulo")
    private val now = ZonedDateTime.of(2026, 12, 8, 18, 0, 0, 0, tz).toInstant().toEpochMilli()
    private val hot = GeoPoint(-23.5505, -46.6333)

    /** ~[km] ao norte de [from]. */
    private fun north(from: GeoPoint, km: Double) = GeoPoint(from.lat + km / 111.32, from.lon)

    private fun at(daysAgo: Int, hour: Int, minute: Int = 10): Long =
        ZonedDateTime.of(2026, 12, 8, hour, minute, 0, 0, tz).minusDays(daysAgo.toLong()).toInstant().toEpochMilli()

    private fun cluster(center: GeoPoint, n: Int, hour: Int = 18, perKm: Double = 2.2): List<HeatPoint> =
        (0 until n).map { i ->
            val dLat = ((i % 3) - 1) * 0.0004
            val dLon = ((i / 3 % 3) - 1) * 0.0004
            HeatPoint(
                point = GeoPoint(center.lat + dLat, center.lon + dLon),
                price = 18.0,
                perKm = perKm,
                perHour = 42.0,
                profit = 9.0,
                category = "UberX",
                atMillis = at(1 + i % 20, hour),
                accepted = i % 4 == 0,
            )
        }

    @Test
    fun suggestsNearestHotZone() {
        val far = north(hot, 6.0)
        val points = cluster(hot, 30) + cluster(far, 30)
        val here = north(hot, 2.0)
        val result = ZoneSuggest.suggest(points, here, now, tz)
        assertTrue(result is SuggestResult.Go)
        val s = (result as SuggestResult.Go).suggestion
        // A mais perto é a de cima do motorista (~4 km) ou a de baixo (~2 km): a de baixo.
        assertTrue("distância ${s.distanceKm}", s.distanceKm in 1.5..2.6)
        assertTrue(Geo.haversineKm(s.info.target, hot) < 0.6)
        assertEquals(HeatHours(17, 20), s.info.hours)
        assertTrue(s.info.calls >= ZoneSuggest.MIN_CALLS)
        assertEquals("UberX", s.info.topCategory)
    }

    @Test
    fun alreadyInsideHotZoneSuggestsNothing() {
        val points = cluster(hot, 30)
        assertEquals(SuggestResult.AlreadyThere, ZoneSuggest.suggest(points, hot, now, tz))
    }

    @Test
    fun tooFarIsNothing() {
        val points = cluster(hot, 30)
        assertEquals(SuggestResult.None, ZoneSuggest.suggest(points, north(hot, 12.0), now, tz))
    }

    @Test
    fun noHistoryIsNothing() {
        assertEquals(SuggestResult.None, ZoneSuggest.suggest(emptyList(), hot, now, tz))
    }

    @Test
    fun dangerZoneIsSkipped() {
        val near = hot
        val other = north(hot, 5.0)
        val points = cluster(near, 30) + cluster(other, 30)
        val here = north(hot, 1.5)
        val box = listOf(
            GeoPoint(hot.lat - 0.01, hot.lon - 0.01),
            GeoPoint(hot.lat - 0.01, hot.lon + 0.01),
            GeoPoint(hot.lat + 0.01, hot.lon + 0.01),
            GeoPoint(hot.lat + 0.01, hot.lon - 0.01),
        )
        val result = ZoneSuggest.suggest(points, here, now, tz, avoid = listOf(box))
        assertTrue(result is SuggestResult.Go)
        val target = (result as SuggestResult.Go).suggestion.info.target
        assertTrue(Geo.haversineKm(target, other) < 0.6)
    }

    @Test
    fun thisHourComesFirstThenTheWholeDay() {
        // Às 18h as chamadas são em "hot"; de manhã, em outro lugar mais perto.
        val morning = north(hot, 2.5)
        val points = cluster(hot, 30, hour = 18) + cluster(morning, 30, hour = 8)
        val here = north(hot, 1.6)
        val evening = ZoneSuggest.suggest(points, here, now, tz) as SuggestResult.Go
        assertTrue(Geo.haversineKm(evening.suggestion.info.target, hot) < 0.6)
        // Às 3h da manhã ninguém chamou: vale o dia todo, e a mais perto é a da manhã.
        val night = ZonedDateTime.of(2026, 12, 8, 3, 0, 0, 0, tz).toInstant().toEpochMilli()
        val all = ZoneSuggest.suggest(points, here, night, tz) as SuggestResult.Go
        assertNull(all.suggestion.info.hours)
        assertTrue(Geo.haversineKm(all.suggestion.info.target, morning) < 0.6)
    }

    @Test
    fun oldOffersDoNotCount() {
        val points = cluster(hot, 30).map { it.copy(atMillis = at(45, 18)) }
        assertEquals(SuggestResult.None, ZoneSuggest.suggest(points, north(hot, 2.0), now, tz))
    }

    @Test
    fun hoursAroundWrapsMidnight() {
        val late = ZonedDateTime.of(2026, 12, 8, 23, 30, 0, 0, tz).toInstant().toEpochMilli()
        assertEquals(HeatHours(22, 1), ZoneSuggest.hoursAround(late, tz))
        val early = ZonedDateTime.of(2026, 12, 8, 0, 5, 0, 0, tz).toInstant().toEpochMilli()
        assertEquals(HeatHours(23, 2), ZoneSuggest.hoursAround(early, tz))
    }

    @Test
    fun cellUnderTap() {
        val points = cluster(hot, 30)
        val map = HeatGrid.build(points, 14.0)
        val cell = ZoneSuggest.cellAt(map, hot)
        assertNotNull(cell)
        assertTrue(Geo.haversineKm(cell!!.center, hot) < map.sizeMeters / 1000.0 + 0.05)
        assertNull(ZoneSuggest.cellAt(map, north(hot, 20.0)))
        assertNull(ZoneSuggest.cellAt(HeatGrid.build(emptyList(), 14.0), hot))
        // A grade é sempre ancorada no mesmo plano: o tocado é o do mapa.
        assertEquals(HeatPlane.of(points.map { it.point }).lat0, map.plane.lat0, 1e-9)
    }

    @Test
    fun linesInPortuguese() {
        val info = ZoneInfo(
            target = hot,
            calls = 12,
            accepted = 3,
            perKm = 2.1,
            perHour = 38.0,
            price = 17.5,
            profit = 8.25,
            topCategory = "Comfort",
            hours = HeatHours(17, 20),
        )
        val lines = ZoneSuggest.lines(info, 2.43)
        assertEquals("📍 2,4 km daqui · 12 chamadas das 17h–20h, últimos 30 dias", lines[0])
        assertEquals("R$ 2,10/km · R$ 38,00/h · valor médio R$ 17,50", lines[1])
        assertEquals("lucro médio R$ 8,25 · mais vista: Comfort · 3 aceitas", lines[2])
        val noPlace = ZoneSuggest.lines(info.copy(calls = 1, hours = null, perKm = null, perHour = null, price = null), null)
        assertEquals("1 chamada no dia todo, últimos 30 dias", noPlace[0])
        assertEquals(2, noPlace.size)
    }

    @Test
    fun routeOpensInTheChosenApp() {
        val request = NavHold.routeTo(-23.5505, -46.6333)
        assertEquals("waze://?ll=-23.550500,-46.633300&navigate=yes", NavHold.target(request, NavApp.WAZE))
        assertEquals("google.navigation:q=-23.550500,-46.633300&mode=d", NavHold.target(request, NavApp.GOOGLE_MAPS))
        assertTrue(NavHold.mapsWebUrl(request).contains("destination=-23.550500,-46.633300"))
    }

    @Test
    fun distanceText() {
        assertEquals("800 m", ZoneSuggest.distance(0.82))
        assertEquals("50 m", ZoneSuggest.distance(0.01))
        assertEquals("1,0 km", ZoneSuggest.distance(1.0))
    }

    @Test
    fun idleRule() {
        val ten = 10 * 60_000L
        assertTrue(ZoneAsk.idleDue(10, online = true, rideOpen = false, idleSince = now - ten, now = now))
        assertFalse(ZoneAsk.idleDue(10, online = true, rideOpen = false, idleSince = now - ten + 1, now = now))
        assertFalse(ZoneAsk.idleDue(10, online = false, rideOpen = false, idleSince = now - ten, now = now))
        assertFalse(ZoneAsk.idleDue(10, online = true, rideOpen = true, idleSince = now - ten, now = now))
        assertFalse(ZoneAsk.idleDue(ZoneAsk.OFF, online = true, rideOpen = false, idleSince = now - ten, now = now))
        assertFalse(ZoneAsk.idleDue(10, online = true, rideOpen = false, idleSince = 0L, now = now))
        assertEquals(ZoneAsk.DEFAULT_MINUTES, ZoneAsk.sanitize(7))
        assertEquals(15, ZoneAsk.sanitize(15))
        assertEquals("Desligado", ZoneAsk.label(0))
    }

    @Test
    fun afterRideRule() {
        assertTrue(ZoneAsk.afterRide(on = true, ridesOpen = 0, offerOnScreen = false))
        assertFalse(ZoneAsk.afterRide(on = true, ridesOpen = 1, offerOnScreen = false))
        assertFalse(ZoneAsk.afterRide(on = true, ridesOpen = 0, offerOnScreen = true))
        assertFalse(ZoneAsk.afterRide(on = false, ridesOpen = 0, offerOnScreen = false))
    }

    // ---- Minhas zonas e pins de alta demanda (pedido do dono, 09/12/2026) ----

    /** Quadrado de ~[sideKm] centrado em [c]. */
    private fun square(c: GeoPoint, sideKm: Double = 0.6): List<GeoPoint> {
        val d = sideKm / 2 / 111.32
        val e = d / kotlin.math.cos(Math.toRadians(c.lat))
        return listOf(
            GeoPoint(c.lat - d, c.lon - e),
            GeoPoint(c.lat - d, c.lon + e),
            GeoPoint(c.lat + d, c.lon + e),
            GeoPoint(c.lat + d, c.lon - e),
        )
    }

    private fun pin(p: GeoPoint) = MyPlace(PlaceKind.MY_PIN, p)

    @Test
    fun myPinCloserThanHeatZoneWins() {
        val points = cluster(hot, 30)
        val here = north(hot, 3.0)
        val myPin = north(hot, 4.2)
        val result = ZoneSuggest.suggest(points, here, now, tz, mine = listOf(pin(myPin))) as SuggestResult.Go
        assertEquals(PlaceKind.MY_PIN, result.suggestion.info.kind)
        assertTrue("distância ${result.suggestion.distanceKm}", result.suggestion.distanceKm in 1.0..1.4)
        assertEquals(myPin, result.suggestion.info.target)
        assertNull(result.suggestion.zone)
    }

    @Test
    fun heatZoneCloserThanMyPinWins() {
        val points = cluster(hot, 30)
        val here = north(hot, 2.0)
        val result = ZoneSuggest.suggest(points, here, now, tz, mine = listOf(pin(north(hot, 5.5)))) as SuggestResult.Go
        assertEquals(PlaceKind.HEAT, result.suggestion.info.kind)
        assertTrue(Geo.haversineKm(result.suggestion.info.target, hot) < 0.6)
    }

    @Test
    fun myZoneWorksWithoutHistory() {
        val c = north(hot, 3.0)
        val mine = MyPlaces.of(listOf(Zone(name = "Shopping", type = ZoneType.HIGH_DEMAND, polygon = square(c))), emptyList())
        val result = ZoneSuggest.suggest(emptyList(), hot, now, tz, mine = mine) as SuggestResult.Go
        val info = result.suggestion.info
        assertEquals(PlaceKind.MY_ZONE, info.kind)
        assertEquals("Shopping", info.placeName)
        assertEquals(0, info.calls)
        assertTrue(Geo.haversineKm(info.target, c) < 0.05)
        val lines = ZoneSuggest.lines(info, result.suggestion.distanceKm)
        assertEquals("⭐ Sua zona de alta demanda", lines[0])
        assertEquals("📍 3,0 km daqui · sem ofertas registradas ali ainda", lines[1])
        assertEquals(2, lines.size)
    }

    @Test
    fun insideMyZoneOrAtMyPinIsAlreadyThere() {
        val points = cluster(north(hot, 3.0), 30)
        val zone = MyPlaces.of(listOf(Zone(name = "", type = ZoneType.HIGH_DEMAND, polygon = square(hot, 1.2))), emptyList())
        assertEquals(SuggestResult.AlreadyThere, ZoneSuggest.suggest(points, north(hot, 0.4), now, tz, mine = zone))
        assertEquals(SuggestResult.AlreadyThere, ZoneSuggest.suggest(points, hot, now, tz, mine = listOf(pin(north(hot, 0.3)))))
    }

    @Test
    fun myPlaceTooFarOrInDangerIsSkipped() {
        val far = pin(north(hot, 9.0))
        assertEquals(SuggestResult.None, ZoneSuggest.suggest(emptyList(), hot, now, tz, mine = listOf(far)))
        val near = north(hot, 2.0)
        assertEquals(
            SuggestResult.None,
            ZoneSuggest.suggest(emptyList(), hot, now, tz, avoid = listOf(square(near)), mine = listOf(pin(near))),
        )
    }

    @Test
    fun onlyHighDemandZonesAndPinsCount() {
        val zones = listOf(
            Zone(name = "Perigo", type = ZoneType.DANGER, polygon = square(hot)),
            Zone(name = "Posto", type = ZoneType.CUSTOM, polygon = square(hot)),
            Zone(name = "Centro", type = ZoneType.HIGH_DEMAND, polygon = square(hot)),
            Zone(name = "Torta", type = ZoneType.HIGH_DEMAND, polygon = listOf(hot, hot)),
        )
        val pins = listOf(
            ZonePin(1, ZoneType.DANGER, hot),
            ZonePin(2, ZoneType.HIGH_DEMAND, north(hot, 1.0)),
            ZonePin(3, ZoneType.CUSTOM, hot),
        )
        val mine = MyPlaces.of(zones, pins)
        assertEquals(listOf(PlaceKind.MY_ZONE, PlaceKind.MY_PIN), mine.map { it.kind })
        assertEquals("Centro", mine[0].name)
        assertEquals(north(hot, 1.0), mine[1].target)
    }

    @Test
    fun zoneCenterStaysInside() {
        val c = MyPlaces.center(square(hot))
        assertTrue(Geo.haversineKm(c, hot) < 0.01)
        // Zona em "U": o centroide cai no vão, a rota vai para a borda.
        val d = 0.005
        val u = listOf(
            GeoPoint(hot.lat, hot.lon), GeoPoint(hot.lat, hot.lon + 3 * d),
            GeoPoint(hot.lat + 3 * d, hot.lon + 3 * d), GeoPoint(hot.lat + 3 * d, hot.lon + 2 * d),
            GeoPoint(hot.lat + d, hot.lon + 2 * d), GeoPoint(hot.lat + d, hot.lon + d),
            GeoPoint(hot.lat + 3 * d, hot.lon + d), GeoPoint(hot.lat + 3 * d, hot.lon),
        )
        val uc = MyPlaces.center(u)
        assertTrue(u.contains(uc) || Geo.contains(u, uc))
    }

    @Test
    fun myPinShowsTheCallsAroundIt() {
        val myPin = north(hot, 0.1)
        val info = ZoneSuggest.placeInfo(cluster(hot, 12) + cluster(north(hot, 3.0), 10), pin(myPin), now, tz)
        assertEquals(12, info.calls)
        assertEquals(3, info.accepted)
        assertEquals(HeatHours(17, 20), info.hours)
        assertEquals("UberX", info.topCategory)
        assertEquals(2.2, info.perKm!!, 1e-9)
        val lines = ZoneSuggest.lines(info, 1.0)
        assertEquals("⭐ Seu pin de alta demanda", lines[0])
        assertEquals("📍 1,0 km daqui · 12 chamadas das 17h–20h, últimos 30 dias", lines[1])
    }
}
