package br.com.mapp.core

import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.OfferMetrics
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import br.com.mapp.core.repo.OfferRecord
import br.com.mapp.core.shift.ManualRide
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftTrip
import br.com.mapp.core.shift.StrandedRides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jornada não encerra com corrida aberta + corrida que ficou presa numa jornada encerrada (20/12/2026). */
class StrandedRideTest {
    private val h = 3_600_000L
    private val min = 60_000L

    private fun trip(at: Long, price: Double, finished: Boolean, platform: Platform = Platform.UBER, cat: String? = "UberX") =
        ShiftTrip(at, platform, cat, price, 1.0, 5.0, finished = finished)

    private fun ended(start: Long, vararg trips: ShiftTrip) =
        Shift(startedAt = start, resumedAt = null, trips = trips.toList(), endedAt = start + 5 * h, fixedShare = 0.2)

    private fun offer(price: Double, at: Long, accepted: Boolean? = true, platform: Platform = Platform.UBER, id: Long = 1) =
        OfferRecord(
            id = id,
            evaluated = EvaluatedOffer(
                raw = RawOffer(platform, price, tripKm = 5.0, capturedAt = at),
                metrics = OfferMetrics(6.0, 15, null, null, null, null),
                signal = Signal.GREEN,
                reasons = emptyList(),
            ),
            accepted = accepted,
        )

    @Test fun encerrar_com_corrida_aberta_e_recusado() {
        val open = trip(2 * h, 23.4, finished = false)
        val s = ManualRide.state(Shift(startedAt = 0, trips = listOf(trip(1 * h, 10.0, true), open)), trackedOpen = 1)
        val msg = ManualRide.endBlocked(s)!!
        assertTrue(msg, msg.contains("UberX · R$ 23,40"))
        assertTrue(msg, msg.contains("não foi encerrada"))
    }

    @Test fun encerrar_com_corrida_so_no_acompanhamento_tambem_e_recusado() {
        val s = ManualRide.state(Shift(startedAt = 0), trackedOpen = 2)
        assertTrue(ManualRide.endBlocked(s)!!.contains("2 corridas em andamento"))
    }

    @Test fun sem_corrida_aberta_encerra() {
        assertNull(ManualRide.endBlocked(ManualRide.state(Shift(startedAt = 0, trips = listOf(trip(h, 10.0, true))), 0)))
        assertNull(ManualRide.endBlocked(ManualRide.state(null, 0)))
    }

    @Test fun acha_a_corrida_presa_nas_jornadas_encerradas() {
        val old = ended(0, trip(1 * h, 12.0, true), trip(2 * h, 15.0, false))
        val newer = ended(24 * h, trip(25 * h, 20.0, true), trip(26 * h, 18.5, false))
        val clean = ended(48 * h, trip(49 * h, 9.0, true))
        val found = StrandedRides.of(listOf(clean, newer, old))
        assertEquals(listOf(26 * h, 2 * h), found.map { it.trip.atMillis })
        assertEquals(24 * h, found[0].shiftStartedAt)
        assertEquals("UberX · R$ 18,50", found[0].label)
    }

    @Test fun finalizada_entra_no_ganho_so_daquela_jornada() {
        val a = ended(0, trip(1 * h, 12.0, true), trip(2 * h, 15.0, false))
        val b = ended(24 * h, trip(25 * h, 20.0, true))
        val ride = StrandedRides.of(listOf(b, a)).single()
        val after = StrandedRides.close(listOf(b, a), ride, finished = true)
        assertEquals(b, after[0])
        assertEquals(27.0, after[1].finishedGross, 1e-9)
        assertTrue(after[1].trips.all { it.finished })
        assertTrue(StrandedRides.of(after).isEmpty())
        // A % dos fixos gravada na jornada continua: o fixo dela passa a contar a corrida finalizada.
        assertEquals(0.2, after[1].fixedShare!!, 1e-9)
    }

    @Test fun nao_aconteceu_sai_da_jornada() {
        val a = ended(0, trip(1 * h, 12.0, true), trip(2 * h, 15.0, false))
        val ride = StrandedRides.of(listOf(a)).single()
        val after = StrandedRides.close(listOf(a), ride, finished = false)
        assertEquals(1, after[0].trips.size)
        assertEquals(12.0, after[0].finishedGross, 1e-9)
        assertTrue(StrandedRides.of(after).isEmpty())
    }

    @Test fun fecha_so_a_corrida_certa_com_duas_abertas() {
        val a = ended(0, trip(1 * h, 15.0, false), trip(2 * h, 15.0, false, Platform.NINETY_NINE))
        val uber = StrandedRides.of(listOf(a)).first { it.trip.platform == Platform.UBER }
        val after = StrandedRides.close(listOf(a), uber, finished = true)
        assertTrue(after[0].trips.first { it.platform == Platform.UBER }.finished)
        assertTrue(!after[0].trips.first { it.platform == Platform.NINETY_NINE }.finished)
    }

    @Test fun acha_a_oferta_aceita_da_corrida() {
        val ride = StrandedRides.of(listOf(ended(0, trip(2 * h, 15.0, false)))).single()
        val offers = listOf(
            offer(15.0, 2 * h - 50 * min, id = 1),
            offer(15.0, 2 * h - 3 * min, id = 2), // a mais perto
            offer(15.0, 2 * h - 2 * min, accepted = false, id = 3), // recusada não conta
            offer(16.0, 2 * h - 1 * min, id = 4), // outro valor
            offer(15.0, 2 * h - 90 * min, id = 5), // fora da janela
        )
        assertEquals(2L, StrandedRides.offerFor(ride, offers)?.id)
        assertNull(StrandedRides.offerFor(ride, offers.filter { it.id >= 3 }))
    }
}
