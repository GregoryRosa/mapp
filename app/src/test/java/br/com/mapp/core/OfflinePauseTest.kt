package br.com.mapp.core

import br.com.mapp.core.model.Platform
import br.com.mapp.core.shift.OfflineMark
import br.com.mapp.core.shift.OfflinePause
import br.com.mapp.core.shift.OfflineStep
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftCodec
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePauseTest {

    private val min = 60_000L
    private val start = 1_000_000L
    /** Jornada rodando há 2 h, com 50 km. */
    private val running = Shift(startedAt = start, gpsKm = 50.0)
    private val offAt = start + 120 * min

    private fun markOf(shift: Shift = running) = OfflinePause.mark(shift, offAt)!!

    @Test fun marca_so_com_jornada_rodando() {
        assertEquals(OfflineMark(offAt, start), OfflinePause.mark(running, offAt))
        assertNull(OfflinePause.mark(running.pause(offAt - min), offAt))
        assertNull(OfflinePause.mark(null, offAt))
    }

    @Test fun espera_ate_o_prazo() {
        val mark = markOf()
        assertEquals(OfflineStep.Wait, OfflinePause.step(running, mark, 10, false, offAt + 9 * min))
    }

    @Test fun pausa_so_o_relogio_desde_que_ficou_offline_e_os_km_continuam() {
        val mark = markOf()
        // Rodou mais 6 km voltando para casa depois de ficar offline: continuam na jornada.
        val later = running.copy(gpsKm = 56.0)
        val step = OfflinePause.step(later, mark, 10, false, offAt + 11 * min)
        assertTrue(step is OfflineStep.Pause)
        val paused = (step as OfflineStep.Pause).shift
        assertTrue(paused.paused)
        assertTrue(paused.kmWhilePaused)
        assertTrue(paused.countsKm) // o GPS segue somando
        assertEquals(120 * min, paused.elapsedMs(offAt + 60 * min)) // tempo parado na hora do offline
        assertEquals(56.0, paused.gpsKm, 1e-9) // nenhum km volta
        assertEquals(59.0, paused.addKm(3.0).gpsKm, 1e-9) // e os km da pausa somam
        assertEquals(120 * min, paused.addKm(3.0).elapsedMs(offAt + 90 * min))
        assertEquals(start, paused.startedAt)
    }

    @Test fun custo_do_desgaste_sobe_na_pausa_do_relogio() {
        val paused = OfflinePause.pausedAt(running, markOf())
        val before = ShiftMath.summary(paused, costPerKm = 0.5, now = offAt + 20 * min)
        val after = ShiftMath.summary(paused.addKm(4.0), costPerKm = 0.5, now = offAt + 40 * min)
        assertEquals(25.0, before.cost, 1e-9)
        assertEquals(27.0, after.cost, 1e-9)
        assertEquals(before.hours, after.hours, 1e-9)
    }

    @Test fun retomar_pausar_a_mao_ou_encerrar_tira_a_pausa_do_relogio() {
        val paused = OfflinePause.pausedAt(running, markOf())
        val resumed = paused.resume(offAt + 30 * min)
        assertFalse(resumed.paused)
        assertFalse(resumed.kmWhilePaused)
        assertTrue(resumed.countsKm)
        // Pausa normal (⏸ ou copiloto parado): tempo e km param.
        val manual = running.pause(offAt)
        assertFalse(manual.kmWhilePaused)
        assertFalse(manual.countsKm)
        assertFalse(resumed.pause(offAt + 40 * min).countsKm)
    }

    @Test fun gravacao_guarda_a_pausa_do_relogio() {
        val paused = OfflinePause.pausedAt(running.copy(gpsKm = 52.5), markOf())
        assertEquals(paused, ShiftCodec.decode(ShiftCodec.encode(paused)))
        // Jornada comum é gravada como antes (10 campos, sem o novo) e lê sem a pausa do relógio.
        assertEquals(10, ShiftCodec.encode(running).lineSequence().first().split('\t').size)
        assertFalse(ShiftCodec.decode(ShiftCodec.encode(running.pause(offAt)))!!.kmWhilePaused)
    }

    @Test fun corrida_depois_de_ficar_offline_recomeca_o_prazo() {
        val mark = markOf()
        val trip = ShiftTrip(offAt + 3 * min, Platform.NINETY_NINE, null, 15.0, 1.0, 4.0, finished = true)
        val withTrip = running.copy(gpsKm = 55.0, trips = listOf(trip))
        val now = offAt + 20 * min
        val step = OfflinePause.step(withTrip, mark, 10, false, now)
        assertEquals(OfflineStep.Restart(OfflineMark(now, start)), step)
    }

    @Test fun corrida_aberta_recomeca_o_prazo() {
        val mark = markOf()
        val now = offAt + 30 * min
        assertEquals(
            OfflineStep.Restart(OfflineMark(now, start)),
            OfflinePause.step(running, mark, 10, rideOpen = true, now = now),
        )
    }

    @Test fun pausada_encerrada_outra_jornada_ou_desligado_apaga_a_marca() {
        val mark = markOf()
        val now = offAt + 20 * min
        assertEquals(OfflineStep.Drop, OfflinePause.step(running.pause(offAt + min), mark, 10, false, now))
        assertEquals(OfflineStep.Drop, OfflinePause.step(null, mark, 10, false, now))
        assertEquals(OfflineStep.Drop, OfflinePause.step(Shift(startedAt = offAt + min), mark, 10, false, now))
        assertEquals(OfflineStep.Drop, OfflinePause.step(running, mark, OfflinePause.OFF, false, now))
    }

    @Test fun retomada_a_mao_depois_de_offline_vale_a_decisao_do_motorista() {
        val mark = markOf()
        val resumed = running.pause(offAt + min).resume(offAt + 2 * min)
        assertEquals(OfflineStep.Drop, OfflinePause.step(resumed, mark, 10, false, offAt + 30 * min))
    }

    @Test fun volta_sozinha_so_a_jornada_que_pausou_por_offline() {
        val paused = running.pause(offAt)
        assertTrue(OfflinePause.resumeOnOnline(paused, start))
        assertFalse(OfflinePause.resumeOnOnline(paused, 0L))
        assertFalse(OfflinePause.resumeOnOnline(paused, start + 1))
        assertFalse(OfflinePause.resumeOnOnline(running, start))
        assertFalse(OfflinePause.resumeOnOnline(null, start))
    }

    @Test fun opcoes_e_valor_salvo_invalido() {
        assertEquals(OfflinePause.DEFAULT_MINUTES, OfflinePause.sanitize(7))
        assertEquals(30, OfflinePause.sanitize(30))
        assertEquals(OfflinePause.OFF, OfflinePause.sanitize(OfflinePause.OFF))
        assertEquals("Desligado", OfflinePause.label(0))
        assertEquals("15 min", OfflinePause.label(15))
    }
}
