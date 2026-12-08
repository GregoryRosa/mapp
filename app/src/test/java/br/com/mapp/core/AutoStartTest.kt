package br.com.mapp.core

import br.com.mapp.core.copilot.AutoStart
import br.com.mapp.core.copilot.AutoStartAction
import br.com.mapp.core.copilot.AutoStartWait
import br.com.mapp.core.copilot.OnlineScreen
import br.com.mapp.core.copilot.OnlineState
import br.com.mapp.core.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoStartTest {

    // Texto da tela inicial da Uber como chega pela Acessibilidade (print de 22/11/2026 e diagnóstico de 12/11).
    private val uberOnline = listOf(
        "Página inicial", "R$ 0,00", "HOJE", "+R$ 15", "+R$ 9,25",
        "Área de espera do motorista parceiro", "1-3 min", "1 min", "Você está online",
    )
    private val uberOffline = listOf("Página inicial", "R$ 0,00", "HOJE", "Você está offline", "Ficar online")

    @Test fun tela_inicial_da_uber_online() {
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, uberOnline))
    }

    @Test fun tela_inicial_da_uber_offline() {
        // "Ficar online" (botão) não conta como online.
        assertEquals(OnlineState.OFFLINE, OnlineScreen.detect(Platform.UBER, uberOffline))
    }

    @Test fun variacoes_de_texto() {
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, listOf("VOCÊ ESTÁ ONLINE")))
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, listOf("Voce esta  online")))
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, listOf("You’re online")))
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, listOf("Procurando viagens")))
        assertEquals(OnlineState.OFFLINE, OnlineScreen.detect(Platform.UBER, listOf("You're offline")))
    }

    @Test fun tela_nova_da_uber_so_com_procurando_viagens() {
        // Print de 08/12/2026: embaixo só "Procurando viagens"; sem "Você está online".
        val tela = listOf("R$ 0,00", "HOJE", "1 min", "+R$ 1,25", "+R$ 2,25", "Fachini Center", "Procurando viagens")
        assertEquals(OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, tela))
        // As mesmas variações da tela inicial do TripScreens.
        for (frase in listOf("Pesquisando viagens", "Procurando corridas", "Buscando viagens", "PROCURANDO VIAGEM", "Looking for trips")) {
            assertEquals(frase, OnlineState.ONLINE, OnlineScreen.detect(Platform.UBER, listOf(frase)))
        }
        // "Procurando a próxima viagem" (fila) também é online — mas não pela frase: nada decide.
        assertNull(OnlineScreen.detect(Platform.UBER, listOf("Procurando a próxima viagem")))
    }

    @Test fun sem_frase_ou_com_as_duas_nao_decide() {
        assertNull(OnlineScreen.detect(Platform.UBER, listOf("Encontro com Caio", "2 min", "0,8 km")))
        assertNull(OnlineScreen.detect(Platform.UBER, listOf("Você está offline", "Você está online")))
        assertNull(OnlineScreen.detect(Platform.UBER, emptyList()))
    }

    @Test fun outros_apps_ainda_nao_calibrados() {
        assertNull(OnlineScreen.detect(Platform.NINETY_NINE, uberOnline))
        assertNull(OnlineScreen.detect(Platform.INDRIVE, uberOnline))
    }

    private fun decide(
        state: OnlineState = OnlineState.ONLINE,
        enabled: Boolean = true,
        running: Boolean = false,
        snoozedAt: Long = 0L,
        lastTryAt: Long = 0L,
        now: Long = NOW,
        lastSeenAt: Long = now,
    ) = AutoStart.decide(enabled, state, running, snoozedAt, lastTryAt, now, lastSeenAt)

    @Test fun uber_online_liga_o_copiloto() {
        assertEquals(AutoStartAction.START, decide())
    }

    @Test fun ja_ligado_ou_desligado_nos_ajustes_nao_faz_nada() {
        assertEquals(AutoStartAction.NONE, decide(running = true))
        assertEquals(AutoStartAction.NONE, decide(enabled = false))
    }

    @Test fun offline_nao_liga() {
        assertEquals(AutoStartAction.NONE, decide(state = OnlineState.OFFLINE))
    }

    @Test fun parado_a_mao_so_volta_depois_de_ficar_offline_e_online() {
        val stoppedAt = NOW - 60_000L
        // Uber continua "Você está online" logo depois de parar: não religa.
        assertEquals(AutoStartAction.NONE, decide(snoozedAt = stoppedAt))
        // Ficou offline: a pausa acaba...
        assertEquals(AutoStartAction.WAKE, decide(state = OnlineState.OFFLINE, snoozedAt = stoppedAt))
        // ...e ao ficar online de novo (pausa zerada) liga.
        assertEquals(AutoStartAction.START, decide(snoozedAt = 0L))
    }

    @Test fun pausa_vale_no_maximo_12_horas() {
        assertEquals(AutoStartAction.NONE, decide(snoozedAt = NOW - AutoStart.SNOOZE_MS + 1))
        assertEquals(AutoStartAction.START, decide(snoozedAt = NOW - AutoStart.SNOOZE_MS))
    }

    @Test fun pausa_acaba_com_a_uber_longe_da_tela_depois_da_parada() {
        val stoppedAt = NOW - 2 * 60 * 60_000L
        // Parou à noite e fechou a Uber sem passar pela tela "Você está offline": no dia seguinte, a 1ª tela
        // online depois de horas sem a Uber liga (antes esperava as 12 h).
        assertEquals(AutoStartAction.START, decide(snoozedAt = stoppedAt, lastSeenAt = stoppedAt - 60_000L))
        // MApp reaberto (nenhuma leitura ainda): conta da parada.
        assertEquals(AutoStartAction.START, decide(snoozedAt = stoppedAt, lastSeenAt = 0L))
        assertEquals(AutoStartAction.NONE, decide(snoozedAt = NOW - AutoStart.AWAY_MS + 1, lastSeenAt = 0L))
        // Uber na tela o tempo todo depois da parada: continua pausado.
        assertEquals(AutoStartAction.NONE, decide(snoozedAt = stoppedAt, lastSeenAt = NOW - 2_000L))
        // Saiu da Uber por menos de 30 min: continua pausado.
        assertEquals(AutoStartAction.NONE, decide(snoozedAt = stoppedAt, lastSeenAt = NOW - AutoStart.AWAY_MS + 1))
        assertEquals(AutoStartAction.START, decide(snoozedAt = stoppedAt, lastSeenAt = NOW - AutoStart.AWAY_MS))
        // Parou com a Uber fora da tela e abriu a Uber logo depois: a parada vale (não conta o tempo de antes).
        assertEquals(AutoStartAction.NONE, decide(snoozedAt = NOW - 60_000L, lastSeenAt = NOW - 5 * 60 * 60_000L))
    }

    @Test fun motivo_de_nao_ligar() {
        fun why(enabled: Boolean = true, running: Boolean = false, snoozedAt: Long = 0L, lastTryAt: Long = 0L) =
            AutoStart.waitReason(enabled, running, snoozedAt, lastTryAt, NOW)
        assertNull(why())
        assertEquals(AutoStartWait.DISABLED, why(enabled = false))
        assertEquals(AutoStartWait.RUNNING, why(running = true))
        assertEquals(AutoStartWait.SNOOZED, why(snoozedAt = NOW - 60_000L))
        assertEquals(AutoStartWait.RETRY, why(lastTryAt = NOW - 1_000L))
    }

    @Test fun tentativa_que_nao_ligou_espera_antes_de_tentar_de_novo() {
        assertEquals(AutoStartAction.NONE, decide(lastTryAt = NOW - 5_000L))
        assertEquals(AutoStartAction.START, decide(lastTryAt = NOW - AutoStart.RETRY_MS))
    }

    @Test fun relogio_voltando_nao_trava_o_automatico() {
        assertEquals(AutoStartAction.START, decide(lastTryAt = NOW + 60_000L))
    }

    private companion object {
        const val NOW = 1_795_000_000_000L
    }
}
