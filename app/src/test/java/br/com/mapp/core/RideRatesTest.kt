package br.com.mapp.core

import br.com.mapp.core.accept.CancelBy
import br.com.mapp.core.accept.RateBase
import br.com.mapp.core.accept.RateBases
import br.com.mapp.core.accept.RateCard
import br.com.mapp.core.accept.RateMarks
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

    @Test fun selo_exclusivo_na_tela() {
        assertTrue(RideRates.isExclusive("UberX\nExclusivo\nR$ 24,54"))
        assertTrue(RideRates.isExclusive("Comfort · Exclusiva"))
        assertTrue(RideRates.isExclusive("2 Priority Exclusivo"))
        assertTrue(RideRates.isExclusive("c Exclusivo"))
        assertTrue(RideRates.isExclusive("EXCLUSIVE"))
        // Erros comuns do OCR.
        assertTrue(RideRates.isExclusive("Exc1usivo"))
        assertTrue(RideRates.isExclusive("Exciusivo"))
        assertTrue(RideRates.isExclusive("Exclusiv0"))
        assertFalse(RideRates.isExclusive(""))
        assertFalse(RideRates.isExclusive("UberX\nR$ 24,54\nAceitar"))
        assertFalse(RideRates.isExclusive("Rua Excelsior, 10"))
    }

    @Test fun aceitacao_so_com_as_solicitacoes_exclusivas() {
        // Como na Uber ("Solicitações de viagem exclusivas"): oferta sem o selo não entra.
        val list = listOf(
            RateOffer(1, true),
            RateOffer(2, null),
            RateOffer(3, true),
            RateOffer(4, null, exclusive = false),
            RateOffer(5, null, exclusive = false),
            RateOffer(6, true, exclusive = false),
        )
        val r = RideRates.acceptance(list, none, null)
        assertEquals(2, r.hits)
        assertEquals(3, r.count)
        assertEquals(66.67, r.percent!!, 0.01)
        // Recusa de oferta sem selo não vira "recusa nova" para o aviso.
        assertEquals(2L, r.lastMissAt)
        // Cancelamento: das aceitas, exclusivas ou não.
        val c = RideRates.cancellation(list + RateOffer(7, null, cancelled = true, exclusive = false), null)
        assertEquals(4, c.count)
        assertEquals(1, c.hits)
    }

    @Test fun mesmo_cartao_relido_com_o_selo_numa_leitura_so() {
        val card = RateCard(24.54, 6, 1.6, 29, 14.8)
        // 1ª leitura sem o selo (OCR), relida com ele e aceita: uma exclusiva aceita.
        val list = listOf(
            RateOffer(1_000, null, card = card, exclusive = false),
            RateOffer(20_000, true, card = card, exclusive = true),
        )
        val r = RideRates.acceptance(list, none, null)
        assertEquals(1, r.count)
        assertEquals(100.0, r.percent!!, 0.001)
        // Ao contrário: o selo na 1ª, a aceita sem ele — continua exclusiva.
        val swapped = listOf(
            RateOffer(1_000, null, card = card, exclusive = true),
            RateOffer(20_000, true, card = card, exclusive = false),
        )
        assertEquals(1, RideRates.acceptance(swapped, none, null).count)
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

    // ------------------------------------------------------------------ aceitar nunca baixa a aceitação (01/12/2026)

    @Test fun aceitar_nunca_baixa_e_recusar_nunca_sobe() {
        val histories = listOf(
            offers(10) { it < 8 },
            offers(150) { it % 3 != 0 },
            history(total = 56, last10 = 7),
            history(total = 60, last10 = 7),
        )
        val bases = listOf(null, RateBase(56.0, 5_000L), RateBase(56.0, 5_000L, 56, 100, 7, 10), RateBase(90.0, 5_000L))
        for (h in histories) for (b in bases) {
            var list = h
            var now = 6_000L
            repeat(120) { i ->
                val before = RideRates.acceptance(list, none, b).percent ?: 0.0
                val accept = (i * 7) % 5 != 0
                list = list + RateOffer(now++, if (accept) true else null)
                val after = RideRates.acceptance(list, none, b).percent!!
                if (accept) assertTrue("aceitou e caiu: $before → $after (base $b)", after >= before - 1e-9)
                else assertTrue("recusou e subiu: $before → $after (base $b)", after <= before + 1e-9)
            }
        }
    }

    private val cardA = RateCard(12.5, pickupMin = 4, pickupKm = 1.2, tripMin = 15, tripKm = 6.3)

    @Test fun mesmo_cartao_relido_conta_uma_vez_so() {
        val old = offers(10) { it < 8 } // 80%
        // O leitor perdeu o cartão e leu de novo (outro horário); o motorista aceitou: 9 de 11, não 9 de 12.
        val relido = old + RateOffer(100_000, null, card = cardA) + RateOffer(106_000, true, card = cardA.copy(tripKm = null))
        val r = RideRates.acceptance(relido, none, null)
        assertEquals(9, r.hits)
        assertEquals(11, r.count)
        // Relido e não aceito: uma recusa só.
        val recusado = old + RateOffer(100_000, null, card = cardA) + RateOffer(106_000, null, card = cardA)
        assertEquals(11, RideRates.acceptance(recusado, none, null).count)
        // Aceita a 1ª leitura e a 2ª (o mesmo cartão relido) sobra: continua uma aceita.
        val primeira = old + RateOffer(100_000, true, card = cardA) + RateOffer(106_000, null, card = cardA)
        assertEquals(9, RideRates.acceptance(primeira, none, null).hits)
        assertEquals(11, RideRates.acceptance(primeira, none, null).count)
    }

    @Test fun cartoes_diferentes_nao_se_juntam() {
        val outroPreco = RateCard(13.9, pickupMin = 4, pickupKm = 1.2, tripMin = 15, tripKm = 6.3)
        val outraViagem = RateCard(12.5, pickupMin = 4, pickupKm = 1.2, tripMin = 22, tripKm = 9.1)
        assertFalse(cardA.sameAs(outroPreco.copy(tripMin = 16)))
        assertFalse(cardA.sameAs(outraViagem))
        assertTrue(cardA.sameAs(outroPreco)) // preço mal lido, os 4 trechos iguais
        assertTrue(cardA.sameAs(cardA.copy(tripKm = 6.8, price = 12.5))) // 1 dígito errado, resto igual
        val list = listOf(
            RateOffer(0, null, card = cardA),
            RateOffer(10_000, true, card = outraViagem),
            RateOffer(200_000, null, card = cardA), // mesmo cartão, mas minutos depois: outra solicitação
        )
        assertEquals(3, RideRates.requests(list).size)
        // Sem números do cartão (histórico antigo): nada se junta.
        assertEquals(2, RideRates.requests(listOf(RateOffer(1, null), RateOffer(2, true))).size)
    }

    @Test fun recusa_decidida_quando_o_cartao_sai_da_tela() {
        // Na tela, ou saiu há pouco: ainda pode ser o aceite chegando.
        assertTrue(RideRates.stillOpen(tracking = true, queued = false, goneForMs = null))
        assertTrue(RideRates.stillOpen(tracking = true, queued = false, goneForMs = 10_000L))
        // Saiu há 30 s sem aceite: recusada/expirada, mesmo com o acompanhamento ainda guardando.
        assertFalse(RideRates.stillOpen(tracking = true, queued = false, goneForMs = RideRates.DECIDE_MS))
        // Vista durante uma viagem: a aceita na fila só aparece quando a viagem acaba — espera.
        assertTrue(RideRates.stillOpen(tracking = true, queued = true, goneForMs = 5 * 60_000L))
        assertFalse(RideRates.stillOpen(tracking = false, queued = true, goneForMs = null))
        val m = TripMatcher<Long>()
        m.offerSeen(1L, 0L, platform = Platform.UBER)
        assertFalse(m.isQueued(1L))
        m.onStage(TripEvent(TripStage.ACCEPTED, "ana", platform = Platform.UBER), 1_000L)
        m.offerSeen(2L, 60_000L, platform = Platform.UBER)
        assertTrue(m.isQueued(2L))
        assertFalse(m.isQueued(99L))
    }

    @Test fun marca_do_aceite_vale_ate_o_historico_gravar() {
        val marks = RateMarks()
        assertNull(marks.resolve(5, null))
        marks.set(5, true)
        assertEquals(true, marks.resolve(5, null)) // histórico ainda sem a marca
        assertEquals(true, marks.resolve(5, true)) // gravou: a marca local sai
        assertEquals(false, marks.resolve(5, false)) // mudou depois no Histórico: vale o histórico
        // Desmarcada (cancelada) antes de gravar.
        marks.set(6, true)
        marks.set(6, null)
        assertNull(marks.resolve(6, true))
    }

    @Test fun recusa_nova_para_o_aviso() {
        val list = listOf(RateOffer(1, true), RateOffer(2, null), RateOffer(3, true), RateOffer(4, null))
        assertEquals(4L, RideRates.acceptance(list, none, null).lastMissAt)
        // A mais nova ainda pendente: o aviso olha a recusa decidida.
        assertEquals(2L, RideRates.acceptance(list, { it == 4L }, null).lastMissAt)
        assertNull(RideRates.acceptance(listOf(RateOffer(1, true)), none, null).lastMissAt)
    }

    /**
     * O caso do dono (01/12/2026): 8 de 10 (80%); oferta A recusada; 1 min depois aceita a B. Antes: na
     * hora do aceite a taxa ia a 66,7% (B contada sem a marca gravada + A decidida só agora) e ficava em
     * 75% — "aceitei e a aceitação caiu". Agora a recusa de A entra quando o cartão dela sai, e o aceite sobe.
     */
    @Test fun recusa_e_depois_aceite_a_taxa_sobe_no_aceite() {
        val old = offers(10) { it < 8 }
        val m = TripMatcher<Long>()
        val marks = RateMarks()
        val gone = HashMap<Long, Long>()
        val a = 100_000L
        val b = 160_000L
        fun rate(db: Map<Long, Boolean?>, now: Long): Double {
            val list = old + listOf(a, b).filter { it <= now }.map { RateOffer(it, marks.resolve(it, db[it])) }
            return RideRates.acceptance(list, { at -> RideRates.stillOpen(m.canStillCount(at, now), m.isQueued(at), gone[at]?.let { now - it }) }, null).percent!!
        }
        m.offerSeen(a, a, platform = Platform.UBER)
        assertEquals(80.0, rate(emptyMap(), a + 5_000L), 0.01) // A na tela: pendente
        gone[a] = a + 15_000L // cartão sumiu (expirou)
        m.onStage(TripEvent(TripStage.IDLE, platform = Platform.UBER), a + 16_000L)
        val afterRefusal = rate(emptyMap(), a + 15_000L + RideRates.DECIDE_MS)
        assertEquals(8.0 / 11 * 100, afterRefusal, 0.01) // a recusa entra agora, não no próximo aceite
        m.offerSeen(b, b, platform = Platform.UBER)
        val beforeAccept = rate(emptyMap(), b + 5_000L)
        // Aceite lido: o acompanhamento conta B antes de o histórico gravar.
        m.onStage(TripEvent(TripStage.ACCEPTED, "ana", platform = Platform.UBER), b + 6_000L)
        m.markCounted(b)
        marks.set(b, true)
        gone[b] = b + 6_000L
        val atAccept = rate(emptyMap(), b + 6_000L)
        val saved = rate(mapOf(b to true), b + 7_000L)
        assertEquals(beforeAccept, afterRefusal, 0.01)
        assertTrue("aceitou e caiu: $beforeAccept → $atAccept", atAccept > beforeAccept)
        assertEquals(75.0, atAccept, 0.01)
        assertEquals(75.0, saved, 0.01)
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
