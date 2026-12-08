package br.com.mapp.overlay

import android.content.Context
import br.com.mapp.MappApp
import br.com.mapp.core.bus.OfferBus
import br.com.mapp.core.copilot.OnlineState
import br.com.mapp.core.copilot.RideOnline
import br.com.mapp.core.heat.HeatPeriod
import br.com.mapp.core.heat.HeatPoints
import br.com.mapp.core.heat.HeatSpot
import br.com.mapp.core.heat.SuggestResult
import br.com.mapp.core.heat.ZoneAsk
import br.com.mapp.core.heat.ZoneSuggest
import br.com.mapp.core.heat.ZoneSuggestion
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.nav.NavHold
import br.com.mapp.maps.GeocodingRepository
import br.com.mapp.maps.LocationProvider
import br.com.mapp.reader.OfferAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Ir para lá?" sozinho (tarefas 33 e 40, pedido do dono em 08/12/2026), com o pop-up
 * [GoToZoneAskView] — igual ao "Quem cancelou?":
 *
 * - **33** — online na Uber, sem corrida e sem oferta há X min (Ajustes → Copiloto →
 *   *Sugerir zona quando parado*): sugere a zona quente mais próxima que vale a pena.
 * - **40** — corrida finalizada e nada na fila (*Sugerir zona ao terminar a corrida*): a mesma sugestão,
 *   [ZoneAsk.AFTER_RIDE_DELAY_MS] depois (a tela de avaliação da Uber passa primeiro).
 *
 * A zona vem do histórico de ofertas do próprio aparelho (`core/heat/ZoneSuggest`): este horário dos
 * últimos 30 dias, senão o dia todo; fora de zona perigosa desenhada. Já estando numa zona quente, não
 * pergunta. **Ir** abre a rota no app de navegação escolhido (Waze ou Google Maps). Nada sai do celular
 * além do que o Geocoder do sistema já faz (nome do bairro).
 *
 * Roda dentro do copiloto (`OverlayService`), na main thread; a conta da grade vai para
 * [Dispatchers.Default]. [host] = janela atual do MApp; [ridesOpen] = corridas abertas no
 * acompanhamento do aceite; [busy] = outro aviso no alto da tela (não briga com ele).
 */
class ZoneSuggestions(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val host: () -> OverlayHost?,
    private val ridesOpen: () -> Int,
    private val busy: () -> Boolean,
) {
    private var view: GoToZoneAskView? = null
    private var viewHost: OverlayHost? = null
    private var online = false
    /** Desde quando está parado: a mais nova entre ficar online, oferta, fim de corrida e última pergunta. */
    private var idleSince = 0L
    private var job: Job? = null

    /** Coleta do `OfferBus.rideOnline`. */
    fun onOnline(reading: RideOnline) {
        if (reading.platform != Platform.UBER) return
        val now = System.currentTimeMillis()
        val wasOnline = online
        online = reading.state == OnlineState.ONLINE
        if (online && !wasOnline) idleSince = now
        if (!online) dismiss()
    }

    /** Oferta nova na tela: o motorista não está parado, e a sugestão aberta sai da frente. */
    fun onOffer() {
        idleSince = System.currentTimeMillis()
        job?.cancel()
        dismiss()
    }

    /** Corrida finalizada (tarefa 40). */
    fun onRideFinished() {
        idleSince = System.currentTimeMillis()
        if (!OverlayPrefs.isZoneAfterRideOn(ctx)) return
        job?.cancel()
        job = scope.launch {
            delay(ZoneAsk.AFTER_RIDE_DELAY_MS)
            if (!ZoneAsk.afterRide(OverlayPrefs.isZoneAfterRideOn(ctx), openRides(), OfferBus.evaluated.value != null)) return@launch
            suggest("Corrida finalizada e nada na fila", "fim da corrida")
        }
    }

    /** A cada ~15 s com o copiloto ligado (tarefa 33). */
    fun tick(now: Long = System.currentTimeMillis()) {
        if (openRides() > 0) {
            idleSince = now
            dismiss()
            return
        }
        val minutes = OverlayPrefs.zoneIdleMinutes(ctx)
        if (!ZoneAsk.idleDue(minutes, online, rideOpen = false, idleSince = idleSince, now = now)) return
        if (job?.isActive == true || view?.isAsking == true || busy()) return
        val idleMin = ((now - idleSince) / 60_000L).toInt()
        // Pergunta de novo só depois de mais X min parado (respondendo ou não).
        idleSince = now
        job = scope.launch { suggest("Você está há $idleMin min sem oferta", "parado $idleMin min") }
    }

    /** Janela do MApp trocou (leitor ligou/desligou): o pop-up é refeito na nova. */
    fun hostChanged() {
        view?.destroy()
        view = null
        viewHost = null
    }

    fun destroy() {
        job?.cancel()
        hostChanged()
    }

    private fun dismiss() {
        view?.dismiss()
    }

    private fun openRides(): Int =
        ridesOpen() + if (ShiftTracker.current(ctx).value?.pendingTrip != null) 1 else 0

    private suspend fun suggest(reason: String, why: String) {
        try {
            val here = LocationProvider.get(ctx).current(timeoutMs = LOCATION_TIMEOUT_MS)
            if (here == null) {
                TripLog.add(ctx, "🧭 Ir para lá? ($why): sem localização agora, nada sugerido")
                return
            }
            val now = System.currentTimeMillis()
            val records = MappApp.repos.offers.between(HeatPeriod.DAYS_30.from(now), now).first()
            val danger = MappApp.repos.zones.all().first().filter { it.type == ZoneType.DANGER }.map { it.polygon }
            val result = withContext(Dispatchers.Default) {
                val points = records.mapNotNull { HeatPoints.of(it.evaluated, it.accepted, HeatSpot.PICKUP) }
                ZoneSuggest.suggest(points, here, now, avoid = danger)
            }
            when (result) {
                SuggestResult.AlreadyThere -> TripLog.add(ctx, "🧭 Ir para lá? ($why): você já está numa zona quente")
                SuggestResult.None -> TripLog.add(ctx, "🧭 Ir para lá? ($why): nenhuma zona quente até ${ZoneSuggest.MAX_KM.toInt()} km")
                is SuggestResult.Go -> show(reason, why, result.suggestion)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TripLog.add(ctx, "🧭 Ir para lá? ($why): falhou (${e.javaClass.simpleName})")
        }
    }

    private suspend fun show(reason: String, why: String, s: ZoneSuggestion) {
        val name = GeocodingRepository.get(ctx).neighborhood(s.info.target)?.takeIf { it.isNotBlank() }
        // Enquanto procurava, pode ter chegado oferta ou começado corrida.
        if (openRides() > 0 || OfferBus.evaluated.value != null || busy()) return
        val h = host() ?: return
        if (viewHost != h) hostChanged()
        val ask = view ?: GoToZoneAskView(h).also { view = it; viewHost = h }
        val place = name ?: "a zona quente a ${ZoneSuggest.distance(s.distanceKm)}"
        val app = NavRelay.navApp(ctx, null)
        TripLog.add(ctx, "🧭 Ir para lá? ($why): ${name ?: "zona"} a ${ZoneSuggest.distance(s.distanceKm)}, ${s.info.calls} chamadas")
        ask.ask(reason, place, ZoneSuggest.lines(s.info, s.distanceKm), app.label) { go ->
            if (go == true) {
                TripLog.add(ctx, "🧭 Indo para ${name ?: "a zona sugerida"} · rota no ${app.label}")
                val t = s.info.target
                // O contexto do leitor conectado garante abrir a navegação com o MApp em segundo plano.
                NavRelay.openNav(OfferAccessibilityService.windowContext.value ?: ctx, app, null, null, NavHold.routeTo(t.lat, t.lon))
            }
        }
    }

    private companion object {
        const val LOCATION_TIMEOUT_MS = 5_000L
    }
}
