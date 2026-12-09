package br.com.mapp.overlay

import android.content.Context
import br.com.mapp.core.geo.PhotoView
import br.com.mapp.core.geo.SatelliteShot
import br.com.mapp.core.nav.MoveFix
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavInstruction
import br.com.mapp.core.nav.NavReading
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.core.nav.NextStreet
import br.com.mapp.core.route.RouteStop
import br.com.mapp.core.route.StopKind
import br.com.mapp.maps.GeocodingRepository
import br.com.mapp.maps.LocationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * **Foto da próxima rua** (pedido do dono, 09/12/2026): com o Waze ou o Google Maps navegando na frente, a cada
 * instrução "vire na R. Leme" o MApp mostra a foto do Street View dessa rua no canto de cima, à direita
 * ([NextStreetView]) — para ver antes de virar se ela é asfaltada ou de terra.
 *
 * O leitor (Acessibilidade) lê a manobra da tela da navegação e publica em [NavTurns]; aqui entram o GPS (rumo
 * do carro, só enquanto há navegação na tela) e a regra de `core/nav/NextStreet`: a foto é pedida uma vez por
 * manobra, perto da curva ([NextStreet.FETCH_WITHIN_M]); a distância embaixo da foto acompanha o banner; a foto
 * some quando a manobra muda (virou) ou a navegação sai da frente. Rua sem Street View (comum nas de terra): a
 * vista de satélite da esquina no lugar — de cima também dá para ver se é terra. Uma linha 🛣️ no Registro por
 * manobra.
 *
 * Roda dentro do copiloto (`OverlayService`), na main thread.
 */
class NextStreetPhoto(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val host: () -> OverlayHost?,
    private val location: LocationProvider,
) {
    private var view: NextStreetView? = null
    private var viewHost: OverlayHost? = null

    /** Manobra atual ([NextStreet.key]) e a última leitura dela. */
    private var key: String? = null
    private var instruction: NavInstruction? = null
    private var tried = false
    /** Manobra cuja foto o motorista fechou segurando o quadro. */
    private var dismissedKey: String? = null
    /** Manobra com o quadro na tela (foto ou aviso). */
    private var shownKey: String? = null
    /** Aviso "sem foto" some sozinho nesta hora (0 = foto, fica até a manobra mudar). */
    private var messageUntil = 0L
    private var lastSeenAt = 0L
    private var job: Job? = null
    /** Foto já buscada da manobra atual: volta sem pedir de novo se a navegação sair e voltar à frente. */
    private var lastPhoto: StreetViewPhotos.Result.Photo? = null
    private var lastPhotoKey: String? = null

    // ---- GPS
    private val gpsOn = MutableStateFlow(false)
    private var fix: MoveFix? = null
    /** Posição de referência para o rumo pelo deslocamento. */
    private var anchor: MoveFix? = null
    private var heading: Double? = null
    private var headingAt = 0L

    /** App de navegação já registrado sem manobra lida (uma linha por app enquanto o copiloto está ligado). */
    private val missLogged = HashSet<NavApp>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch { NavTurns.reading.collect { reading -> reading?.let(::onReading) } }
        scope.launch { gpsOn.collectLatest { on -> if (on) location.moves().collect { onFix(it) } } }
        scope.launch {
            while (isActive) {
                NavTurns.wanted = enabled()
                tick()
                delay(TICK_MS)
            }
        }
    }

    /** Janela do MApp trocou (leitor ligou/desligou): o quadro é refeito na nova. */
    fun hostChanged() {
        view?.destroy()
        view = null
        viewHost = null
        shownKey = null
        messageUntil = 0L
    }

    fun destroy() {
        NavTurns.wanted = false
        job?.cancel()
        gpsOn.value = false
        hostChanged()
    }

    private fun enabled(): Boolean = OverlayPrefs.isNextStreetOn(ctx) && OverlayPrefs.streetViewKey(ctx) != null

    private fun onReading(reading: NavReading) {
        val app = reading.app ?: return
        if (!enabled()) return
        val i = reading.instruction
        if (i == null) {
            if (missLogged.add(app)) {
                val seen = reading.sample.joinToString(" | ").take(MISS_SAMPLE_CHARS)
                TripLog.add(ctx, "🛣️ ${app.label} na frente sem manobra lida (navegação parada ou texto não reconhecido): $seen")
            }
            return
        }
        val now = System.currentTimeMillis()
        lastSeenAt = now
        gpsOn.value = true
        val k = NextStreet.key(i)
        if (k != key) {
            key = k
            tried = false
            job?.cancel()
            job = null
            lastPhoto = null
            lastPhotoKey = null
            hideView()
            TripLog.add(ctx, "🛣️ ${app.label}: ${i.describe()} · lido pelo ${reading.source?.label ?: "texto"}")
        }
        instruction = i
        if (shownKey == k && messageUntil == 0L) view?.update(i.label)
        val photo = lastPhoto
        if (shownKey == null && k != dismissedKey && lastPhotoKey == k && photo != null) {
            ensureView()?.showPhoto(photo.bitmap, i.label, photo.credit, photo.satellite)
            shownKey = k
        }
        maybeFetch(now)
    }

    private fun onFix(f: MoveFix) {
        val h = NextStreet.heading(anchor, f)
        val previous = anchor
        if (h != null) {
            heading = h
            headingAt = f.at
            anchor = f
        } else if (previous == null || f.at - previous.at > ANCHOR_MAX_AGE_MS) {
            anchor = f
        }
        fix = f
        maybeFetch(System.currentTimeMillis())
    }

    /** Pede a foto da manobra atual: uma vez, perto da curva, com posição e rumo frescos. */
    private fun maybeFetch(now: Long) {
        val i = instruction ?: return
        val k = key ?: return
        if (tried || k == dismissedKey || !NextStreet.wantsPhoto(i)) return
        val f = fix?.takeIf { now - it.at <= NextStreet.FIX_MAX_AGE_MS } ?: return
        val h = heading?.takeIf { now - headingAt <= HEADING_MAX_AGE_MS } ?: return
        val meters = i.meters ?: return
        tried = true
        job = scope.launch {
            // Sem o lado (leitura pela imagem: a seta é desenho), o rumo da rua nova vem do Geocoder.
            val streetPoint = if (i.turn.degrees == null) {
                GeocodingRepository.get(ctx).geocode(i.street, near = NextStreet.destination(f.point, h, meters.toDouble()))
            } else {
                null
            }
            val shot = NextStreet.plan(f.point, h, i, streetPoint) ?: return@launch
            val result = StreetViewPhotos.loadNextStreet(ctx, shot)
            if (key != k) return@launch
            val label = instruction?.label ?: i.label
            when (result) {
                is StreetViewPhotos.Result.Photo -> {
                    ensureView()?.showPhoto(result.bitmap, label, result.credit, result.satellite) ?: return@launch
                    shownKey = k
                    messageUntil = 0L
                    lastPhoto = result
                    lastPhotoKey = k
                    TripLog.add(ctx, "📷 Próxima rua ${i.street}: foto (${result.credit})${if (shot.ahead) " · esquina de frente" else ""}")
                }
                is StreetViewPhotos.Result.Missing -> {
                    // Sem Street View aqui (rua de terra, em geral): o satélite da esquina mostra a rua de cima.
                    val satellite = if (!result.retry) {
                        StreetViewPhotos.load(
                            ctx,
                            RouteStop("", StopKind.DROPOFF, i.street, shot.turnPoint),
                            PhotoView.SATELLITE,
                            SatelliteShot.forAspect(4.0 / 3.0),
                        ) as? StreetViewPhotos.Result.Photo
                    } else {
                        null
                    }
                    if (key != k) return@launch
                    if (satellite != null) {
                        val photo = satellite.copy(credit = SATELLITE_CREDIT)
                        ensureView()?.showPhoto(photo.bitmap, instruction?.label ?: label, photo.credit, whole = true) ?: return@launch
                        shownKey = k
                        messageUntil = 0L
                        lastPhoto = photo
                        lastPhotoKey = k
                        TripLog.add(ctx, "📷 Próxima rua ${i.street}: sem foto da rua, satélite no lugar")
                    } else {
                        ensureView()?.showMessage(label, result.message) ?: return@launch
                        shownKey = k
                        messageUntil = System.currentTimeMillis() + NextStreet.MESSAGE_MS
                        TripLog.add(ctx, "📷 Próxima rua ${i.street}: ${result.message.lowercase()}")
                    }
                }
            }
        }
    }

    /** A cada [TICK_MS]: some com a navegação fora da frente, aviso vencido ou opção desligada. */
    private fun tick() {
        val now = System.currentTimeMillis()
        if (!enabled()) {
            if (shownKey != null) hideView()
            gpsOn.value = false
            return
        }
        if (shownKey != null && (now - lastSeenAt > NextStreet.HIDE_AFTER_MS || (messageUntil > 0L && now > messageUntil))) {
            hideView()
        }
        if (gpsOn.value && now - lastSeenAt > NextStreet.GPS_OFF_AFTER_MS) {
            gpsOn.value = false
            key = null
            instruction = null
            fix = null
            anchor = null
            heading = null
            lastPhoto = null
            lastPhotoKey = null
        }
    }

    private fun hideView() {
        view?.hide()
        shownKey = null
        messageUntil = 0L
    }

    private fun ensureView(): NextStreetView? {
        val h = host() ?: return null
        if (viewHost != h || view == null) {
            view?.destroy()
            view = NextStreetView(
                h,
                onDismiss = {
                    dismissedKey = shownKey ?: key
                    shownKey = null
                    messageUntil = 0L
                },
                onMoved = { x, y -> OverlayPrefs.setNextStreetPosition(ctx, x, y) },
            )
            viewHost = h
        }
        return view
    }

    private companion object {
        const val TICK_MS = 1_000L

        /** Rumo mais velho que isto não serve (o carro pode ter virado). */
        const val HEADING_MAX_AGE_MS = 20_000L

        /** Referência do rumo pelo deslocamento: renovada se ficar velha (parado no semáforo). */
        const val ANCHOR_MAX_AGE_MS = 20_000L
        const val MISS_SAMPLE_CHARS = 300
        const val SATELLITE_CREDIT = "Sem foto da rua aqui · vista de satélite"
    }
}
