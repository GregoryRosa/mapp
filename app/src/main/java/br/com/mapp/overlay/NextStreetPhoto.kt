package br.com.mapp.overlay

import android.content.Context
import br.com.mapp.core.geo.PhotoView
import br.com.mapp.core.geo.SatelliteShot
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.nav.MoveFix
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavInstruction
import br.com.mapp.core.nav.NavReading
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.core.nav.NextFetch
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
 * manobra, **assim que a navegação mostra a próxima rua, a qualquer distância** ([NextStreet.fetchMode], pedido
 * do dono em 09/12/2026) — perto da curva e andando, pela esquina estimada; longe ou parado, a rua pelo nome —,
 * com a mesma câmera do Card; a distância embaixo da foto acompanha o banner; a foto some quando a manobra muda
 * (virou: a da próxima rua já é pedida) ou a navegação sai da frente. Rua sem Street View (comum nas de terra): a
 * vista de satélite da esquina no lugar — de cima também dá para ver se é terra. Uma linha 🛣️ no Registro por
 * manobra.
 *
 * Roda dentro do copiloto (`OverlayService`), na main thread.
 *
 * **Teste** ([test], Ajustes → *Testar com o Google Maps*, pedido do dono em 09/12/2026): a instância do
 * [NextStreetTester], sem copiloto nem jornada. A foto sai na hora, sem esperar o rumo do GPS: parado, é a da
 * rua da instrução pelo nome, achada perto de [startPoint] (posição de quando o botão foi tocado — com o MApp
 * em segundo plano o GPS pode não chegar). Enquanto o teste roda, a
 * instância do copiloto fica quieta (uma foto só na tela).
 */
class NextStreetPhoto(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val host: () -> OverlayHost?,
    private val location: LocationProvider,
    private val test: Boolean = false,
    private val startPoint: GeoPoint? = null,
) {
    private var view: NextStreetView? = null
    private var viewHost: OverlayHost? = null

    /** Manobra atual ([NextStreet.key]) e a última leitura dela. */
    private var key: String? = null
    private var instruction: NavInstruction? = null
    private var tried = false
    /** Quando a manobra atual apareceu na tela. */
    private var keySeenAt = 0L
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
                if (!test) NavTurns.wanted = enabled()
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
        if (!test) NavTurns.wanted = false
        job?.cancel()
        gpsOn.value = false
        hostChanged()
    }

    /**
     * Ligada agora? Teste: só com a chave, enquanto o teste dura (vale mesmo com a opção desligada). Copiloto: a
     * opção e a chave, e nenhum teste rodando (a foto do teste é a da outra instância).
     */
    private fun enabled(): Boolean {
        val testing = NavTurns.testing(System.currentTimeMillis())
        if (OverlayPrefs.streetViewKey(ctx) == null) return false
        return if (test) testing else !testing && OverlayPrefs.isNextStreetOn(ctx)
    }

    /** Texto embaixo da foto (o teste ganha o 🧪 na frente). */
    private fun labelOf(i: NavInstruction): String = if (test) "🧪 ${i.label}" else i.label

    private fun onReading(reading: NavReading) {
        val app = reading.app ?: return
        if (!enabled()) return
        // O teste começa com a última leitura guardada: só vale a de agora.
        if (test && System.currentTimeMillis() - reading.at > STALE_READING_MS) return
        val i = reading.instruction
        if (i == null) {
            if (test) testWaiting(app)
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
            keySeenAt = now
            tried = false
            job?.cancel()
            job = null
            lastPhoto = null
            lastPhotoKey = null
            hideView()
            TripLog.add(ctx, "🛣️ ${app.label}: ${i.describe()} · lido pelo ${reading.source?.label ?: "texto"}")
        }
        instruction = i
        if (shownKey == k && messageUntil == 0L) view?.update(labelOf(i))
        val photo = lastPhoto
        if (shownKey == null && k != dismissedKey && lastPhotoKey == k && photo != null) {
            ensureView()?.showPhoto(photo.bitmap, labelOf(i), photo.credit, photo.satellite)
            shownKey = k
        }
        maybeFetch(now)
    }

    /**
     * Teste com o app de navegação na frente e a manobra ainda não lida: aviso no quadro (sem rota aberta, a
     * navegação não tem manobra para ler), para o motorista saber que o MApp está olhando.
     */
    private fun testWaiting(app: NavApp) {
        // Manobra lida há pouco: a foto dela some sozinha (tick) se a próxima não vier.
        if (key != null || dismissedKey == WAITING_KEY) return
        val now = System.currentTimeMillis()
        lastSeenAt = now
        if (shownKey == WAITING_KEY && now < messageUntil - WAITING_REFRESH_MS) return
        if (shownKey != null && shownKey != WAITING_KEY) return
        ensureView()?.showMessage("🧪 Teste · ${app.label} na frente", "Abra uma rota: a próxima manobra ainda não foi lida") ?: return
        shownKey = WAITING_KEY
        messageUntil = now + NextStreet.MESSAGE_MS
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

    /**
     * Pede a foto da manobra atual, uma vez, assim que ela aparece ([NextStreet.fetchMode]): perto da curva e
     * andando, pela esquina estimada; senão, a rua pelo nome perto da esquina estimada (ou de onde está).
     */
    private fun maybeFetch(now: Long) {
        val i = instruction ?: return
        val k = key ?: return
        if (tried || k == dismissedKey) return
        val f = fix?.takeIf { now - it.at <= NextStreet.FIX_MAX_AGE_MS }
        val h = heading?.takeIf { now - headingAt <= HEADING_MAX_AGE_MS }
        val since = now - keySeenAt
        // Sem GPS fresco: a última posição conhecida (no teste, a de quando o botão foi tocado) depois de uma
        // espera curta — o GPS acabou de ligar e costuma chegar em 2 s.
        val fallback = (if (test) startPoint ?: location.lastKnown else location.lastKnown)
            ?.takeIf { test || since >= NextStreet.HEADING_WAIT_MS }
        val mode = NextStreet.fetchMode(
            i,
            hasPosition = f != null || fallback != null,
            hasFix = f != null,
            hasHeading = h != null,
            sinceSeenMs = since,
            test = test,
        )
        when (mode) {
            NextFetch.NONE, NextFetch.WAIT -> return
            NextFetch.PRECISE -> {
                tried = true
                val meters = i.meters ?: return
                job = scope.launch { fetchPlanned(i, k, f ?: return@launch, h ?: return@launch, meters) }
            }
            NextFetch.BY_NAME -> {
                tried = true
                // Procura a rua perto da esquina estimada (posição + distância no rumo do carro), senão de onde está.
                val meters = i.meters
                val here = if (f != null && h != null && meters != null) {
                    NextStreet.destination(f.point, h, meters.toDouble())
                } else {
                    f?.point ?: fallback
                }
                job = scope.launch { fetchByName(i, k, here) }
            }
        }
    }

    /** A regra de verdade: esquina estimada pelo GPS + rumo do carro ([NextStreet.plan]). */
    private suspend fun fetchPlanned(i: NavInstruction, k: String, f: MoveFix, h: Double, meters: Int) {
        // Sem o lado (leitura pela imagem: a seta é desenho), o rumo da rua nova vem do Geocoder.
        val streetPoint = if (i.turn.degrees == null) {
            GeocodingRepository.get(ctx).geocode(i.street, near = NextStreet.destination(f.point, h, meters.toDouble()))
        } else {
            null
        }
        val shot = NextStreet.plan(f.point, h, i, streetPoint) ?: return
        val result = StreetViewPhotos.loadNextStreet(ctx, shot)
        show(i, k, result, shot.turnPoint, if (shot.ahead) " · esquina de frente" else "")
    }

    /** A rua da instrução pelo nome, perto de [here], com a foto da rua do jeito do Card. */
    private suspend fun fetchByName(i: NavInstruction, k: String, here: GeoPoint?) {
        if (here == null) {
            note(i, k, "Sem localização para achar a rua")
            return
        }
        val point = GeocodingRepository.get(ctx).geocode(i.street, near = here)
        if (key != k) return
        if (point == null) {
            note(i, k, "Não achei “${i.street}” perto daqui")
            return
        }
        val result = StreetViewPhotos.load(ctx, point)
        show(i, k, result, point, " · rua pelo nome")
    }

    /** Aviso no quadro no lugar da foto (some em [NextStreet.MESSAGE_MS]). */
    private fun note(i: NavInstruction, k: String, message: String) {
        if (key != k) return
        ensureView()?.showMessage(labelOf(instruction ?: i), message) ?: return
        shownKey = k
        messageUntil = System.currentTimeMillis() + NextStreet.MESSAGE_MS
        TripLog.add(ctx, "📷 Próxima rua ${i.street}: ${message.lowercase()}")
    }

    /** Mostra a foto; sem Street View ali, o satélite de [satellitePoint]; sem nada, o aviso. */
    private suspend fun show(i: NavInstruction, k: String, result: StreetViewPhotos.Result, satellitePoint: GeoPoint, suffix: String) {
        if (key != k) return
        val label = labelOf(instruction ?: i)
        when (result) {
            is StreetViewPhotos.Result.Photo -> {
                ensureView()?.showPhoto(result.bitmap, label, result.credit, result.satellite) ?: return
                shownKey = k
                messageUntil = 0L
                lastPhoto = result
                lastPhotoKey = k
                TripLog.add(ctx, "📷 Próxima rua ${i.street}: foto (${result.credit})$suffix")
            }
            is StreetViewPhotos.Result.Missing -> {
                // Sem Street View aqui (rua de terra, em geral): o satélite da esquina mostra a rua de cima.
                val satellite = if (!result.retry) {
                    StreetViewPhotos.load(
                        ctx,
                        RouteStop("", StopKind.DROPOFF, i.street, satellitePoint),
                        PhotoView.SATELLITE,
                        SatelliteShot.forAspect(4.0 / 3.0),
                    ) as? StreetViewPhotos.Result.Photo
                } else {
                    null
                }
                if (key != k) return
                if (satellite != null) {
                    val photo = satellite.copy(credit = SATELLITE_CREDIT)
                    ensureView()?.showPhoto(photo.bitmap, labelOf(instruction ?: i), photo.credit, whole = true) ?: return
                    shownKey = k
                    messageUntil = 0L
                    lastPhoto = photo
                    lastPhotoKey = k
                    TripLog.add(ctx, "📷 Próxima rua ${i.street}: sem foto da rua, satélite no lugar$suffix")
                } else {
                    ensureView()?.showMessage(label, result.message) ?: return
                    shownKey = k
                    messageUntil = System.currentTimeMillis() + NextStreet.MESSAGE_MS
                    TripLog.add(ctx, "📷 Próxima rua ${i.street}: ${result.message.lowercase()}$suffix")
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
            // Desligada (Ajustes ou *Desativar* no aviso do ritmo das fotos): o pedido em andamento para aqui.
            if (job?.isActive == true) {
                job?.cancel()
                key = null
                instruction = null
            }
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

        /** Teste: leitura guardada mais velha que isto é de antes do teste. */
        const val STALE_READING_MS = 5_000L

        /** Teste: quadro "manobra ainda não lida" (não é manobra). */
        const val WAITING_KEY = "teste:esperando"

        /** Teste: o aviso de espera é renovado perto de sumir, enquanto a navegação segue na frente. */
        const val WAITING_REFRESH_MS = 1_500L
    }
}
