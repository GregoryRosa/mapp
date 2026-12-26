package br.com.mapp.overlay

import android.content.Context
import br.com.mapp.core.copilot.OnlineApps
import br.com.mapp.core.copilot.OnlineState
import br.com.mapp.core.copilot.RideOnline
import br.com.mapp.core.model.Platform
import br.com.mapp.core.shift.OfflineMark
import br.com.mapp.core.shift.OfflinePause
import br.com.mapp.core.shift.OfflineStep
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.finance.Format

/**
 * Pausa a jornada sozinha depois de X minutos offline — na Uber e na 99: online em uma delas não pausa — (tela inicial → *Pausar a jornada
 * offline*) — **só o relógio**: km do GPS e custo continuam contando — e retoma quando fica online de
 * novo. Regras em `core/shift/OfflinePause`.
 *
 * Roda dentro do copiloto (`OverlayService`): sem ele a jornada já fica pausada. Tudo na main thread.
 * [ridesOpen] = corridas aceitas em andamento no acompanhamento do aceite; [notify] = aviso na tela.
 */
class OfflineShiftPause(
    private val ctx: Context,
    private val ridesOpen: () -> Int,
    private val notify: (String) -> Unit,
) {
    private val apps = OnlineApps()
    /** App que ficou offline por último (o que a marca e os avisos citam). */
    private var lastApp: Platform = Platform.UBER
    private var mark: OfflineMark? = null

    /** Coleta do `OfferBus.rideOnline`: online/offline lido na tela inicial da Uber ou da 99. */
    fun onOnline(reading: RideOnline) {
        val now = System.currentTimeMillis()
        val wentOffline = apps.read(reading, now)
        when (reading.state) {
            OnlineState.ONLINE -> {
                if (reading.platform != Platform.UBER && mark != null && apps.isOffline(Platform.UBER)) {
                    // Offline na Uber e rodando na 99: o prazo fica guardado e recomeça ([tick]), para valer
                    // se a 99 for fechada sem passar pela tela offline.
                    lastApp = Platform.UBER
                    onActivity()
                } else {
                    mark = null
                }
                resumeIfPaused()
            }
            OnlineState.OFFLINE -> {
                val minutes = OverlayPrefs.offlinePauseMinutes(ctx)
                // Só a troca online → offline marca: ▶ à mão estando offline não pausa de novo.
                if (wentOffline && minutes > OfflinePause.OFF) {
                    mark = OfflinePause.mark(ShiftTracker.current(ctx).value, now)
                    lastApp = reading.platform
                    if (mark != null && !apps.otherOnline(lastApp, now)) TripLog.add(ctx, "⏸ ${lastApp.label} offline: o tempo da jornada pausa sozinho em $minutes min se continuar offline")
                }
                tick(now)
            }
        }
    }

    /** Oferta lida (de qualquer app): o motorista está trabalhando, o prazo recomeça. */
    fun onActivity() {
        if (mark == null) return
        mark = OfflinePause.mark(ShiftTracker.current(ctx).value, System.currentTimeMillis())
    }

    /** A cada ~15 s com o copiloto ligado (o motorista pode fechar a Uber depois de ficar offline). */
    fun tick(now: Long = System.currentTimeMillis()) {
        // Online no outro app: continua trabalhando, o prazo só começa quando ficar offline nos dois.
        if (mark != null && apps.otherOnline(lastApp, now)) onActivity()
        val m = mark ?: return
        val shift = ShiftTracker.current(ctx).value
        val rideOpen = ridesOpen() > 0 || shift?.pendingTrip != null
        when (val step = OfflinePause.step(shift, m, OverlayPrefs.offlinePauseMinutes(ctx), rideOpen, now)) {
            OfflineStep.Wait -> Unit
            OfflineStep.Drop -> mark = null
            is OfflineStep.Restart -> mark = step.mark
            is OfflineStep.Pause -> {
                mark = null
                if (!ShiftTracker.pauseAt(ctx, m)) return
                OverlayPrefs.setOfflinePausedShift(ctx, step.shift.startedAt)
                val at = Format.time(m.since)
                val minutes = ShiftMath.num(((now - m.since) / 60_000.0), 0)
                notify("⏸ Tempo da jornada pausado: offline desde $at. Km e custos continuam contando; volta sozinha quando você ficar online")
                TripLog.add(ctx, "⏸ Jornada pausada sozinha (só o tempo): offline desde $at ($minutes min); tempo conta até $at, km e custos continuam")
            }
        }
    }

    /** Jornada mudou: retomada ou encerrada por outro caminho apaga a marca de "pausada por offline". */
    fun onShiftChanged(running: Boolean, exists: Boolean) {
        if ((running || !exists) && OverlayPrefs.offlinePausedShift(ctx) != 0L) OverlayPrefs.setOfflinePausedShift(ctx, 0L)
    }

    private fun resumeIfPaused() {
        val paused = OverlayPrefs.offlinePausedShift(ctx)
        if (!OfflinePause.resumeOnOnline(ShiftTracker.current(ctx).value, paused)) return
        OverlayPrefs.setOfflinePausedShift(ctx, 0L)
        ShiftTracker.start(ctx)
        notify("▶ Jornada retomada sozinha: você ficou online")
        TripLog.add(ctx, "▶ Online: jornada retomada sozinha (tinha pausado por offline)")
    }
}
