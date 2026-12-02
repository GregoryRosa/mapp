package br.com.mapp.core

import br.com.mapp.core.model.Platform
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftCodec
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideGpsKmTest {
    private fun trip(price: Double = 20.0, finished: Boolean = false) =
        ShiftTrip(0, Platform.UBER, "UberX", price, 1.0, 5.0, finished = finished)

    private fun shift(vararg t: ShiftTrip) = Shift(startedAt = 0, activeMs = 0, resumedAt = 0, trips = t.toList())

    @Test fun kmFromAcceptGoToOpenRide() {
        val s = shift(trip()).addKm(1.2).markBoarded(Platform.UBER).addKm(4.0)
        val t = s.trips.single()
        assertEquals(1.2, t.gpsPickupKm, 1e-9)
        assertEquals(4.0, t.gpsTripKm, 1e-9)
        assertEquals(5.2, s.gpsKm, 1e-9)
    }

    @Test fun queuedRideOnlyCountsAfterCurrentFinishes() {
        val s = shift(trip(20.0), trip(30.0)).addKm(2.0)
        assertEquals(2.0, s.trips[0].gpsPickupKm, 1e-9)
        assertEquals(0.0, s.trips[1].gpsPickupKm, 1e-9)
        val s2 = s.finishPending(Platform.UBER).addKm(1.0)
        assertEquals(1.0, s2.trips[1].gpsPickupKm, 1e-9)
    }

    @Test fun noOpenRideKeepsOnlyShiftKm() {
        val s = shift(trip(finished = true)).addKm(3.0)
        assertEquals(0.0, s.trips[0].gpsPickupKm, 1e-9)
        assertEquals(3.0, s.gpsKm, 1e-9)
    }

    @Test fun summaryUsesMeasuredTripKmOverOffer() {
        val s = shift(trip()).addKm(1.0).markBoarded(Platform.UBER).addKm(6.5).finishPending(Platform.UBER)
        val sum = ShiftMath.summary(s, 0.5, 0)
        assertEquals(6.5, sum.kmWithTrip, 1e-9)
        assertEquals(6.5, sum.avgTripKm!!, 1e-9)
    }

    @Test fun withoutGpsFallsBackToOfferKm() {
        val s = shift(trip(finished = true))
        assertEquals(5.0, ShiftMath.summary(s, 0.5, 0).kmWithTrip, 1e-9)
    }

    @Test fun codecKeepsGpsKmAndOldRowsStillRead() {
        val s = shift(trip()).addKm(1.5).markBoarded().addKm(2.5)
        val back = ShiftCodec.decode(ShiftCodec.encode(s))!!.trips.single()
        assertEquals(1.5, back.gpsPickupKm, 1e-9)
        assertEquals(2.5, back.gpsTripKm, 1e-9)
        assertTrue(back.boarded)
        val plain = ShiftCodec.encode(shift(trip()))
        assertEquals(7, plain.lines().last().split("\t").size)
    }
}
