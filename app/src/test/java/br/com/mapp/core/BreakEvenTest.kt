package br.com.mapp.core

import br.com.mapp.core.model.Platform
import br.com.mapp.core.shift.BreakEven
import br.com.mapp.core.shift.KmAverages
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BreakEvenTest {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val today: LocalDate = LocalDate.of(2026, 12, 19)
    private val now = at(today, 20)

    private fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private fun trip(daysAgo: Long, pickup: Double?, ride: Double?, finished: Boolean = true, gpsRide: Double = 0.0) =
        ShiftTrip(at(today.minusDays(daysAgo), 10), Platform.UBER, "UberX", 15.0, pickup, ride, finished, gpsTripKm = gpsRide)

    @Test fun media_de_corridas_por_dia_rodado_e_km_por_corrida() {
        val shifts = listOf(
            Shift(startedAt = at(today.minusDays(2), 8), gpsKm = 150.0, trips = List(10) { trip(2, 2.0, 6.0) }),
            Shift(startedAt = at(today.minusDays(1), 8), gpsKm = 150.0, trips = List(5) { trip(1, 2.0, 6.0) } +
                trip(1, 2.0, 6.0, finished = false) + trip(1, 1.0, 5.0, gpsRide = 9.0)),
        )
        val avg = KmAverages.of(shifts, now, zone)!!
        assertEquals(8.0, avg.ridesPerDay!!, 1e-9) // 16 finalizadas ÷ 2 dias; a em andamento não conta
        // 15 corridas de 8 km e 1 de 1 + 9 (GPS no lugar do km da oferta).
        assertEquals((15 * 8.0 + 10.0) / 16, avg.kmPerRide!!, 1e-9)
    }

    @Test fun sem_corridas_ou_sem_km_fica_sem_media() {
        val semCorrida = KmAverages.of(listOf(Shift(startedAt = at(today, 8), gpsKm = 50.0)), now, zone)!!
        assertNull(semCorrida.ridesPerDay)
        assertNull(semCorrida.kmPerRide)
        val semKm = KmAverages.of(
            listOf(Shift(startedAt = at(today, 8), gpsKm = 50.0, trips = listOf(trip(0, null, 6.0)))), now, zone,
        )!!
        assertEquals(1.0, semKm.ridesPerDay!!, 1e-9)
        assertNull(semKm.kmPerRide)
    }

    @Test fun minimo_por_km_paga_desgaste_do_dia_e_fixo_do_dia() {
        // 180 km/dia a R$ 0,40 = R$ 72 de desgaste; R$ 3.000 de fixos ÷ 25 dias = R$ 120; 16 corridas de 8 km.
        val b = BreakEven.of(0.40, 180.0, 3000.0, 25.0, 16.0, 8.0)!!
        assertEquals(72.0, b.wearDay, 1e-9)
        assertEquals(120.0, b.fixedDay, 1e-9)
        assertEquals(192.0, b.dayCost, 1e-9)
        assertEquals(12.0, b.perRide, 1e-9)
        assertEquals(1.5, b.perKm, 1e-9)
    }

    @Test fun km_do_dia_nunca_menor_que_o_das_corridas_e_sem_historico_null() {
        // Base com 50 km/dia, mas as corridas somam 10 × 8 = 80 km: o desgaste usa 80.
        val b = BreakEven.of(0.50, 50.0, 0.0, 22.0, 10.0, 8.0)!!
        assertEquals(80.0, b.dayKm, 1e-9)
        assertEquals(0.0, b.fixedDay, 1e-9)
        assertEquals(0.5, b.perKm, 1e-9)
        assertNull(BreakEven.of(0.5, 100.0, 1000.0, 22.0, null, 8.0))
        assertNull(BreakEven.of(0.5, 100.0, 1000.0, 22.0, 10.0, 0.0))
    }
}
