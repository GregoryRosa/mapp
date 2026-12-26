package br.com.mapp.overlay

import android.content.Context
import br.com.mapp.Gate
import br.com.mapp.core.bus.OfferBus
import br.com.mapp.core.copilot.AutoStart
import br.com.mapp.core.copilot.AutoStartAction
import br.com.mapp.core.copilot.AutoStartWait
import br.com.mapp.core.copilot.OnlineApps
import br.com.mapp.core.copilot.OnlineState
import br.com.mapp.core.copilot.RideOnline
import br.com.mapp.core.model.Platform
import br.com.mapp.reader.OfferAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Copiloto automático: Uber aberta com "Você está online" / "Procurando viagens", ou 99 em "Buscando", → o copiloto liga
 * sozinho.
 *
 * Fica fora do [OverlayService] porque é justamente quando ele está parado que precisa agir: escuta o
 * [OfferBus.rideOnline] desde a abertura do processo (`MappApp`), que existe enquanto o leitor de
 * Acessibilidade está conectado. As regras (pausa depois de parar à mão, intervalo entre tentativas)
 * ficam em `core/copilot/AutoStart`.
 *
 * **Diagnóstico** (08/12/2026, "não liga sozinho"): cada motivo de não ligar com a Uber online entra uma vez
 * no Registro (linha ▷) e o último resultado fica em [status], mostrado nos Ajustes.
 */
object CopilotAutoStart {

    /** Último resultado, para os Ajustes. [onlineAt] 0 = nenhuma tela inicial da Uber lida desde que o MApp abriu. */
    data class Status(val onlineAt: Long = 0L, val state: OnlineState? = null, val note: String? = null, val platform: Platform = Platform.UBER)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false
    /** Última tentativa de ligar sozinho (relógio do aparelho). */
    private var lastTryAt = 0L
    /** Última leitura da tela inicial de cada app (online ou offline): a pausa acaba com a Uber longe. */
    private val lastSeenAt = HashMap<Platform, Long>()
    private val apps = OnlineApps()
    /** Último motivo já escrito no Registro (não repete a cada leitura). */
    private var lastLogged: String? = null

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** Chamado uma vez em `MappApp.onCreate`. */
    fun watch(app: Context) {
        if (started) return
        started = true
        val ctx = app.applicationContext
        scope.launch { OfferBus.rideOnline.collect { onOnline(ctx, it) } }
    }

    /** Ajustes → *Liberar agora*: acaba a pausa do "parei à mão" (a próxima tela online liga). */
    fun release(ctx: Context) {
        OverlayPrefs.setAutoStartSnoozedAt(ctx, 0L)
        lastTryAt = 0L
        lastLogged = null
        TripLog.add(ctx, "▷ Pausa do copiloto automático liberada nos Ajustes")
        _status.value = _status.value.copy(note = null)
    }

    /** Main thread. */
    private fun onOnline(ctx: Context, event: RideOnline) {
        val now = System.currentTimeMillis()
        // Parado à mão vale para os dois apps: abrir a 99 com a Uber em uso não acaba a pausa.
        val seenBefore = lastSeenAt.values.maxOrNull() ?: 0L
        apps.read(event, now)
        if (event.state == OnlineState.OFFLINE && apps.otherOnline(event.platform, now)) return
        lastSeenAt[event.platform] = now
        val enabled = OverlayPrefs.isAutoStartOn(ctx)
        val running = OverlayService.running.value
        val snoozedAt = OverlayPrefs.autoStartSnoozedAt(ctx)
        val action = AutoStart.decide(
            enabled = enabled,
            state = event.state,
            copilotRunning = running,
            snoozedAt = snoozedAt,
            lastTryAt = lastTryAt,
            now = now,
            lastSeenAt = seenBefore,
        )
        _status.value = Status(now, event.state, _status.value.note, event.platform)
        when (action) {
            AutoStartAction.NONE -> {
                if (event.state != OnlineState.ONLINE) return
                val wait = AutoStart.waitReason(enabled, running, snoozedAt, lastTryAt, now, seenBefore)
                when (wait) {
                    AutoStartWait.SNOOZED -> note(
                        ctx,
                        "${event.platform.label} online, mas o copiloto está pausado: você parou à mão às " +
                            "${clock(snoozedAt)}. Liga sozinho quando ficar offline e online, ou depois de " +
                            "${AutoStart.AWAY_MS / 60_000} min sem abrir a Uber nem a 99.",
                    )
                    AutoStartWait.DISABLED -> note(ctx, "${event.platform.label} online, mas a chave Ligar sozinho está desligada")
                    AutoStartWait.RUNNING, AutoStartWait.RETRY, null -> Unit
                }
            }
            AutoStartAction.WAKE -> {
                OverlayPrefs.setAutoStartSnoozedAt(ctx, 0L)
                lastLogged = null
                _status.value = _status.value.copy(note = null)
                TripLog.add(ctx, "▷ ${event.platform.label} offline: o copiloto volta a ligar sozinho quando ficar online")
            }
            AutoStartAction.START -> {
                // Pausa que acabou por a Uber ter ficado longe: zera para não contar de novo.
                if (snoozedAt > 0L) {
                    OverlayPrefs.setAutoStartSnoozedAt(ctx, 0L)
                    TripLog.add(ctx, "▷ Pausa do copiloto automático acabou: Uber e 99 longe da tela por mais de ${AutoStart.AWAY_MS / 60_000} min")
                }
                // "Aberto" = a tela da Uber na frente (não só a bolha dela por cima de outro app).
                val onScreen = OfferAccessibilityService.rideAppOnScreen()
                if (onScreen != event.platform) {
                    note(ctx, "${event.platform.label} online, mas a tela dela não está na frente (${onScreen?.label ?: "outro app"}): não liguei")
                    return
                }
                lastTryAt = now
                // Sem assinatura o serviço recusaria com aviso — aqui só registra (não insiste a cada tela).
                if (!Gate.isOpen(ctx)) {
                    note(ctx, "${event.platform.label} online, mas a assinatura não está ativa: o copiloto não liga")
                    return
                }
                lastLogged = null
                val ok = OverlayService.startAuto(ctx, event.platform)
                _status.value = _status.value.copy(
                    note = if (ok) "Ligou sozinho às ${clock(now)}"
                    else "Às ${clock(now)} o Android não deixou ligar sozinho (tenta de novo em ${AutoStart.RETRY_MS / 1000} s)",
                )
            }
        }
    }

    /** Motivo de não ligar: no Registro uma vez (até mudar) e nos Ajustes. */
    private fun note(ctx: Context, text: String) {
        _status.value = _status.value.copy(note = text)
        if (text == lastLogged) return
        lastLogged = text
        TripLog.add(ctx, "▷ $text")
    }

    private fun clock(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(CLOCK)
}
