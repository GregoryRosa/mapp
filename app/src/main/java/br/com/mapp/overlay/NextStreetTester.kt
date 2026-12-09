package br.com.mapp.overlay

import android.content.Context
import android.view.WindowManager
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.maps.LocationProvider
import br.com.mapp.reader.OfferAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * **Teste da foto da próxima rua** (Ajustes → Foto da próxima rua → *Testar com o Google Maps*, pedido do dono
 * em 09/12/2026): por [NavTurns.TEST_MS] o leitor lê o Google Maps (ou o Waze) mesmo **sem copiloto e sem
 * jornada**, e a foto aparece no canto assim que a manobra é lida, sem precisar andar ([NextStreetPhoto] com
 * `test = true`). Para conferir em casa se a leitura e a foto funcionam.
 *
 * A janela é a da Acessibilidade (o leitor precisa estar conectado — é ele que lê a navegação). Com o copiloto
 * ligado, a foto do copiloto fica quieta enquanto o teste roda (uma foto só na tela). Linhas 🧪 no Registro.
 */
object NextStreetTester {

    private val _until = MutableStateFlow(0L)

    /** Hora em que o teste acaba (0 = sem teste). */
    val until: StateFlow<Long> = _until.asStateFlow()

    private var scope: CoroutineScope? = null
    private var photo: NextStreetPhoto? = null
    private var cachedHost: OverlayHost? = null

    /**
     * Liga o teste. [here] = posição de agora (pega com o MApp aberto: com ele em segundo plano o GPS pode não
     * chegar). Devolve o motivo de não poder testar, ou null se começou.
     */
    fun start(ctx: Context, here: GeoPoint?): String? {
        val app = ctx.applicationContext
        if (OverlayPrefs.streetViewKey(app) == null) {
            return "Precisa da chave do Google: cole em Card → Card de corridas → Fotos da rua."
        }
        if (OfferAccessibilityService.windowContext.value == null) {
            return "Ligue o leitor do MApp (Acessibilidade): é ele que lê a tela do Google Maps."
        }
        stop(ctx, log = false)
        val now = System.currentTimeMillis()
        val end = now + NavTurns.TEST_MS
        NavTurns.testUntil = end
        _until.value = end
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        photo = NextStreetPhoto(app, s, host = ::host, location = LocationProvider.get(app), test = true, startPoint = here)
            .also { it.start() }
        TripLog.add(app, "🧪 Teste da foto da próxima rua ligado por ${NavTurns.TEST_MS / 60_000} min${if (here == null) " (sem localização)" else ""}")
        s.launch {
            delay(NavTurns.TEST_MS)
            stop(app)
        }
        return null
    }

    fun stop(ctx: Context, log: Boolean = true) {
        val wasOn = _until.value > 0L
        NavTurns.testUntil = 0L
        _until.value = 0L
        photo?.destroy()
        photo = null
        scope?.cancel()
        scope = null
        cachedHost = null
        if (log && wasOn) TripLog.add(ctx.applicationContext, "🧪 Teste da foto da próxima rua encerrado")
    }

    /** Janela da Acessibilidade do leitor conectado (null = leitor desligado: o quadro não aparece). */
    private fun host(): OverlayHost? {
        val a11y = OfferAccessibilityService.windowContext.value ?: return null
        cachedHost?.takeIf { it.context === a11y }?.let { return it }
        val wm = a11y.getSystemService(WindowManager::class.java) ?: return null
        return OverlayHost(a11y, wm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY).also { cachedHost = it }
    }
}
