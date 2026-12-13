package br.com.mapp.core

import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.zone.WorkCheck
import br.com.mapp.core.zone.WorkHours
import br.com.mapp.core.zone.WorkReason
import br.com.mapp.core.zone.WorkZone
import br.com.mapp.core.zone.WorkZoneCodec
import br.com.mapp.core.zone.WorkZones
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zonas de atuação: o Card só fica verde com o destino dentro de uma zona ligada, no horário dela. */
class WorkZoneTest {

    private val tz = ZoneId.of("America/Sao_Paulo")
    private val cost = VehicleCostConfig(fuelPricePerUnit = 6.0, kmPerUnit = 12.0, maintenance = 0.1, depreciation = 0.1)
    private val profile = FilterProfile(minPerKm = 1.5, goodPerKm = 2.0, minPerHour = 30.0, goodPerHour = 45.0)
    private val square = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 1.0), GeoPoint(1.0, 1.0), GeoPoint(1.0, 0.0))
    private val inside = GeoPoint(0.5, 0.5)
    private val outside = GeoPoint(2.0, 2.0)

    private fun at(hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(2026, 12, 13, hour, minute, 0, 0, tz).toInstant().toEpochMilli()

    /** Corrida boa (R$ 2/km, R$ 60/h): verde pelo perfil. 5 min de busca + 15 de viagem. */
    private fun goodOffer(capturedAt: Long, dropoff: GeoPoint?) = OfferEvaluator.evaluate(
        RawOffer(Platform.UBER, 30.0, tripKm = 12.0, tripMin = 15, pickupKm = 3.0, pickupMin = 5, capturedAt = capturedAt),
        profile,
        cost,
        dropoff = dropoff,
    )

    private val centro = WorkZone(1, "Centro", square, hours = WorkHours(6 * 60, 22 * 60))

    @Test fun faixa_de_horario_entra_no_inicio_e_sai_no_fim() {
        val h = WorkHours(6 * 60, 22 * 60)
        assertTrue(h.contains(6 * 60))
        assertTrue(h.contains(21 * 60 + 59))
        assertFalse(h.contains(22 * 60))
        assertFalse(h.contains(5 * 60 + 59))
        assertEquals("06:00–22:00", h.label)
    }

    @Test fun faixa_que_vira_a_meia_noite() {
        val noite = WorkHours(18 * 60, 2 * 60)
        assertTrue(noite.contains(23 * 60))
        assertTrue(noite.contains(60))
        assertFalse(noite.contains(2 * 60))
        assertFalse(noite.contains(12 * 60))
        assertTrue(WorkHours(0, 0).contains(15 * 60))
    }

    @Test fun sem_zona_ligada_o_semaforo_nao_muda() {
        val offer = goodOffer(at(10), outside)
        assertSame(offer, WorkZones.apply(offer, emptyList(), tz))
        assertSame(offer, WorkZones.apply(offer, listOf(centro.copy(enabled = false)), tz))
        assertEquals(WorkCheck.Off, WorkZones.check(listOf(centro.copy(enabled = false)), offer, tz))
    }

    @Test fun destino_dentro_no_horario_continua_verde() {
        val result = WorkZones.apply(goodOffer(at(10), inside), listOf(centro), tz)
        assertEquals(Signal.GREEN, result.signal)
        assertEquals(WorkReason.INSIDE, WorkZones.kindOf(result.reasons.last()))
        assertEquals("Destino na zona de atuação Centro", result.reasons.last())
    }

    @Test fun destino_fora_da_zona_fica_vermelho() {
        val result = WorkZones.apply(goodOffer(at(10), outside), listOf(centro), tz)
        assertEquals(Signal.RED, result.signal)
        assertEquals(WorkZones.OUTSIDE, result.reasons.first())
        assertEquals(WorkReason.BAD, WorkZones.kindOf(result.reasons.first()))
    }

    @Test fun depois_das_22h_fica_vermelho_mesmo_dentro_da_zona() {
        // Oferta às 21:50 com 20 min (busca + viagem): chega 22:10, fora do horário.
        val result = WorkZones.apply(goodOffer(at(21, 50), inside), listOf(centro), tz)
        assertEquals(Signal.RED, result.signal)
        assertEquals("Chega ~22:10: fora do horário da zona de atuação Centro (06:00–22:00)", result.reasons.first())
        assertEquals(WorkReason.BAD, WorkZones.kindOf(result.reasons.first()))
        // Às 21:30 chega 21:50: ainda vale.
        assertEquals(Signal.GREEN, WorkZones.apply(goodOffer(at(21, 30), inside), listOf(centro), tz).signal)
    }

    @Test fun chegada_soma_busca_e_viagem() {
        val raw = RawOffer(Platform.UBER, 30.0, tripKm = 12.0, tripMin = 15, pickupKm = 3.0, pickupMin = 5, capturedAt = at(9))
        assertEquals(at(9, 20), WorkZones.arrivalAt(raw))
        assertEquals(at(9), WorkZones.arrivalAt(RawOffer(Platform.UBER, 30.0, capturedAt = at(9))))
    }

    @Test fun destino_nao_localizado_nao_fica_verde() {
        val result = WorkZones.apply(goodOffer(at(10), null), listOf(centro), tz)
        assertEquals(Signal.YELLOW, result.signal)
        assertEquals(WorkReason.PENDING, WorkZones.kindOf(result.reasons.last()))
    }

    @Test fun dentro_mas_ruim_pelo_perfil_continua_como_estava() {
        val ruim = OfferEvaluator.evaluate(
            RawOffer(Platform.UBER, 10.0, tripKm = 12.0, tripMin = 15, pickupKm = 3.0, pickupMin = 5, capturedAt = at(10)),
            profile,
            cost,
            dropoff = inside,
        )
        assertEquals(Signal.RED, ruim.signal)
        assertEquals(Signal.RED, WorkZones.apply(ruim, listOf(centro), tz).signal)
    }

    @Test fun vale_qualquer_zona_que_esteja_no_horario() {
        val noite = WorkZone(2, "Centro à noite", square, hours = WorkHours(22 * 60, 2 * 60))
        val check = WorkZones.check(listOf(centro, noite), inside, at(23), tz)
        assertTrue(check is WorkCheck.Inside && check.zone.id == 2L)
        val semHorario = WorkZone(3, "Bairro", square)
        assertTrue(WorkZones.check(listOf(semHorario), inside, at(3), tz) is WorkCheck.Inside)
    }

    @Test fun zona_desligada_nao_conta() {
        val bairro = WorkZone(4, "Bairro", listOf(GeoPoint(3.0, 3.0), GeoPoint(3.0, 4.0), GeoPoint(4.0, 4.0)), enabled = false)
        assertEquals(WorkCheck.Outside, WorkZones.check(listOf(centro, bairro), GeoPoint(3.6, 3.5), at(10), tz))
    }

    @Test fun voz_so_quando_o_destino_muda_a_cor() {
        assertEquals("Vermelho. Destino fora da zona de atuação", WorkZones.spoken(WorkCheck.Outside, Signal.RED))
        assertEquals("Verde. Destino na zona Centro", WorkZones.spoken(WorkCheck.Inside(centro), Signal.GREEN))
        assertNull(WorkZones.spoken(WorkCheck.Inside(centro), Signal.YELLOW))
        assertNull(WorkZones.spoken(WorkCheck.Unknown, Signal.YELLOW))
    }

    @Test fun motivos_comuns_nao_sao_de_zona_de_atuacao() {
        assertNull(WorkZones.kindOf("R$/km abaixo de 1,50"))
        assertNull(WorkZones.kindOf("Destino em zona perigosa: Favela"))
    }

    @Test fun codec_ida_e_volta() {
        val zones = listOf(
            centro,
            WorkZone(5, "Sem\thorário\nnenhum", square, hours = null, enabled = false),
        )
        val back = WorkZoneCodec.decode(WorkZoneCodec.encode(zones))
        assertEquals(2, back.size)
        assertEquals(centro, back[0])
        assertEquals("Sem horário nenhum", back[1].name)
        assertNull(back[1].hours)
        assertFalse(back[1].enabled)
        assertEquals(square, back[1].polygon)
        assertTrue(WorkZoneCodec.decode("lixo\nv1\tx").isEmpty())
        assertTrue(WorkZoneCodec.decode(null).isEmpty())
    }

    @Test fun editar_e_apagar() {
        val list = WorkZones.upsert(emptyList(), centro)
        val renamed = WorkZones.upsert(list, centro.copy(name = "Centro novo"))
        assertEquals(1, renamed.size)
        assertEquals("Centro novo", renamed[0].name)
        assertTrue(WorkZones.remove(renamed, centro.id).isEmpty())
    }
}
