package br.com.mapp.core

import br.com.mapp.core.accept.CancelBy
import br.com.mapp.core.accept.RateBase
import br.com.mapp.core.accept.RateBases
import br.com.mapp.core.accept.RateReading
import br.com.mapp.core.accept.RateOffer
import br.com.mapp.core.accept.RateScreen
import br.com.mapp.core.accept.RateTone
import br.com.mapp.core.accept.RideRate
import br.com.mapp.core.accept.RideRates
import br.com.mapp.core.accept.UberRates
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.TripEvent
import br.com.mapp.core.model.TripStage
import br.com.mapp.core.shift.TripMatcher
import br.com.mapp.core.trip.ManualTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideRatesTest {

    private val none: (Long) -> Boolean = { false }

    /** [n] ofertas decididas a partir de [start], aceitas segundo [accepted]. */
    private fun offers(n: Int, start: Long = 1_000L, accepted: (Int) -> Boolean): List<RateOffer> =
        (0 until n).map { RateOffer(start + it, if (accepted(it)) true else null) }

    // ------------------------------------------------------------------ aceitação

    @Test fun aceitacao_sem_dados_e_janela_enchendo() {
        val empty = RideRates.acceptance(emptyList(), none, null)
        assertNull(empty.percent)
        assertFalse(empty.full)
        // 3 de 4: 75%, janela ainda enchendo.
        val r = RideRates.acceptance(offers(4) { it != 1 }, none, null)
        assertEquals(75.0, r.percent!!, 0.001)
        assertEquals(3, r.hits)
        assertEquals(4, r.count)
        assertFalse(r.full)
    }

    @Test fun aceitacao_usa_so_as_ultimas_100() {
        // 50 recusadas antigas + 100 aceitas recentes = 100%.
        val list = offers(50) { false } + offers(100, start = 10_000L) { true }
        val r = RideRates.acceptance(list, none, null)
        assertEquals(100.0, r.percent!!, 0.001)
        assertEquals(100, r.count)
        assertTrue(r.full)
    }

    @Test fun pendente_fica_fora_ate_decidir() {
        val list = listOf(RateOffer(1, true), RateOffer(2, null), RateOffer(3, null))
        // A oferta 3 ainda pode virar corrida (ex.: aceita na fila): fora da conta.
        val r = RideRates.acceptance(list, { it == 3L }, null)
        assertEquals(50.0, r.percent!!, 0.001)
        assertEquals(1, r.pending)
        assertEquals(2, r.count)
        // Recusada à mão no Histórico (false) nunca fica pendente.
        val manual = RideRates.acceptance(listOf(RateOffer(5, false)), { true }, null)
        assertEquals(0.0, manual.percent!!, 0.001)
        assertEquals(0, manual.pending)
    }

    @Test fun cancelada_depois_conta_como_aceita() {
        // A busca cancelada perdeu a marca de aceita no histórico, mas a Uber conta o aceite.
        val list = listOf(RateOffer(1, null, cancelled = true), RateOffer(2, true), RateOffer(3, null))
        val r = RideRates.acceptance(list, none, null)
        assertEquals(2, r.hits)
        assertEquals(66.67, r.percent!!, 0.01)
        // Mesmo pendente pelo acompanhamento, já está decidida.
        assertEquals(0, RideRates.acceptance(listOf(RateOffer(1, null, cancelled = true)), { true }, null).pending)
    }

    @Test fun mesma_oferta_repetida_conta_uma_vez() {
        val r = RideRates.acceptance(listOf(RateOffer(7, true), RateOffer(7, true), RateOffer(8, null)), none, null)
        assertEquals(2, r.count)
    }

    @Test fun base_da_uber_e_as_decisoes_depois_dela() {
        // Uber mostrou 80% às 5000; depois o MApp viu 1 aceita e 1 recusa.
        val base = RateBase(80.0, 5_000L)
        val list = offers(30, start = 1_000L) { false } + // antes da leitura: já estão nos 80% da Uber
            listOf(RateOffer(6_000, true), RateOffer(7_000, null))
        val r = RideRates.acceptance(list, none, base)
        // 98 antigas a 80% (78,4) + 1 aceita = 79,4 de 100.
        assertEquals(79.4, r.percent!!, 0.001)
        assertEquals(1, r.hits)
        assertEquals(2, r.count)
        assertTrue(r.full)
        assertEquals(base, r.base)
        // Logo depois da leitura: igual à Uber.
        assertEquals(80.0, RideRates.acceptance(offers(5) { true }, none, base).percent!!, 0.001)
    }

    @Test fun com_100_depois_da_leitura_a_base_sai() {
        val base = RateBase(50.0, 0L)
        val r = RideRates.acceptance(offers(100, start = 10L) { true }, none, base)
        assertEquals(100.0, r.percent!!, 0.001)
        assertNull(r.base)
    }

    @Test fun recusas_que_faltam_e_cores() {
        // Janela enchendo: 6 de 10 (60%); mínimo 50%: 6/12 = 50% ainda vale, 6/13 cai.
        val partial = RideRate(60.0, 6, 10)
        assertEquals(3, RideRates.refusalsLeft(partial, 50))
        assertEquals(RateTone.NEAR, RideRates.acceptanceTone(partial, 50))
        assertEquals(0, RideRates.refusalsLeft(partial, 70))
        assertEquals(RateTone.BAD, RideRates.acceptanceTone(partial, 70))
        // Janela cheia: cada recusa tira ~1% do que está (85% → 60% leva várias).
        val full = RideRate(85.0, 85, 100)
        val left = RideRates.refusalsLeft(full, 60)!!
        assertTrue(left in 30..40)
        assertEquals(RateTone.GOOD, RideRates.acceptanceTone(full, 60))
        assertEquals(RateTone.NEAR, RideRates.acceptanceTone(RideRate(61.0, 61, 100), 60))
        // Sem aviso ou sem dados: sem cor.
        assertNull(RideRates.refusalsLeft(full, 0))
        assertEquals(RateTone.NONE, RideRates.acceptanceTone(full, 0))
        assertEquals(RateTone.NONE, RideRates.acceptanceTone(RideRate(null, 0, 0), 60))
        assertEquals(RateTone.NONE, RideRates.acceptanceTone(null, 60))
    }

    // ------------------------------------------------------------------ cancelamento

    @Test fun cancelamento_das_aceitas() {
        val list = listOf(
            RateOffer(1, true), RateOffer(2, null, cancelled = true), RateOffer(3, null), // 3 = recusada: fora
            RateOffer(4, true), RateOffer(5, true),
        )
        val r = RideRates.cancellation(list, null)
        assertEquals(1, r.hits)
        assertEquals(4, r.count)
        assertEquals(25.0, r.percent!!, 0.001)
        assertNull(RideRates.cancellation(listOf(RateOffer(1, null)), null).percent)
    }

    @Test fun cancelado_pelo_passageiro_e_aceita_que_nao_conta_como_cancelada() {
        val list = listOf(
            RateOffer(1, true), RateOffer(2, null, cancelled = true), RateOffer(3, null, riderCancelled = true),
            RateOffer(4, true), RateOffer(5, null),
        )
        // Cancelamento: como na Uber (aceitas = concluídas + canceladas + protegidas), 1 de 4.
        val c = RideRates.cancellation(list, null)
        assertEquals(1, c.hits)
        assertEquals(4, c.count)
        // Aceitação: a do passageiro continua aceita (1, 2, 3, 4 de 5) e nunca fica pendente.
        val a = RideRates.acceptance(list, { it == 3L }, null)
        assertEquals(4, a.hits)
        assertEquals(5, a.count)
        assertEquals(0, a.pending)
    }

    @Test fun quem_cancelou_guardado() {
        val marks = mapOf(10L to CancelBy.DRIVER, 20L to CancelBy.RIDER, 30L to CancelBy.ASKING)
        assertEquals(marks, CancelBy.decode(CancelBy.encode(marks)))
        // Versão antiga (só o horário) = do motorista; lixo sai.
        assertEquals(mapOf(5L to CancelBy.DRIVER, 6L to CancelBy.DRIVER), CancelBy.decode("5,6,abc,"))
        assertEquals(emptyMap<Long, CancelBy>(), CancelBy.decode(null))
    }

    @Test fun cancelamento_com_base_da_uber() {
        val base = RateBase(4.0, 100L)
        val list = listOf(RateOffer(50, true), RateOffer(200, true), RateOffer(300, null, cancelled = true))
        // 98 antigas a 4% (3,92) + 1 cancelada = 4,92%.
        assertEquals(4.92, RideRates.cancellation(list, base).percent!!, 0.001)
    }

    @Test fun cancelamentos_que_faltam_e_cores() {
        // 8% na janela cheia, máximo 10%: o 3º cancelamento passa (8 → 8,92 → 9,83 → 10,75).
        val r = RideRate(8.0, 8, 100)
        assertEquals(3, RideRates.cancelsLeft(r, 10))
        assertEquals(RateTone.GOOD, RideRates.cancellationTone(r, 10))
        assertEquals(RateTone.NEAR, RideRates.cancellationTone(RideRate(9.5, 9, 100), 10))
        assertEquals(RateTone.BAD, RideRates.cancellationTone(RideRate(11.0, 11, 100), 10))
        // Janela enchendo: 0 de 5; máximo 10%: 1/6 = 16,7% já passa.
        assertEquals(1, RideRates.cancelsLeft(RideRate(0.0, 0, 5), 10))
        assertEquals(RateTone.NONE, RideRates.cancellationTone(r, 0))
    }

    // ------------------------------------------------------------------ o que conta

    @Test fun so_ofertas_da_uber_lidas_na_tela() {
        assertTrue(RideRates.counts(RawOffer(Platform.UBER, 10.0, rawText = "UberX\nExclusivo")))
        assertFalse(RideRates.counts(RawOffer(Platform.NINETY_NINE, 10.0)))
        assertFalse(RideRates.counts(RawOffer(Platform.UBER, 10.0, rawText = ManualTrip.TAG)))
        assertFalse(RideRates.counts(RawOffer(Platform.UBER, 10.0, rawText = "Radar de viagens\nR$ 10,00")))
    }

    @Test fun bases_lidas_guardadas() {
        val b = RateBases().with(UberRates(85.0, null), 1_000L)
        assertEquals(RateBase(85.0, 1_000L), b.acceptance)
        assertNull(b.cancellation)
        // Leitura só do cancelamento mantém a aceitação de antes.
        val b2 = b.with(UberRates(null, 3.5), 2_000L)
        assertEquals(RateBase(85.0, 1_000L), b2.acceptance)
        assertEquals(RateBase(3.5, 2_000L), b2.cancellation)
        assertEquals(b2, RateBases.decode(b2.encode()))
        assertEquals(RateBases(), RateBases.decode(null))
        assertEquals(RateBases(), RateBases.decode("lixo"))
        assertEquals(RateBases(), RateBases.decode(RateBases().encode()))
    }

    // ------------------------------------------------------------------ tela do perfil da Uber

    @Test fun tela_do_perfil_rotulo_antes_do_numero() {
        val texts = listOf("Seu desempenho", "Taxa de aceitação", "87%", "Taxa de cancelamento", "2%", "Avaliação", "4,98")
        assertEquals(UberRates(87.0, 2.0), RateScreen.read(Platform.UBER, texts))
    }

    @Test fun tela_do_perfil_numero_antes_do_rotulo() {
        val texts = listOf("87%", "Taxa de aceitação", "2%", "Taxa de cancelamento")
        assertEquals(UberRates(87.0, 2.0), RateScreen.read(Platform.UBER, texts))
        val mixed = listOf("Taxa de cancelamento", "2 %", "Taxa de aceitação", "87 %", "Avaliação", "4,98")
        assertEquals(UberRates(87.0, 2.0), RateScreen.read(Platform.UBER, mixed))
    }

    @Test fun tela_do_perfil_rotulo_e_numero_juntos_e_ingles() {
        assertEquals(UberRates(91.0, null), RateScreen.read(Platform.UBER, listOf("Taxa de aceitação: 91%")))
        assertEquals(UberRates(91.5, 0.0), RateScreen.read(Platform.UBER, listOf("Acceptance rate", "91,5%", "Cancellation rate", "0%")))
    }

    @Test fun um_numero_nunca_vale_para_as_duas_taxas() {
        // Cancelamento sem número próprio: não pega o da aceitação (era o erro de 01/12/2026).
        val noCancelValue = listOf("Taxa de aceitação", "85%", "Taxa de cancelamento", "—", "Avaliação", "4,98")
        assertEquals(UberRates(85.0, null), RateScreen.read(Platform.UBER, noCancelValue))
        // Cabeçalho com as duas palavras não é rótulo de nenhuma.
        assertNull(RateScreen.read(Platform.UBER, listOf("Aceitação e cancelamento", "85%")))
        val withHeader = listOf("Taxas de aceitação e cancelamento", "Taxa de aceitação", "85%", "Taxa de cancelamento", "3%")
        assertEquals(UberRates(85.0, 3.0), RateScreen.read(Platform.UBER, withHeader))
        // Cancelamento antes, sem número, e a aceitação depois: o número é da aceitação só.
        val cancelFirst = listOf("Taxa de cancelamento", "Taxa de aceitação", "85%", "Avaliação", "4,98")
        assertEquals(UberRates(85.0, null), RateScreen.read(Platform.UBER, cancelFirst).let { it?.copy(seen = emptyList()) })
    }

    @Test fun rotulos_numa_linha_e_numeros_na_outra() {
        val labelsFirst = listOf("Taxa de aceitação", "Taxa de cancelamento", "85%", "2%")
        assertEquals(UberRates(85.0, 2.0), RateScreen.read(Platform.UBER, labelsFirst))
        val valuesFirst = listOf("85%", "2%", "Taxa de aceitação", "Taxa de cancelamento")
        assertEquals(UberRates(85.0, 2.0), RateScreen.read(Platform.UBER, valuesFirst))
        // "Menos de 1%" da Uber vale meio por cento.
        assertEquals(UberRates(85.0, 0.5), RateScreen.read(Platform.UBER, listOf("Taxa de aceitação", "85%", "Taxa de cancelamento", "Menos de 1%")))
    }

    @Test fun textos_em_volta_vao_para_o_registro() {
        val r = RateScreen.read(Platform.UBER, listOf("Menu", "Perfil", "Seu desempenho", "Taxa de aceitação", "85%", "Taxa de cancelamento", "2%", "Avaliação", "4,98", "Ajuda"))!!
        assertEquals(listOf("Menu", "Perfil", "Seu desempenho", "Taxa de aceitação", "85%", "Taxa de cancelamento", "2%", "Avaliação", "4,98"), r.seen)
    }

    @Test fun base_antiga_de_cancelamento_sai() {
        // v1 podia ter o cancelamento com a % da aceitação: a aceitação fica, o cancelamento espera nova leitura.
        val old = RateBases.decode("v1;a=85.0@1000;c=85.0@1000")
        assertEquals(RateBase(85.0, 1_000L), old.acceptance)
        assertNull(old.cancellation)
        assertTrue(RateBases(RateBase(85.0, 1L), RateBase(2.0, 1L)).encode().startsWith("v3"))
    }

    // ------------------------------------------------------------------ páginas de detalhes (prints de 01/12/2026)

    private val acceptanceDetail = listOf(
        "Você está online", "Voltar", "56%", "Taxa de aceitação", "7/10", "últimas 10 solicitações exclusivas",
        "Com base nas suas últimas 100 solicitações exclusivas",
        "Solicitações de viagem exclusivas", "100", "Aceitas", "56", "Recusadas", "44",
        "Cálculo da taxa de aceitação", "Importância da taxa de aceitação", "Página inicial", "Menu",
    )

    private val cancellationDetail = listOf(
        "Você está online", "Voltar", "6%", "Taxa de cancelamento", "1/10 últimas 10 viagens aceitas",
        "Com base nas suas últimas 100 solicitações aceitas",
        "Viagens aceitas", "100", "Viagens concluídas", "87", "Viagens canceladas", "6", "Cancelamentos protegidos", "7",
        "Cálculo da taxa de cancelamentos", "Importância da taxa de cancelamentos", "Menu",
    )

    @Test fun detalhes_da_aceitacao() {
        val r = RateScreen.read(Platform.UBER, acceptanceDetail)!!
        assertEquals(RateReading(56.0, 56, 100, 7, 10), r.acceptance)
        assertNull(r.cancellation)
        // Sem a linha do total: soma aceitas + recusadas.
        val noTotal = acceptanceDetail - setOf("Solicitações de viagem exclusivas", "100")
        assertEquals(RateReading(56.0, 56, 100, 7, 10), RateScreen.read(Platform.UBER, noTotal)!!.acceptance)
    }

    @Test fun detalhes_do_cancelamento() {
        val r = RateScreen.read(Platform.UBER, cancellationDetail)!!
        assertEquals(RateReading(6.0, 6, 100, 1, 10), r.cancellation)
        assertNull(r.acceptance)
        // Sem "Viagens aceitas": concluídas + canceladas + protegidas.
        val noTotal = cancellationDetail.filterIndexed { i, _ -> i != 6 && i != 7 }
        assertEquals(RateReading(6.0, 6, 100, 1, 10), RateScreen.read(Platform.UBER, noTotal)!!.cancellation)
    }

    @Test fun base_com_contagem_guardada_e_nao_trocada_pela_porcentagem_solta() {
        val read = RateScreen.read(Platform.UBER, acceptanceDetail)!!
        val b = RateBases().with(read, 1_000L)
        assertEquals(RateBase(56.0, 1_000L, 56, 100, 7, 10), b.acceptance)
        assertEquals(b, RateBases.decode(b.encode()))
        // Perfil com a mesma % (sem contagem) não troca a base contada; % diferente troca.
        assertEquals(b, b.with(UberRates(56.0, null), 2_000L))
        assertEquals(RateBase(55.0, 2_000L), b.with(UberRates(55.0, null), 2_000L).acceptance)
        // v2 continua lendo.
        assertEquals(RateBase(85.0, 5L), RateBases.decode("v2;a=85.0@5;c=").acceptance)
    }

    /** 100 decisões antigas + as últimas 10 com [last10] aceitas: aceitas no total = [total]. */
    private fun history(total: Int, last10: Int): List<RateOffer> {
        val old = 90
        val oldAccepted = total - last10
        return (0 until old).map { RateOffer(it.toLong(), if (it < oldAccepted) true else null) } +
            (0 until 10).map { RateOffer(1_000L + it, if (it < last10) true else null) }
    }

    @Test fun a_101a_que_sai_e_conhecida_quando_o_mapp_bate_com_a_uber() {
        // Uber: 56 de 100, 7 das últimas 10. O MApp viu as mesmas 100: as 56 aceitas são as mais antigas.
        val before = history(total = 56, last10 = 7)
        val base = RateBase(56.0, 5_000L, 56, 100, 7, 10)
        assertEquals(before.takeLast(100), RideRates.knownTail(before, base, 100, 56.0) { it.took })
        // 1 recusa depois da leitura: sai a mais antiga, que era aceita → 55%.
        val r = RideRates.acceptance(before + RateOffer(6_000, false), { false }, base)
        assertEquals(55.0, r.percent!!, 0.001)
        // Sem saber quais (só a %): sai na média (0,56) → 55,44%.
        val avg = RideRates.acceptance(before + RateOffer(6_000, false), { false }, RateBase(56.0, 5_000L))
        assertEquals(55.44, avg.percent!!, 0.001)
    }

    @Test fun so_as_ultimas_10_conhecidas_quando_o_resto_nao_bate() {
        // O MApp não viu tudo (copiloto desligado): as 100 dele dão 60, mas as últimas 10 batem (7).
        val before = history(total = 60, last10 = 7)
        val base = RateBase(56.0, 5_000L, 56, 100, 7, 10)
        val tail = RideRates.knownTail(before, base, 100, 56.0) { it.took }
        assertEquals(before.takeLast(10), tail)
        // Últimas 10 diferentes: nada conhecido.
        assertEquals(emptyList<RateOffer>(), RideRates.knownTail(history(56, 6), base, 100, 56.0) { it.took })
        // 1 aceita depois: das 90 não vistas (49 aceitas) sai 1 na média → 49 × 89/90 + 7 + 1.
        val r = RideRates.acceptance(before + RateOffer(6_000, true), { false }, base)
        assertEquals((49.0 * 89 / 90 + 8), r.percent!!, 0.001)
    }

    @Test fun requisito_do_uber_pro_e_explicacao_nao_sao_a_taxa() {
        assertNull(RateScreen.read(Platform.UBER, listOf("Taxa de aceitação mínima", "60%", "Taxa de cancelamento máxima", "10%")))
        assertNull(
            RateScreen.read(
                Platform.UBER,
                listOf("A taxa de aceitação considera as últimas 100 solicitações exclusivas recebidas", "60%"),
            ),
        )
        assertNull(RateScreen.read(Platform.UBER, listOf("Taxa de aceitação", "4,98")))
        assertNull(RateScreen.read(Platform.UBER, listOf("Taxa de aceitação", "150%")))
        assertNull(RateScreen.read(Platform.NINETY_NINE, listOf("Taxa de aceitação", "80%")))
    }

    // ------------------------------------------------------------------ acompanhamento do aceite

    @Test fun oferta_pendente_ate_o_acompanhamento_desistir() {
        val m = TripMatcher<Long>()
        m.offerSeen(1L, 0L, platform = Platform.UBER)
        assertTrue(m.canStillCount(1L, 30_000L))
        // Voltou a procurar viagens: recusada/expirada, decidida passado o prazo de oferta fresca.
        m.onStage(TripEvent(TripStage.IDLE, platform = Platform.UBER), 40_000L)
        assertTrue(m.canStillCount(1L, 80_000L))
        assertFalse(m.canStillCount(1L, 100_000L))
        // Desconhecida = decidida.
        assertFalse(m.canStillCount(99L, 0L))
    }

    @Test fun oferta_contada_ou_deixada_para_tras_esta_decidida() {
        val m = TripMatcher<Long>()
        m.offerSeen(1L, 0L, platform = Platform.UBER)
        m.offerSeen(2L, 20_000L, platform = Platform.UBER)
        m.markCounted(2L)
        assertFalse(m.canStillCount(2L, 21_000L)) // aceita
        assertFalse(m.canStillCount(1L, 21_000L)) // ficou para trás da aceita: recusada
    }

    @Test fun oferta_na_fila_espera_a_viagem_atual_acabar() {
        val m = TripMatcher<Long>()
        m.offerSeen(1L, 0L, platform = Platform.UBER)
        m.onStage(TripEvent(TripStage.ACCEPTED, "ana", platform = Platform.UBER), 10_000L)
        m.onStage(TripEvent(TripStage.ON_TRIP, "ana", platform = Platform.UBER), 300_000L)
        // Oferta durante a viagem da Ana: pode ter sido aceita na fila.
        m.offerSeen(2L, 600_000L, platform = Platform.UBER)
        assertTrue(m.canStillCount(2L, 20 * 60_000L))
        // Volta à tela inicial e passa a tolerância: não foi aceita.
        m.onStage(TripEvent(TripStage.IDLE, platform = Platform.UBER), 21 * 60_000L)
        assertFalse(m.canStillCount(2L, 24 * 60_000L))
    }
}
