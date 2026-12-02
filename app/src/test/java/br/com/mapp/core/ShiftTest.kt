package br.com.mapp.core

import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Platform
import br.com.mapp.core.shift.Fix
import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.OfferMetrics
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.Signal
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.repo.OfferRecord
import br.com.mapp.core.model.TripStage
import br.com.mapp.core.shift.AutoShift
import br.com.mapp.core.shift.AutoShiftAction
import br.com.mapp.core.shift.Odometer
import br.com.mapp.core.shift.RideStartCue
import br.com.mapp.core.shift.PeriodMath
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftCodec
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.shift.ShiftSummary
import br.com.mapp.core.shift.ShiftTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ShiftTest {
    private val eps = 1e-6
    private val h = 3_600_000L

    private fun trip(cat: String?, price: Double, pickup: Double?, km: Double?) =
        ShiftTrip(0, Platform.UBER, cat, price, pickup, km)

    @Test fun finalizar_e_cancelar_pelo_app_da_tela() {
        val uber = ShiftTrip(1 * h, Platform.UBER, null, 10.0, 1.0, 3.0, finished = false)
        val n99 = ShiftTrip(2 * h, Platform.NINETY_NINE, null, 12.0, 1.0, 4.0, finished = false)
        val s = Shift(startedAt = 0, trips = listOf(uber, n99))
        // Fim lido na 99: fecha a da 99, mesmo a da Uber sendo mais antiga.
        assertEquals(listOf(false, true), s.finishPending(Platform.NINETY_NINE).trips.map { it.finished })
        assertEquals(listOf(true, false), s.finishPending().trips.map { it.finished })
        // Cancelada na Uber: sai a da Uber, mesmo a da 99 sendo mais recente.
        assertEquals(listOf(Platform.NINETY_NINE), s.cancelPending(Platform.UBER).trips.map { it.platform })
        assertEquals(uber, s.nextToFinish(Platform.UBER))
        assertNull(s.pendingTrip(Platform.INDRIVE))
    }

    @Test fun marcacao_manual_coloca_e_tira_a_corrida_sem_duplicar() {
        val offerAt = 10 * h
        val auto = ShiftTrip(offerAt + 40_000, Platform.UBER, "UberX", 14.06, 1.0, 2.9) // contada sozinha
        val s = Shift(startedAt = 8 * h, trips = listOf(auto))
        val manual = ShiftTrip(offerAt, Platform.UBER, null, 14.06, 1.0, 2.9)
        assertEquals(s, s.withTrip(manual, offerAt, present = true)) // já estava: não duplica
        val other = ShiftTrip(11 * h, Platform.UBER, null, 7.69, 0.5, 1.4)
        val added = s.withTrip(other, 11 * h, present = true)
        assertEquals(2, added.trips.size)
        assertEquals(7.69, added.trips.last().price, eps)
        val removed = added.withTrip(manual, offerAt, present = false)
        assertEquals(listOf(other), removed.trips)
        // Mesmo valor, mas muito depois: é outra corrida.
        assertEquals(-1, s.tripIndexFor(Platform.UBER, 14.06, offerAt + 2 * h))
    }

    @Test fun corrida_da_fila_contada_depois_de_20_min_e_achada_em_ofertas() {
        val offerAt = 10 * h
        // Aceita durante outra viagem, contada só 35 min depois (quando o passageiro novo apareceu).
        val fila = ShiftTrip(offerAt + 35 * 60_000, Platform.UBER, "Comfort", 31.40, 2.0, 9.0)
        val s = Shift(startedAt = 8 * h, trips = listOf(fila))
        val marcada = ShiftTrip(offerAt, Platform.UBER, null, 31.40, 2.0, 9.0)
        assertEquals(0, s.tripIndexFor(Platform.UBER, 31.40, offerAt))
        assertEquals(s, s.withTrip(marcada, offerAt, present = true)) // marcar não põe outra
        assertTrue(s.withTrip(marcada, offerAt, present = false).trips.isEmpty()) // desmarcar tira
        // Oferta de 1 h antes: a corrida passa de 60 min dela, é outra.
        assertEquals(-1, s.tripIndexFor(Platform.UBER, 31.40, offerAt - 62 * 60_000))
    }

    @Test fun corrida_em_dobro_desmarcar_tira_a_copia_mais_perto() {
        val offerAt = 10 * h
        val contada = ShiftTrip(offerAt + 30_000, Platform.UBER, null, 31.40, 2.0, 9.0)
        val deVolta = ShiftTrip(offerAt + 4 * 60_000, Platform.UBER, null, 31.40, 2.0, 9.0)
        val s = Shift(startedAt = 8 * h, trips = listOf(contada, deVolta))
        assertEquals(0, s.tripIndexFor(Platform.UBER, 31.40, offerAt))
        val marcada = ShiftTrip(offerAt, Platform.UBER, null, 31.40, 2.0, 9.0)
        // Desmarcar e marcar de novo em Ofertas acerta o dia: sobra uma só.
        val certa = s.withTrip(marcada, offerAt, present = false).withTrip(marcada, offerAt, present = true)
        assertEquals(listOf(deVolta), certa.trips)
    }

    @Test fun corrida_ja_na_jornada_nao_soma_de_novo() {
        val offerAt = 10 * h
        val now = offerAt + 5 * 60_000
        // Voltou pelo +1 (contada depois da oferta) ou marcada em Ofertas (no horário da oferta).
        val maisUm = Shift(startedAt = 8 * h, trips = listOf(ShiftTrip(offerAt + 3 * 60_000, Platform.UBER, null, 31.40, 2.0, 9.0)))
        val ofertas = Shift(startedAt = 8 * h, trips = listOf(ShiftTrip(offerAt, Platform.UBER, null, 31.40, 2.0, 9.0)))
        assertTrue(maisUm.hasTripSince(Platform.UBER, 31.40, offerAt, now))
        assertTrue(ofertas.hasTripSince(Platform.UBER, 31.40, offerAt, now))
        // Tarifa mínima seguida: a corrida de antes da oferta é outra.
        val antes = Shift(startedAt = 8 * h, trips = listOf(ShiftTrip(offerAt - 20_000, Platform.UBER, null, 7.50, 0.5, 1.2)))
        assertFalse(antes.hasTripSince(Platform.UBER, 7.50, offerAt, now))
        // Outro valor ou outro app: não é ela.
        assertFalse(maisUm.hasTripSince(Platform.UBER, 31.41, offerAt, now))
        assertFalse(maisUm.hasTripSince(Platform.NINETY_NINE, 31.40, offerAt, now))
    }

    @Test fun jornada_dona_da_oferta() {
        val utc = ZoneId.of("UTC")
        val d = 24 * h
        // Ontem 8h–18h; hoje 7h–11h (encerrada); a atual começou hoje às 14h.
        val ontem = Shift(startedAt = 8 * h, endedAt = 18 * h)
        val manha = Shift(startedAt = d + 7 * h, endedAt = d + 11 * h)
        val cur = Shift(startedAt = d + 14 * h)
        val history = listOf(manha, ontem)
        fun owner(at: Long, current: Shift? = cur) = ShiftMath.ownerOf(at, current, history, utc)

        // Dentro de uma jornada: ela.
        assertTrue(owner(d + 15 * h) === cur)
        assertTrue(owner(d + 9 * h) === manha)
        assertTrue(owner(12 * h) === ontem)
        // Entre duas jornadas do dia: a mais perto.
        assertTrue(owner(d + 13 * h) === cur)
        assertTrue(owner(d + 12 * h) === manha)
        // Viagem antes da 1ª jornada do dia (o MApp não pegou e a jornada abriu depois): a de hoje,
        // nunca a encerrada de ontem.
        assertTrue(owner(d + 6 * h) === manha)
        val soAtual = Shift(startedAt = d + 7 * h)
        assertTrue(ShiftMath.ownerOf(d + 6 * h + 35 * 60_000L, soAtual, listOf(ontem), utc) === soAtual)
        // Oferta vista segundos antes de a jornada automática abrir: a jornada nova.
        assertTrue(ShiftMath.ownerOf(d + 7 * h - 30_000L, soAtual, listOf(ontem), utc) === soAtual)
        // Depois do fim, no mesmo dia, sem jornada aberta: a encerrada do dia.
        assertTrue(owner(d + 20 * h, current = null) === manha)
        // Dia sem jornada nenhuma: solta.
        assertNull(owner(2 * d + 10 * h, current = null))
        assertNull(owner(-h))
        // Gravada sem fim (versão antiga): início + tempo trabalhado.
        val antiga = Shift(startedAt = 8 * h, activeMs = 2 * h, resumedAt = null)
        assertEquals(10 * h, ShiftMath.endOf(antiga))
    }

    @Test fun resumo_da_jornada() {
        val shift = Shift(startedAt = 0, gpsKm = 50.0, trips = listOf(
            trip("UberX", 20.0, 2.0, 10.0),
            trip("UberX", 15.0, 1.0, 6.0),
            trip("Comfort", 25.0, 3.0, 8.0),
            trip(null, 10.0, null, null),
        ))
        val s = ShiftMath.summary(shift, costPerKm = 0.5, now = 2 * h)
        assertEquals(2.0, s.hours, eps)
        assertEquals(4, s.trips)
        assertEquals(70.0, s.revenue, eps)
        assertEquals(50.0, s.totalKm, eps)
        assertEquals(24.0, s.kmWithTrip, eps)
        assertEquals(26.0, s.kmWithoutTrip, eps)
        assertEquals(25.0, s.cost, eps)
        assertEquals(45.0, s.profit, eps)
        assertEquals(1.4, s.perKm!!, eps)
        assertEquals(35.0, s.perHour!!, eps)
        assertEquals(8.0, s.avgTripKm!!, eps)
        // Sem "Outros": a corrida sem tipo lido fica fora e a % é sobre as 3 com tipo.
        assertEquals(listOf("UberX", "Comfort"), s.categories.map { it.label })
        assertEquals(2.0 * 100 / 3, s.categories[0].percent, eps)
        assertEquals(100.0 / 3, s.categories[1].percent, eps)
    }

    @Test fun custo_segue_o_gps_e_nao_salta_ao_aceitar() {
        val aceita = Shift(startedAt = 0, gpsKm = 3.0).addTrip(trip("UberX", 20.0, 2.0, 10.0).copy(finished = false))
        val s = ShiftMath.summary(aceita, 0.5, h)
        assertEquals(3.0, s.totalKm, eps)    // só o GPS: não pula para os 12 km da oferta
        assertEquals(1.5, s.cost, eps)
        assertEquals(0.0, s.revenue, eps)    // em andamento: fora do ganho
        assertEquals(-1.5, s.profit, eps)
        assertEquals(0, s.trips)
        assertEquals(1, s.pendingTrips)

        val fim = ShiftMath.summary(aceita.addKm(9.0).finishPending(), 0.5, h)
        assertEquals(12.0, fim.totalKm, eps)
        assertEquals(20.0, fim.revenue, eps)  // finalizada: entra no lucro
        assertEquals(14.0, fim.profit, eps)
        assertEquals(0, fim.pendingTrips)
    }

    @Test fun corrida_cancelada_nao_entra_no_lucro() {
        val s = Shift(startedAt = 0, gpsKm = 4.0)
            .addTrip(trip("UberX", 9.0, 1.0, 3.0))
            .addTrip(trip("UberX", 30.0, 2.0, 12.0).copy(finished = false))
        assertEquals(30.0, s.pendingTrip!!.price, eps)
        val cancelada = s.cancelPending()
        assertEquals(listOf(9.0), cancelada.trips.map { it.price })
        assertNull(cancelada.pendingTrip)
        assertEquals(cancelada, cancelada.finishPending()) // nada pendente: não muda
    }

    @Test fun sem_gps_usa_km_das_corridas_finalizadas() {
        val shift = Shift(startedAt = 0, trips = listOf(
            trip("UberX", 20.0, 2.0, 10.0),
            trip("UberX", 50.0, 5.0, 30.0).copy(finished = false),
        ))
        val s = ShiftMath.summary(shift, 0.0, h)
        assertEquals(12.0, s.totalKm, eps)
        assertEquals(2.0, s.kmWithoutTrip, eps)
    }

    @Test fun marcar_no_historico_finaliza_a_pendente() {
        val offerAt = 10 * h
        val s = Shift(startedAt = 8 * h).addTrip(ShiftTrip(offerAt + 30_000, Platform.UBER, null, 14.06, 1.0, 2.9, finished = false))
        val marcada = s.withTrip(ShiftTrip(offerAt, Platform.UBER, null, 14.06, 1.0, 2.9), offerAt, present = true)
        assertEquals(1, marcada.trips.size)
        assertTrue(marcada.trips[0].finished)
    }

    @Test fun jornada_sem_corridas_nao_divide_por_zero() {
        val s = ShiftMath.summary(Shift(startedAt = 0), 0.6, 0)
        assertNull(s.perKm)
        assertNull(s.perHour)
        assertNull(s.avgTripKm)
        assertTrue(s.categories.isEmpty())
        assertTrue(ShiftMath.lines(s).isNotEmpty())
    }

    @Test fun pausa_nao_conta_tempo() {
        val s = Shift(startedAt = 0).pause(h).resume(3 * h)
        assertEquals(2 * h, s.elapsedMs(4 * h))
        assertTrue(s.pause(5 * h).paused)
        assertEquals(3 * h, s.pause(5 * h).elapsedMs(9 * h))
    }

    @Test fun codec_ida_e_volta() {
        val shift = Shift(startedAt = 10, activeMs = 20, resumedAt = null, gpsKm = 12.5, trips = listOf(
            ShiftTrip(30, Platform.NINETY_NINE, "Pop", 14.9, 0.9, 9.4),
            ShiftTrip(40, Platform.UBER, null, 20.0, null, null),
            ShiftTrip(50, Platform.UBER, "UberX", 9.5, 1.0, 3.0, finished = false),
        ))
        assertEquals(shift, ShiftCodec.decode(ShiftCodec.encode(shift)))
        // Gravação antiga (sem a coluna "finalizada") volta como finalizada.
        assertTrue(ShiftCodec.decode("v1\t0\t0\t\t0.0\n1\tUBER\t\t10.0\t\t")!!.trips.single().finished)
        assertEquals(Shift(startedAt = 5), ShiftCodec.decode(ShiftCodec.encode(Shift(startedAt = 5))))
        val ended = shift.copy(endedAt = 99)
        assertEquals(ended, ShiftCodec.decode(ShiftCodec.encode(ended)))
        assertNull(ShiftCodec.decode("lixo"))
        assertNull(ShiftCodec.decode(null))
    }

    @Test fun tipo_eletrico_antigo_vira_electric() {
        val old = ShiftCodec.decode("v1\t0\t0\t\t0.0\n1\tUBER\tElétrico\t10.0\t\t\t1")!!
        assertEquals("Electric", old.trips.single().category)
        assertEquals("Comfort", ShiftTrip.categoryName("Comfort"))
        assertNull(ShiftTrip.categoryName(""))
    }

    @Test fun hodometro_ignora_tremido_impreciso_e_salto() {
        val o = Odometer()
        val base = GeoPoint(-30.0, -51.0)
        fun at(dLatM: Double, sec: Long, acc: Float? = 5f) =
            Fix(GeoPoint(base.lat + dLatM / 111_195.0, base.lon), acc, sec * 1000)

        assertEquals(0.0, o.add(at(0.0, 0)), eps)          // âncora
        assertEquals(0.0, o.add(at(10.0, 5)), eps)         // tremido parado
        assertEquals(0.0, o.add(at(500.0, 10, 200f)), eps) // impreciso
        assertEquals(0.1, o.add(at(100.0, 15)), 1e-3)      // andou 100 m
        assertEquals(0.0, o.add(at(20_100.0, 20)), eps)    // 20 km em 5 s: salto
        assertEquals(0.2, o.add(at(20_300.0, 30)), 1e-3)   // segue da nova âncora
    }

    @Test fun jornada_do_dia() {
        val zone = ZoneId.of("America/Sao_Paulo")
        fun ms(day: Int, hour: Int) = ZonedDateTime.of(2026, 11, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()
        val now = ms(12, 20)
        val ontem = Shift(startedAt = ms(11, 23))
        val hoje = Shift(startedAt = ms(12, 6))
        assertEquals(ontem, ShiftMath.ofToday(ontem, hoje, now, zone))   // aberta vale mesmo se começou ontem
        assertEquals(hoje, ShiftMath.ofToday(null, hoje, now, zone))     // encerrada hoje
        assertNull(ShiftMath.ofToday(null, ontem, now, zone))            // encerrada ontem: nada
        assertNull(ShiftMath.ofToday(null, null, now, zone))
    }

    // ------------------------------------------------------------------ histórico de jornadas

    @Test fun custo_do_dia_fica_guardado_na_jornada() {
        val shift = Shift(startedAt = 0, gpsKm = 10.0, trips = listOf(trip("UberX", 30.0, 1.0, 5.0)), costPerKm = 1.0)
        assertEquals(10.0, ShiftMath.summary(shift, costPerKm = 5.0, now = h).cost, eps)
        assertEquals(50.0, ShiftMath.summary(shift.copy(costPerKm = null), costPerKm = 5.0, now = h).cost, eps)
        assertEquals(shift, ShiftCodec.decode(ShiftCodec.encode(shift)))
    }

    @Test fun lista_de_jornadas_ida_e_volta() {
        val a = Shift(startedAt = 1, resumedAt = null, gpsKm = 3.0, trips = listOf(trip("Pop", 10.0, null, 4.0)))
        val b = Shift(startedAt = 2, resumedAt = null, costPerKm = 0.8)
        assertEquals(listOf(a, b), ShiftCodec.decodeList(ShiftCodec.encodeList(listOf(a, b))))
        assertEquals(emptyList<Shift>(), ShiftCodec.decodeList(null))
        // Formato antigo (sem custo/km no cabeçalho) continua legível.
        assertEquals(Shift(startedAt = 7, resumedAt = null), ShiftCodec.decode("v1\t7\t0\t\t0.0"))
    }

    @Test fun soma_de_varias_jornadas() {
        val d1 = ShiftMath.summary(
            Shift(startedAt = 0, activeMs = h, resumedAt = null, gpsKm = 20.0,
                trips = listOf(trip("UberX", 20.0, 1.0, 8.0), trip("Comfort", 20.0, 1.0, 4.0))),
            costPerKm = 0.5, now = 0,
        )
        val d2 = ShiftMath.summary(
            Shift(startedAt = 0, activeMs = h, resumedAt = null, gpsKm = 30.0, trips = listOf(trip("UberX", 20.0, 2.0, 6.0))),
            costPerKm = 0.5, now = 0,
        )
        val t = ShiftMath.combine(listOf(d1, d2))
        assertEquals(2.0, t.hours, eps)
        assertEquals(3, t.trips)
        assertEquals(60.0, t.revenue, eps)
        assertEquals(50.0, t.totalKm, eps)
        assertEquals(25.0, t.cost, eps)
        assertEquals(35.0, t.profit, eps)
        assertEquals(1.2, t.perKm!!, eps)
        assertEquals(30.0, t.perHour!!, eps)
        assertEquals(6.0, t.avgTripKm!!, eps)
        assertEquals("UberX", t.categories[0].label)
        assertEquals(2.0 * 100 / 3, t.categories[0].percent, eps)
    }

    // ------------------------------------------------------------------ totais do período (todas as telas)

    private fun accepted(price: Double, at: Long, km: Double, min: Int, tripKm: Double? = null, accepted: Boolean? = true) =
        OfferRecord(
            id = 0,
            evaluated = EvaluatedOffer(
                raw = RawOffer(Platform.UBER, price, tripKm = tripKm, capturedAt = at),
                metrics = OfferMetrics(km, min, null, null, null, null),
                signal = Signal.GREEN,
                reasons = emptyList(),
            ),
            accepted = accepted,
        )

    @Test fun totais_do_dia_iguais_em_todas_as_telas() {
        val zone = ZoneId.of("America/Sao_Paulo")
        fun ms(day: Int, hour: Int, min: Int = 0) =
            ZonedDateTime.of(2026, 11, day, hour, min, 0, 0, zone).toInstant().toEpochMilli()
        val dayFrom = ms(13, 0)
        val dayTo = ms(14, 0) - 1
        val cost = 0.854
        // Jornada de hoje (pausada): 4h34 trabalhadas, 87,9 km no GPS, 2 corridas finalizadas e 1 em andamento.
        val start = ms(13, 5)
        val shift = Shift(
            startedAt = start, activeMs = (4 * 60 + 34) * 60_000L, resumedAt = null, gpsKm = 87.9,
            trips = listOf(
                ShiftTrip(ms(13, 8, 30), Platform.UBER, "UberX", 100.0, 1.0, 20.0),
                ShiftTrip(ms(13, 9, 21), Platform.UBER, "Comfort", 54.84, 0.8, 6.1),
                ShiftTrip(ms(13, 9, 50), Platform.UBER, "UberX", 9.0, 0.5, 2.0, finished = false),
            ),
        )
        val offers = listOf(
            accepted(100.0, ms(13, 8, 29), 21.0, 30),   // está na jornada: não conta em dobro
            accepted(54.84, ms(13, 9, 20), 6.9, 13),    // idem
            accepted(9.0, ms(13, 9, 49), 2.5, 8),       // em andamento na jornada: fora do ganho
            accepted(12.0, ms(13, 9, 0), 3.0, 10),      // cancelada na jornada, ficou marcada: não conta
            accepted(20.0, ms(13, 20), 8.0, 20, tripKm = 7.0), // à noite, sem jornada: conta
            accepted(30.0, ms(13, 21), 9.0, 25, accepted = false), // não aceita
            accepted(40.0, ms(12, 21), 9.0, 25),        // ontem
        )
        val entries = listOf(
            FinanceEntry(kind = EntryKind.INCOME, category = "Gorjeta", amount = 5.0, atMillis = ms(13, 12)),
            FinanceEntry(kind = EntryKind.EXPENSE, category = "Lavagem", amount = 25.0, atMillis = ms(13, 13)),
            FinanceEntry(kind = EntryKind.EXPENSE, category = "Lavagem", amount = 99.0, atMillis = ms(12, 13)),
        )
        val yesterdayShift = Shift(startedAt = ms(12, 8), activeMs = h, resumedAt = null, gpsKm = 50.0, endedAt = ms(12, 9))
        // Jornada aberta até agora? Não: está pausada e foi encerrada às 10h (endedAt).
        val ended = shift.copy(endedAt = ms(13, 10))
        val t = PeriodMath.totals(dayFrom, dayTo, null, listOf(ended, yesterdayShift), offers, entries, cost, ms(13, 15))

        assertEquals(3, t.rides)                       // 2 da jornada + 1 sem jornada
        assertEquals(174.84, t.ridesGross, eps)
        assertEquals(179.84, t.gross, eps)             // + gorjeta lançada
        assertEquals(1, t.pendingRides)
        assertEquals(87.9 + 8.0, t.km, eps)            // GPS + km da corrida sem jornada
        assertEquals(4 + 34 / 60.0 + 20 / 60.0, t.hours, eps)
        assertEquals((87.9 + 8.0) * cost, t.carCost, eps)
        assertEquals(25.0, t.expenses, eps)
        assertEquals(t.gross - t.carCost - 25.0, t.net, eps)
        assertEquals(t.gross / t.km, t.perKm!!, eps)
        assertEquals(t.net / t.hours, t.netPerHour!!, eps)
        assertEquals(20.0 + 6.1 + 7.0, t.kmWithTrip, eps)
        assertEquals(1, t.shifts)

        // Com a jornada ainda aberta, a corrida das 20h cai dentro dela: a jornada manda.
        val open = PeriodMath.totals(dayFrom, dayTo, shift, listOf(yesterdayShift), offers, entries, cost, ms(13, 22))
        assertEquals(2, open.rides)
        assertEquals(154.84, open.ridesGross, eps)
        assertEquals(87.9, open.km, eps)

        // Ontem: só a jornada e a corrida de ontem (que não está em jornada nenhuma).
        val y = PeriodMath.totals(ms(12, 0), dayFrom - 1, shift, listOf(yesterdayShift), offers, entries, cost, ms(13, 15))
        assertEquals(1, y.rides)
        assertEquals(40.0, y.gross, eps)
        assertEquals(59.0, y.km, eps)
        assertEquals(99.0, y.expenses, eps)
    }

    @Test fun oferta_contada_logo_antes_do_play_nao_conta_em_dobro() {
        val shift = Shift(startedAt = 10 * h, trips = listOf(ShiftTrip(10 * h + 60_000, Platform.UBER, null, 15.0, 1.0, 4.0)))
        val offer = accepted(15.0, 10 * h - 30_000, 5.0, 12)
        val t = PeriodMath.totals(0, 24 * h, shift, emptyList(), listOf(offer), emptyList(), 1.0, 11 * h)
        assertEquals(1, t.rides)
        assertEquals(15.0, t.gross, eps)
        // Sem GPS, os km saem das corridas finalizadas da jornada.
        assertEquals(5.0, t.km, eps)
        assertTrue(PeriodMath.totals(0, 24 * h, null, emptyList(), emptyList(), emptyList(), 1.0, h).isEmpty)
    }

    @Test fun custo_novo_vale_para_as_jornadas_de_hoje() {
        val zone = ZoneId.of("America/Sao_Paulo")
        fun ms(day: Int, hour: Int) = ZonedDateTime.of(2026, 11, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()
        val hoje = Shift(startedAt = ms(13, 6), gpsKm = 100.0, costPerKm = 0.85, endedAt = ms(13, 11))
        val ontem = Shift(startedAt = ms(12, 6), gpsKm = 80.0, costPerKm = 0.80, endedAt = ms(12, 12))
        val aberta = Shift(startedAt = ms(13, 14)) // aberta: já usa o custo atual
        val out = ShiftMath.withCostToday(listOf(aberta, hoje, ontem), 0.873, ms(13, 16), zone)
        assertEquals(listOf(null, 0.873, 0.80), out.map { it.costPerKm })
        assertEquals(87.3, ShiftMath.summary(out[1], costPerKm = 0.5, now = ms(13, 16)).cost, eps)
    }

    @Test fun soma_das_jornadas_mantem_corridas_em_andamento() {
        fun s(pending: Int) = ShiftSummary(
            hours = 1.0, trips = 1, revenue = 10.0, totalKm = 5.0, kmWithTrip = 4.0, kmWithoutTrip = 1.0,
            cost = 4.0, profit = 6.0, perKm = 2.0, perHour = 10.0, avgTripKm = 4.0, categories = emptyList(),
            pendingTrips = pending,
        )
        assertEquals(3, ShiftMath.combine(listOf(s(1), s(2))).pendingTrips)
    }

    @Test fun jornada_inicia_sozinha_quando_a_corrida_comeca() {
        val h = 3_600_000L
        // Indo buscar o passageiro, sem jornada aberta: abre uma.
        assertEquals(
            AutoShiftAction.START,
            AutoShift.action(null, TripStage.ACCEPTED, rideStarted = true),
        )
        // Jornada pausada: continua de onde parou.
        val pausada = Shift(startedAt = 0, activeMs = h, resumedAt = null)
        assertEquals(
            AutoShiftAction.RESUME,
            AutoShift.action(pausada, TripStage.ACCEPTED, rideStarted = true),
        )
        // Embarque (passageiro a bordo) também vale.
        assertEquals(
            AutoShiftAction.RESUME,
            AutoShift.action(pausada, TripStage.ON_TRIP, rideStarted = true),
        )
        // Jornada já rodando: nada muda.
        assertEquals(
            AutoShiftAction.NONE,
            AutoShift.action(Shift(startedAt = 0), TripStage.ACCEPTED, rideStarted = true),
        )
        // Tela de fim e tela inicial nunca abrem jornada.
        assertEquals(AutoShiftAction.NONE, AutoShift.action(null, TripStage.FINISHED, rideStarted = true))
        assertEquals(AutoShiftAction.NONE, AutoShift.action(null, TripStage.IDLE, rideStarted = true))
        // Tela de corrida sem corrida nova (etapa repetida) não mexe na jornada.
        assertEquals(AutoShiftAction.NONE, AutoShift.action(null, TripStage.ACCEPTED, rideStarted = false))
        assertEquals(
            AutoShiftAction.NONE,
            AutoShift.action(null, TripStage.ACCEPTED, rideStarted = true, enabled = false),
        )
        // A jornada retomada mantém o tempo já trabalhado.
        assertEquals(h, pausada.resume(2 * h).elapsedMs(2 * h))
    }

    @Test fun aviso_de_corrida_iniciada() {
        val t = 10 * 60_000L
        // Indo buscar o passageiro (ou embarque, quando o aceite não foi lido): avisa.
        assertTrue(RideStartCue.shouldCue(TripStage.ACCEPTED, rideStarted = true, lastCueAtMs = null, nowMs = t))
        assertTrue(RideStartCue.shouldCue(TripStage.ON_TRIP, rideStarted = true, lastCueAtMs = null, nowMs = t))
        // Etapa repetida (sem corrida nova), tela de fim e tela inicial nunca avisam.
        assertFalse(RideStartCue.shouldCue(TripStage.ACCEPTED, rideStarted = false, lastCueAtMs = null, nowMs = t))
        assertFalse(RideStartCue.shouldCue(TripStage.FINISHED, rideStarted = true, lastCueAtMs = null, nowMs = t))
        assertFalse(RideStartCue.shouldCue(TripStage.IDLE, rideStarted = true, lastCueAtMs = null, nowMs = t))
        // Mesmo aceite: a tela de busca e a do embarque chegam seguidas e o aviso não repete.
        assertFalse(RideStartCue.shouldCue(TripStage.ON_TRIP, rideStarted = true, lastCueAtMs = t, nowMs = t + 5_000))
        // Corrida seguinte (aceita depois): avisa de novo.
        assertTrue(
            RideStartCue.shouldCue(
                TripStage.ACCEPTED, rideStarted = true, lastCueAtMs = t, nowMs = t + RideStartCue.MIN_GAP_MS,
            ),
        )
    }
}
