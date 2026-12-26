package br.com.mapp.reader

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import br.com.mapp.core.accept.RateScreen
import br.com.mapp.core.bus.OfferBus
import br.com.mapp.core.copilot.OnlineScreen
import br.com.mapp.core.earnings.DayEarningsScreen
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavInstructions
import br.com.mapp.core.nav.NavInstruction
import br.com.mapp.core.nav.NavReading
import br.com.mapp.core.nav.NavSource
import br.com.mapp.core.nav.NavText
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.core.trip.TripCapture
import br.com.mapp.core.trip.TripDetails
import br.com.mapp.core.trip.TripDetailsScreen
import br.com.mapp.reader.parser.NinetyNineScreen
import br.com.mapp.reader.parser.NinetyNineTrip
import br.com.mapp.reader.parser.OcrLayout
import br.com.mapp.reader.parser.OfferParsers
import br.com.mapp.reader.parser.TripScreens
import br.com.mapp.reader.parser.TripStageTracker
import br.com.mapp.core.model.TripEvent
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lê (SOMENTE LÊ) a tela dos apps de corrida e publica as ofertas no [OfferBus].
 *
 * Duas fontes:
 *  1. TEXTO — a árvore de Acessibilidade, a cada evento do app de corrida.
 *  2. IMAGEM — quando o app não entrega o cartão da oferta como texto (caso da Uber), captura a
 *     janela do app e reconhece o texto no aparelho ([ScreenOcr]). Só com o copiloto ligado.
 * O [OfferTracker] junta as duas e decide o que está na tela.
 *
 * **Foto da próxima rua** (pedido do dono, 09/12/2026): com a opção ligada ([NavTurns.wanted]) e o Waze ou o
 * Google Maps na frente, lê também a próxima manobra da navegação ("450 m · R. Leme") — pelo texto da janela
 * do app de navegação e, se ele não entregar, pela imagem só da parte de cima (o banner). A navegação não manda
 * eventos ao leitor (o serviço só ouve os apps de corrida): a leitura é por relógio ([navTick]).
 *
 * Proibido: performAction, dispatchGesture ou qualquer outra interação com a tela.
 *
 * Threads: o estado do [tracker] vive na main thread ([handler]). O trabalho pesado — percorrer a
 * árvore de Acessibilidade (chamadas ao processo do app de corrida) e interpretar o texto do OCR —
 * roda na thread [worker]. A main thread é a mesma do cartão flutuante: travá-la trava o semáforo.
 */
class OfferAccessibilityService : AccessibilityService() {

    private class Target(val platform: Platform, val windowId: Int, val bounds: Rect, val layer: Int)

    private class Scene(val target: Target?, val ownWindows: List<Rect>, val summary: List<String>)

    private val handler = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null
    private var worker: Handler? = null

    /** Etapas da 99, que esconde o botão e o nome no painel recolhido (main thread). */
    private val ninetyNine = NinetyNineTrip()

    private val tracker = OfferTracker(
        windowSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        publish = { offer ->
            if (debugCapture) Log.d(TAG, "Oferta publicada: ${summary(offer)}")
            ninetyNine.onOffer(offer, SystemClock.elapsedRealtime())
            OfferBus.publish(offer)
        },
        clear = { OfferBus.clear() },
    )

    /** Corrida aceita/finalizada (main thread): só avisa na troca de etapa. */
    private val stages = TripStageTracker()

    // ---- Texto: cache da última leitura (só no [worker]; textos iguais não são reprocessados).
    private var lastPlatform: Platform? = null
    private var lastTexts: List<String>? = null
    private var lastParsed: RawOffer? = null

    // ---- Texto: agendamento (main thread). Eventos em rajada viram uma leitura a cada TREE_MIN_INTERVAL_MS.
    private var scanPlatform: Platform? = null
    private var scanQueued = false
    private var scanRunning = false
    private var scanAgain = false
    private var lastScanAt = 0L

    // ---- Imagem (OCR).
    private var ocr: ScreenOcr? = null
    private var ocrBusy = false
    private var ocrStartedAt = 0L
    private var ocrDueAt = 0L
    private var lastCycleAt = 0L
    /** Atraso do Waze ([burst]): até quando a imagem relê a tela no intervalo mais curto. */
    private var burstUntil = 0L
    /** Pacote de cada janela (usado nas duas threads). */
    private val windowPackages = ConcurrentHashMap<Int, String>()

    // ---- Navegação (foto da próxima rua). Main thread.
    private class NavTarget(val app: NavApp, val windowId: Int, val bounds: Rect)

    /** Leitura da navegação em andamento (texto ou imagem). */
    private var navBusy = false
    private var navBusySince = 0L
    private var lastNavOcrAt = 0L
    /** Antes disto a leitura das ofertas não captura (a da navegação acabou de capturar). */
    private var ocrFreeAt = 0L
    /** App de navegação na frente na última leitura (null = nenhum: a foto some). */
    private var navOnScreen: NavApp? = null

    private val navTick = Runnable {
        var next = NAV_IDLE_MS
        try {
            next = navStep()
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao ler a navegação", e)
        }
        scheduleNav(next)
    }

    /** Relê o texto: limpa a oferta se ela sumiu sem gerar evento. */
    private val recheck = Runnable {
        scanPlatform?.takeIf { tracker.source == OfferTracker.Source.TREE }?.let { requestScan(it, urgent = true) }
    }

    /** Lê a árvore no [worker] e devolve o resultado ao [tracker] na main thread. */
    private val runScan = Runnable {
        scanQueued = false
        val platform = scanPlatform ?: return@Runnable
        val bg = worker ?: return@Runnable
        scanRunning = true
        lastScanAt = SystemClock.elapsedRealtime()
        bg.post {
            var ok = true
            val offer = try {
                readTree(platform)
            } catch (e: Exception) {
                ok = false
                Log.w(TAG, "Falha ao ler a tela", e)
                null
            }
            handler.post {
                scanRunning = false
                if (ok) safely { onTreeResult(offer) }
                if (scanAgain) {
                    scanAgain = false
                    requestScan(platform, urgent = false)
                }
            }
        }
    }

    /** Laço da leitura por imagem: uma falha num ciclo não pode parar os próximos. */
    private val ocrTick = Runnable {
        var next = OCR_POLL_MS
        try {
            next = tick()
        } catch (e: Exception) {
            Log.w(TAG, "Falha na leitura por imagem", e)
        }
        if (ocr != null) scheduleTick(next)
    }

    override fun onCreate() {
        super.onCreate()
        val thread = HandlerThread("MAppReader").also { it.start() }
        workerThread = thread
        worker = Handler(thread.looper)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "Leitor de ofertas conectado")
        ReaderStatus.setConnected(true)
        _windowContext.value = this
        scheduleNav(NAV_IDLE_MS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val engine = try {
                ScreenOcr(this)
            } catch (t: Throwable) {
                Log.e(TAG, "Leitura por imagem indisponível", t)
                null
            }
            ocr = engine
            if (engine != null) {
                ReaderStatus.setOcr(true, modesLabel(tracker.modes()))
                scheduleTick(OCR_POLL_MS)
            } else {
                ReaderStatus.setOcr(false, "indisponível (falha ao iniciar o reconhecimento de texto)")
            }
        } else {
            ReaderStatus.setOcr(false, "indisponível neste Android (precisa do 11 ou mais novo)")
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ReaderStatus.setConnected(false)
        if (_windowContext.value === this) _windowContext.value = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val platform = Platform.fromPackage(event?.packageName?.toString()) ?: return
        // Troca de tela (oferta chegando/saindo) é urgente; mudança de conteúdo vem em rajada
        // (contagem regressiva, animações) e é agrupada.
        val screenChanged = event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        safely {
            requestScan(platform, urgent = screenChanged)
            // Algo mudou no app de corrida: adianta a próxima leitura por imagem.
            requestOcrSoon(screenChanged)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        worker?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        worker = null
        workerThread = null
        ocr?.close()
        ocr = null
        tracker.reset()
        stages.reset()
        ninetyNine.reset()
        ReaderStatus.setConnected(false)
        if (_windowContext.value === this) _windowContext.value = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ fonte 1: texto

    /** Pede uma leitura do texto. [urgent] = já; senão respeita o intervalo mínimo entre leituras. */
    private fun requestScan(platform: Platform, urgent: Boolean) {
        scanPlatform = platform
        if (scanRunning) {
            scanAgain = true
            return
        }
        if (scanQueued) {
            if (!urgent) return
            handler.removeCallbacks(runScan)
        }
        val wait = if (urgent) 0L else (lastScanAt + TREE_MIN_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        scanQueued = true
        handler.postDelayed(runScan, wait)
    }

    /** Main thread: entrega a leitura ao [tracker] e agenda a reconferência. */
    private fun onTreeResult(offer: RawOffer?) {
        handler.removeCallbacks(recheck)
        val recheckIn = tracker.onTree(offer, SystemClock.elapsedRealtime())
        if (recheckIn != null) handler.postDelayed(recheck, recheckIn.coerceAtLeast(50L))
    }

    /** Roda no [worker]: percorre a árvore e interpreta. */
    private fun readTree(platform: Platform): RawOffer? {
        val texts = collectTexts(platform.packageName)
        // Tela inicial "Você está online"/"offline": liga o copiloto sozinho (overlay/CopilotAutoStart).
        // Vale também com o copiloto parado — é só o texto, sem captura de imagem.
        OnlineScreen.detect(platform, texts)?.let { OfferBus.publishRideOnline(platform, it) }
        // Ganho de hoje da Uber ("R$ 147,25" + "HOJE"): o copiloto lança a diferença como ganho extra.
        DayEarningsScreen.read(platform, texts)?.let { OfferBus.publishDayEarnings(platform, it) }
        // Perfil da Uber ("Taxa de aceitação"/"Taxa de cancelamento"): base das taxas do MApp (overlay/RideRatesStore).
        RateScreen.read(platform, texts)?.let { OfferBus.publishUberRates(it) }
        // "Puxar da Uber" (Ofertas → Inserir viagem): tela "Detalhes da viagem" vira o formulário no MApp.
        if (TripCapture.isArmed(System.currentTimeMillis())) {
            // A tela da 99 é comprida: tenta também os textos fora da vista (se o app os entregar, não
            // precisa rolar até a data e os endereços).
            val all = if (platform == Platform.NINETY_NINE) collectTexts(platform.packageName, hidden = true) else texts
            TripDetailsScreen.read(platform, all)?.let(::onTripDetails)
        }

        return if (platform == lastPlatform && texts == lastTexts) {
            lastParsed
        } else {
            if (debugCapture && texts.isNotEmpty()) {
                // Contém endereços: só para calibração local (Logcat), nunca enviar a lugar nenhum.
                Log.d(TAG, "[${platform.label}] " + texts.joinToString(" | "))
            }
            val parsed = if (texts.isEmpty()) null else OfferParsers.forPlatform(platform).parse(texts)
            if (parsed == null && texts.isNotEmpty()) {
                // Texto: só o que ACHOU conta (ele quase nunca traz as telas da Uber; um "nada" daqui
                // não pode descartar a etapa que a imagem acabou de ler).
                val resolve = stageOf(platform, texts, fromOcr = false)
                handler.post { safely { resolve()?.let(::onStage) } }
            }
            ReaderStatus.onRead(ReaderStatus.SOURCE_TREE, platform.label, texts, parsed?.let(::summary))
            lastPlatform = platform
            lastTexts = texts
            lastParsed = parsed
            parsed
        }
    }

    /**
     * Etapa da corrida nesta leitura. O texto é interpretado aqui (no [worker]); a função devolvida roda na
     * main thread, porque na 99 a etapa depende das telas anteriores ([ninetyNine]).
     */
    private fun stageOf(platform: Platform, texts: List<String>, fromOcr: Boolean): () -> TripEvent? {
        val stage = TripScreens.detect(texts, fromOcr, platform)?.copy(platform = platform)
        if (platform != Platform.NINETY_NINE) return { stage }
        // A árvore da 99 pode não trazer o botão "Conectar"/"Buscando": a imagem também informa.
        if (fromOcr) OnlineScreen.detect(platform, texts)?.let { OfferBus.publishRideOnline(platform, it) }
        val screen = NinetyNineScreen.detect(texts, fromOcr)
        return { ninetyNine.read(stage, screen, SystemClock.elapsedRealtime()) }
    }

    /**
     * Main thread: tela de corrida aceita/finalizada/inicial vira evento para a jornada. [stage] null =
     * a imagem não viu nenhuma dessas telas (ou o app de corrida saiu da frente).
     */
    private fun onStage(stage: TripEvent?) {
        safely {
            for (event in stages.read(stage, SystemClock.elapsedRealtime())) {
                if (debugCapture) Log.d(TAG, "Etapa da corrida: $event")
                OfferBus.publishTripStage(event)
            }
            // Etapa lida uma vez: confere logo (aceite/fim rápido some da tela em 1–2 s).
            if (stages.hasPending) requestOcrSoon(screenChanged = true, delayMs = OCR_CONFIRM_MS)
        }
    }

    /**
     * Viagem lida na tela "Detalhes da viagem" (qualquer thread). Entregue ao [TripCapture], traz o MApp de
     * volta como tocar no ícone dele — a tela de Ofertas abre o formulário preenchido.
     */
    private fun onTripDetails(details: TripDetails) {
        val now = System.currentTimeMillis()
        if (!TripCapture.offer(details, now)) {
            if (TripCapture.takeScrollHint(now)) handler.post {
                Toast.makeText(this, "Role até o fim da tela: o MApp pega a data e os endereços", Toast.LENGTH_LONG).show()
            }
            return
        }
        handler.post {
            safely {
                val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return@safely
                startActivity(
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                )
            }
        }
    }

    /** Ler a tela pela imagem: com o copiloto ligado ou esperando a viagem do "Puxar da Uber". */
    private val imageWanted: Boolean
        get() = OfferBus.hasListeners || TripCapture.isArmed(System.currentTimeMillis())

    private fun summary(o: RawOffer): String = buildString {
        append(String.format(PT_BR, "R$ %.2f", o.price))
        o.pickupKm?.let { append(" · busca $it km") }
        o.pickupMin?.let { append(" / $it min") }
        o.tripKm?.let { append(" · viagem $it km") }
        o.tripMin?.let { append(" / $it min") }
        o.pickupAddress?.let { append(" · de: $it") }
        o.dropoffAddress?.let { append(" · para: $it") }
    }

    // ------------------------------------------------------------------ fonte 2: imagem

    private val bursting: Boolean get() = SystemClock.elapsedRealtime() < burstUntil

    /**
     * Atraso do Waze: a Uber pediu o Waze e o MApp está segurando por [ms]. Lê a tela agora e depois a
     * cada [OCR_FAST_INTERVAL_MS] — é a janela para pegar "Encontro com <novo>" antes de o Waze cobrir.
     */
    private fun startBurst(ms: Long) {
        safely {
            burstUntil = maxOf(burstUntil, SystemClock.elapsedRealtime() + ms)
            scanPlatform?.let { requestScan(it, urgent = true) }
            requestOcrSoon(screenChanged = true, delayMs = 0L)
        }
    }

    private fun scheduleTick(delayMs: Long) {
        handler.removeCallbacks(ocrTick)
        val delay = delayMs.coerceAtLeast(50L)
        ocrDueAt = SystemClock.elapsedRealtime() + delay
        handler.postDelayed(ocrTick, delay)
    }

    /** Evento do app de corrida: se a próxima leitura por imagem está longe, traz para perto. */
    private fun requestOcrSoon(screenChanged: Boolean, delayMs: Long = OCR_AFTER_EVENT_MS) {
        if (ocr == null || ocrBusy || !imageWanted) return
        // Com a oferta já no cartão, a animação da contagem não deve disparar OCR sem parar;
        // só troca de tela (oferta aceita/recusada/sumiu) adianta a conferência.
        if (tracker.shown != null && !screenChanged) return
        val now = SystemClock.elapsedRealtime()
        // Troca de tela: intervalo menor (aceite, embarque e fim podem ficar na tela só 1–2 s).
        val gap = if (screenChanged) OCR_FAST_INTERVAL_MS else OCR_MIN_INTERVAL_MS
        val due = maxOf(now + delayMs, lastCycleAt + gap)
        if (due + 50L < ocrDueAt) scheduleTick(due - now)
    }

    /** Um passo do laço. Devolve em quanto tempo rodar de novo. */
    private fun tick(): Long {
        val engine = ocr ?: return OCR_IDLE_MS
        val now = SystemClock.elapsedRealtime()
        if (!imageWanted || !isScreenOn()) {
            // Copiloto parado (e sem "Puxar da Uber") ou tela apagada: sem captura.
            tracker.onPaused()
            return OCR_IDLE_MS
        }
        if (ocrBusy) {
            if (now - ocrStartedAt > OCR_TIMEOUT_MS) ocrBusy = false
            return OCR_BUSY_RETRY_MS
        }
        // A leitura da navegação acabou de capturar: o sistema recusa capturas seguidas.
        if (now < ocrFreeAt) return ocrFreeAt - now
        tracker.onTick(now)
        // O texto já entregou a oferta completa: não precisa da imagem agora.
        if (tracker.treeHasIt) return OCR_POLL_MS
        val sinceLast = now - lastCycleAt
        if (sinceLast < OCR_FAST_INTERVAL_MS) return OCR_FAST_INTERVAL_MS - sinceLast
        val next = startCycle(engine, now)
        return if (bursting) minOf(next, OCR_FAST_INTERVAL_MS) else next
    }

    /** Captura a janela do app de corrida e lê o texto da imagem. Devolve o tempo até o próximo ciclo. */
    private fun startCycle(engine: ScreenOcr, now: Long): Long {
        val scene = findScene()
        ReaderStatus.onWindows(scene.summary)
        val target = scene.target
        if (target == null) {
            // Nenhuma janela de app de corrida na tela: uma oferta lida por imagem não está mais lá,
            // e uma etapa lida uma vez (Waze abriu logo depois do aceite) já não vai se repetir.
            val wasShown = tracker.shownByImage
            tracker.onNoTarget()
            onStage(null)
            return if (wasShown) OCR_POLL_MS else OCR_NO_TARGET_MS
        }
        lastCycleAt = now
        val backupOnly = tracker.isTreeProven(target.platform)
        val modes = tracker.beginCycle(backupOnly)
        ReaderStatus.setOcr(true, modesLabel(modes))
        ocrBusy = true
        ocrStartedAt = now
        captureNext(engine, scene, target, modes, 0)
        return when {
            backupOnly && tracker.shown == null -> OCR_BACKUP_POLL_MS
            tracker.shownByImage -> OCR_SHOWN_POLL_MS
            modes.size > 1 -> OCR_POLL_TWO_MODES_MS
            else -> OCR_POLL_MS
        }
    }

    private fun captureNext(
        engine: ScreenOcr,
        scene: Scene,
        target: Target,
        modes: List<OfferTracker.Mode>,
        index: Int,
    ) {
        val mode = modes[index]
        engine.capture(mode, target.windowId, target.bounds, scene.ownWindows) { result ->
            safely { onOcrResult(target.platform, mode, result) }
            if (index + 1 < modes.size) {
                // O sistema recusa capturas com menos de ~1/3 s de intervalo.
                handler.postDelayed(
                    { safely { captureNext(engine, scene, target, modes, index + 1) } },
                    OCR_BETWEEN_MODES_MS,
                )
            } else {
                ocrBusy = false
            }
        }
    }

    private fun onOcrResult(platform: Platform, mode: OfferTracker.Mode, result: ScreenOcr.Result) {
        when (result) {
            is ScreenOcr.Result.Error -> {
                ReaderStatus.onOcrError(mode.label, result.reason)
                tracker.onImageError(mode)
            }
            is ScreenOcr.Result.Ok -> {
                val bg = worker ?: return
                bg.post {
                    // Interpretação fora da main thread (é a mesma do cartão flutuante).
                    val parser = OfferParsers.forPlatform(platform)
                    val (texts, offer) = try {
                        val lines = OcrLayout.toTexts(result.lines, result.excluded)
                        val parsed = if (lines.isEmpty()) null else parser.parse(lines, fromOcr = true)
                        // Toda leitura da imagem informa a etapa (null = nenhuma): é o que descarta ou
                        // confirma uma etapa lida uma vez.
                        val stage = if (parsed == null) stageOf(platform, lines, fromOcr = true) else ({ null })
                        if (TripCapture.isArmed(System.currentTimeMillis())) {
                            TripDetailsScreen.read(platform, lines, fromOcr = true)?.let(::onTripDetails)
                        }
                        handler.post { safely { onStage(stage()) } }
                        ReaderStatus.onRead(
                            ReaderStatus.SOURCE_OCR + "/" + mode.label,
                            platform.label,
                            lines,
                            parsed?.let(::summary),
                            result.millis,
                        )
                        lines to parsed
                    } catch (e: Exception) {
                        Log.w(TAG, "Falha ao interpretar a imagem", e)
                        return@post
                    }
                    handler.post {
                        // Depois do onStage acima (mesma fila): quem espera o Waze vê a etapa antes da contagem.
                        _imageReads.value = _imageReads.value + 1
                        safely {
                            tracker.onImage(mode, offer, SystemClock.elapsedRealtime()) { shown ->
                                // Preço coberto por outra janela, mas os trechos da oferta continuam na tela?
                                parser.stillShows(texts, shown)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun modesLabel(modes: List<OfferTracker.Mode>): String =
        modes.joinToString(" + ") { it.label } + if (modes.size > 1) " (testando os dois)" else ""

    private fun isScreenOn(): Boolean =
        (getSystemService(POWER_SERVICE) as? PowerManager)?.isInteractive != false

    /**
     * Janelas na tela: a maior/mais alta do app de corrida é o alvo da captura; as do próprio MApp
     * (cartão, ícone) são ignoradas na imagem. Outras janelas só entram no resumo do diagnóstico.
     */
    private fun findScene(): Scene {
        val list = try {
            windows
        } catch (e: Exception) {
            emptyList()
        }
        val metrics = resources.displayMetrics
        val minArea = metrics.widthPixels.toLong() * metrics.heightPixels * MIN_TARGET_AREA_PERCENT / 100
        var best: Target? = null
        val own = ArrayList<Rect>()
        val summary = ArrayList<String>()
        val alive = HashSet<Int>()

        for (window in list) {
            val id = window.id
            alive += id
            val pkg = windowPackages[id] ?: packageOf(window)?.also { windowPackages[id] = it }
            val bounds = Rect()
            window.getBoundsInScreen(bounds)
            val platform = Platform.fromPackage(pkg)
            val who = when {
                platform != null -> platform.label
                pkg == packageName -> "MApp"
                pkg == null -> "sem conteúdo"
                else -> "outro app"
            }
            summary += "$who ${bounds.width()}x${bounds.height()} em ${bounds.left},${bounds.top} " +
                "(camada ${window.layer}, tipo ${window.type})"
            // Cartão e ícone do MApp são janelas da Acessibilidade (às vezes sem conteúdo legível). Tela do
            // MApp (tipo aplicativo) não entra: a do atraso do Waze é invisível e cobre a tela inteira.
            val ownOverlay = window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                (pkg == packageName && window.type != AccessibilityWindowInfo.TYPE_APPLICATION)
            if (ownOverlay) own += bounds
            if (platform != null && bounds.width().toLong() * bounds.height() >= minArea) {
                val previous = best
                if (previous == null || window.layer > previous.layer) {
                    best = Target(platform, id, bounds, window.layer)
                }
            }
        }
        windowPackages.keys.retainAll(alive)
        return Scene(best, own, summary)
    }

    /**
     * App de corrida com a **tela própria** (janela de aplicativo, não sobreposição) grande na tela.
     * A janela de aceite que a Uber abre por cima do Waze é sobreposição: não conta — sem ela, o Waze é
     * que está por baixo.
     */
    private fun rideAppWindow(): Platform? {
        val metrics = resources.displayMetrics
        val minArea = metrics.widthPixels.toLong() * metrics.heightPixels * MIN_TARGET_AREA_PERCENT / 100
        val bounds = Rect()
        for (window in windows) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val pkg = windowPackages[window.id] ?: packageOf(window)?.also { windowPackages[window.id] = it }
            val platform = Platform.fromPackage(pkg) ?: continue
            window.getBoundsInScreen(bounds)
            if (bounds.width().toLong() * bounds.height() >= minArea) return platform
        }
        return null
    }

    private fun packageOf(window: AccessibilityWindowInfo): String? {
        val root = try {
            window.root
        } catch (e: Exception) {
            null
        } ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            recycle(root)
        }
    }

    // ------------------------------------------------------------------ navegação (foto da próxima rua)

    /**
     * Um passo da leitura da navegação: com a opção ligada e o copiloto ligado (ou o teste dos Ajustes) e a tela
     * acesa, acha o Waze ou o Google Maps na frente, lê o texto da janela dele (no [worker]) e, sem a manobra no
     * texto, a imagem do banner. Devolve em quanto tempo rodar de novo.
     */
    private fun navStep(): Long {
        val now = SystemClock.elapsedRealtime()
        // Teste da foto da próxima rua (Ajustes): lê mesmo com o copiloto parado.
        if (!NavTurns.reads(System.currentTimeMillis(), OfferBus.hasListeners) || !isScreenOn()) {
            navGone()
            return NAV_IDLE_MS
        }
        if (navBusy) {
            if (now - navBusySince < NAV_BUSY_TIMEOUT_MS) return NAV_BUSY_MS
            navBusy = false
        }
        val nav = findNavWindow()
        if (nav == null) {
            navGone()
            return NAV_NO_APP_MS
        }
        val bg = worker ?: return NAV_IDLE_MS
        navBusy = true
        navBusySince = now
        bg.post {
            val texts = try {
                windowTexts(nav.windowId)
            } catch (e: Exception) {
                Log.w(TAG, "Falha ao ler o texto da navegação", e)
                emptyList()
            }
            val found = try {
                NavInstructions.parseTexts(texts)
            } catch (e: Exception) {
                Log.w(TAG, "Falha ao interpretar a navegação", e)
                null
            }
            handler.post {
                try {
                    when {
                        found != null -> {
                            navBusy = false
                            publishNav(nav.app, found, NavSource.TREE, texts)
                        }
                        !startNavOcr(nav, texts) -> {
                            navBusy = false
                            publishNav(nav.app, null, null, texts)
                        }
                    }
                } catch (e: Exception) {
                    navBusy = false
                    Log.w(TAG, "Falha ao ler a navegação", e)
                }
            }
        }
        return NAV_POLL_MS
    }

    private fun scheduleNav(delayMs: Long) {
        handler.removeCallbacks(navTick)
        handler.postDelayed(navTick, delayMs.coerceAtLeast(50L))
    }

    /** Nenhum app de navegação na frente (ou leitura desligada): avisa uma vez, a foto some. */
    private fun navGone() {
        if (navOnScreen == null) return
        navOnScreen = null
        NavTurns.publish(NavReading(null, null, null, System.currentTimeMillis()))
    }

    private fun publishNav(app: NavApp, instruction: NavInstruction?, source: NavSource?, seen: List<String>) {
        navOnScreen = app
        val sample = if (instruction == null) seen.take(NAV_SAMPLE) else emptyList()
        NavTurns.publish(NavReading(app, instruction, source, System.currentTimeMillis(), sample))
    }

    /**
     * Janela de aplicativo mais alta (grande) na tela, se for o Waze ou o Google Maps. A Uber (ou outro app) na
     * frente = null. Sobreposições (a janela de oferta da Uber por cima do Waze, o próprio MApp) não contam.
     */
    private fun findNavWindow(): NavTarget? {
        val list = try {
            windows
        } catch (e: Exception) {
            emptyList()
        }
        val metrics = resources.displayMetrics
        val minArea = metrics.widthPixels.toLong() * metrics.heightPixels * MIN_TARGET_AREA_PERCENT / 100
        var top: AccessibilityWindowInfo? = null
        var topBounds: Rect? = null
        val bounds = Rect()
        for (window in list) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            window.getBoundsInScreen(bounds)
            if (bounds.width().toLong() * bounds.height() < minArea) continue
            val current = top
            if (current == null || window.layer > current.layer) {
                top = window
                topBounds = Rect(bounds)
            }
        }
        val window = top ?: return null
        val pkg = windowPackages[window.id] ?: packageOf(window)?.also { windowPackages[window.id] = it }
        val app = NavApp.entries.firstOrNull { it.packageName == pkg } ?: return null
        return NavTarget(app, window.id, topBounds ?: return null)
    }

    /**
     * Roda no [worker]: textos da janela [windowId] (o app de navegação), **sempre lidos de novo**.
     *
     * O leitor só recebe eventos dos apps de corrida (`packageNames` no `accessibility_config`), então o Android
     * nunca avisa o cache de nós da Acessibilidade que o banner da navegação mudou: a leitura devolvia sempre a
     * 1ª manobra e a foto ficava travada na mesma rua até alguma janela mexer — arrastar a foto limpava o cache
     * (correção de 09/12/2026). Android 13+: apaga do cache a árvore da janela e pede de novo; antes, relê cada nó
     * ([AccessibilityNodeInfo.refresh]).
     */
    private fun windowTexts(windowId: Int): List<String> {
        val window = windows.firstOrNull { it.id == windowId } ?: return emptyList()
        var root = window.root ?: return emptyList()
        var refreshEach = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                clearCachedSubtree(root)
                window.root?.let { root = it }
                refreshEach = false
            } catch (e: Exception) {
                Log.w(TAG, "Não deu para limpar o cache da navegação; relendo nó a nó", e)
            }
        }
        val out = ArrayList<String>(64)
        try {
            collect(root, out, 0, intArrayOf(MAX_NODES), refresh = refreshEach)
        } finally {
            recycle(root)
        }
        return out
    }

    /**
     * Lê a manobra pela imagem do banner (parte de cima da janela do app de navegação). Só sem app de corrida
     * na tela (a imagem é dele) e sem outra captura recente. false = não deu para capturar agora.
     */
    private fun startNavOcr(nav: NavTarget, texts: List<String>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val engine = ocr ?: return false
        val now = SystemClock.elapsedRealtime()
        if (ocrBusy || now < ocrFreeAt || now - lastNavOcrAt < NAV_OCR_INTERVAL_MS || now - lastCycleAt < NAV_OCR_GAP_MS) return false
        val scene = findScene()
        if (scene.target != null) return false
        lastNavOcrAt = now
        ocrBusy = true
        ocrStartedAt = now
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) OfferTracker.Mode.WINDOW else OfferTracker.Mode.DISPLAY
        engine.capture(mode, nav.windowId, nav.bounds, scene.ownWindows, keepTop = NAV_TOP_FRACTION) { result ->
            // O sistema recusa capturas seguidas: a leitura das ofertas espera um pouco antes da próxima.
            ocrFreeAt = SystemClock.elapsedRealtime() + OCR_BETWEEN_MODES_MS
            ocrBusy = false
            when (result) {
                is ScreenOcr.Result.Error -> {
                    navBusy = false
                    safely { publishNav(nav.app, null, null, texts) }
                }
                is ScreenOcr.Result.Ok -> {
                    val bg = worker
                    if (bg == null) {
                        navBusy = false
                        return@capture
                    }
                    bg.post {
                        val (found, seen) = try {
                            val kept = result.lines.filter { line -> result.excluded.none { it.intersects(line) } }
                            NavInstructions.parse(kept.map { NavText(it.text, it.height, it.top, it.left) }, fromImage = true) to
                                OcrLayout.toTexts(result.lines, result.excluded)
                        } catch (e: Exception) {
                            Log.w(TAG, "Falha ao interpretar a imagem da navegação", e)
                            null to emptyList()
                        }
                        handler.post {
                            navBusy = false
                            safely { publishNav(nav.app, found, if (found != null) NavSource.IMAGE else null, texts + seen) }
                        }
                    }
                }
            }
        }
        return true
    }

    // ------------------------------------------------------------------ leitura da árvore

    /** Textos visíveis (text e contentDescription) das janelas do pacote, em ordem de leitura. */
    /** [hidden] = também os textos fora da vista (rolagem). */
    private fun collectTexts(packageName: String, hidden: Boolean = false): List<String> {
        val out = ArrayList<String>(64)
        val seenWindows = HashSet<Int>()
        val budget = intArrayOf(MAX_NODES)

        rootInActiveWindow?.let { root ->
            try {
                if (root.packageName?.toString() == packageName) {
                    seenWindows += root.windowId
                    collect(root, out, 0, budget, hidden = hidden)
                }
            } finally {
                recycle(root)
            }
        }

        // Cartões de oferta podem vir em outra janela (sobreposição do próprio app de corrida).
        val windows = try {
            this.windows
        } catch (e: Exception) {
            emptyList()
        }
        for (window in windows) {
            // Janela de outro app já conhecida: nem abre (cada abertura é uma chamada entre processos).
            val known = windowPackages[window.id]
            if (window.id in seenWindows || (known != null && known != packageName)) continue
            val root = window.root ?: continue
            try {
                val pkg = root.packageName?.toString()
                if (pkg != null) windowPackages[window.id] = pkg
                if (root.windowId !in seenWindows && pkg == packageName) {
                    seenWindows += root.windowId
                    collect(root, out, 0, budget, hidden = hidden)
                }
            } finally {
                recycle(root)
            }
        }
        return out
    }

    /** [refresh] = relê o nó do app antes (o cache pode estar velho: navegação, que não manda eventos ao leitor). */
    private fun collect(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        depth: Int,
        budget: IntArray,
        refresh: Boolean = false,
        hidden: Boolean = false,
    ) {
        if (depth > MAX_DEPTH || budget[0]-- <= 0) return
        if (refresh && !node.refresh()) return
        if (hidden || node.isVisibleToUser) {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) out += text
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc != text) out += desc
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collect(child, out, depth + 1, budget, refresh, hidden)
            } finally {
                recycle(child)
            }
        }
    }

    /** Antes do API 33 os nós vêm de um pool e devem ser reciclados; depois disso é no-op. */
    private fun recycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                @Suppress("DEPRECATION")
                node.recycle()
            } catch (e: IllegalStateException) {
                // já reciclado
            }
        }
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // Nunca derrubar o serviço por causa de uma tela inesperada.
            Log.w(TAG, "Falha ao ler a tela", e)
        }
    }

    companion object {
        private const val TAG = "MAppReader"

        private val _windowContext = MutableStateFlow<Context?>(null)

        /**
         * Contexto do serviço conectado (null = desligado). O cartão e o ícone "M" usam o
         * WindowManager dele para abrir janelas TYPE_ACCESSIBILITY_OVERLAY: a Uber esconde as
         * sobreposições comuns (TYPE_APPLICATION_OVERLAY) enquanto a solicitação está na tela.
         */
        val windowContext: StateFlow<Context?> = _windowContext.asStateFlow()

        private val _imageReads = MutableStateFlow(0)

        /**
         * Leituras da tela de um app de corrida pela imagem (contador que só sobe). O atraso do Waze
         * (overlay/NavLinkActivity) libera o Waze depois de algumas sem novidade.
         */
        val imageReads: StateFlow<Int> = _imageReads.asStateFlow()

        /**
         * App de corrida com janela grande na tela agora (null = nenhum, ou leitor desligado). O atraso
         * do Waze usa para saber se a Uber está à vista ou se o motorista estava no Waze. Main thread.
         */
        fun rideAppOnScreen(): Platform? {
            val service = _windowContext.value as? OfferAccessibilityService ?: return null
            return try {
                service.rideAppWindow()
            } catch (e: Exception) {
                null
            }
        }

        /** Último app de corrida que mandou evento ao leitor (null = nenhum ainda). */
        val lastRideApp: Platform?
            get() = (_windowContext.value as? OfferAccessibilityService)?.scanPlatform

        /** Atraso do Waze: lê a tela em rajada por [ms]. Sem leitor conectado, não faz nada. */
        fun burst(ms: Long) {
            val service = _windowContext.value as? OfferAccessibilityService ?: return
            service.handler.post { service.startBurst(ms) }
        }
        private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")

        private const val MAX_DEPTH = 60
        private const val MAX_NODES = 2_000

        // ---- Imagem
        /** Intervalo entre leituras por imagem com o app de corrida na tela. */
        private const val OCR_POLL_MS = 1_200L

        /** Enquanto testa os dois modos de captura (duas leituras por ciclo), dá mais folga ao aparelho. */
        private const val OCR_POLL_TWO_MODES_MS = 1_800L

        /** Oferta já no cartão: a imagem só confere se ela continua lá (menos CPU disputando com a Uber). */
        private const val OCR_SHOWN_POLL_MS = 1_500L

        /** Texto: intervalo mínimo entre leituras da árvore durante rajadas de eventos. */
        private const val TREE_MIN_INTERVAL_MS = 350L

        /** Quando o texto já funciona para o app, a imagem só confere de vez em quando. */
        private const val OCR_BACKUP_POLL_MS = 4_000L

        /** Sem janela de app de corrida na tela: só olha as janelas, sem capturar. */
        private const val OCR_NO_TARGET_MS = 2_500L

        /** Copiloto parado ou tela apagada. */
        private const val OCR_IDLE_MS = 5_000L
        private const val OCR_AFTER_EVENT_MS = 250L
        private const val OCR_MIN_INTERVAL_MS = 700L

        /** Troca de tela / etapa esperando 2ª leitura: o sistema aceita captura a cada ~1/3 s. */
        private const val OCR_FAST_INTERVAL_MS = 450L
        private const val OCR_CONFIRM_MS = 150L
        private const val OCR_BETWEEN_MODES_MS = 400L
        private const val OCR_BUSY_RETRY_MS = 300L
        private const val OCR_TIMEOUT_MS = 6_000L

        /** Janela do app de corrida menor que isto (% da tela) não é cartão — ex.: o ícone flutuante da Uber. */
        private const val MIN_TARGET_AREA_PERCENT = 12

        // ---- Navegação (foto da próxima rua)
        /** Waze/Google Maps na frente: lê a manobra a cada tanto (a distância no banner muda andando). */
        private const val NAV_POLL_MS = 1_500L

        /** Opção desligada, copiloto parado ou tela apagada. */
        private const val NAV_IDLE_MS = 5_000L

        /** Nenhum app de navegação na frente: só olha as janelas. */
        private const val NAV_NO_APP_MS = 2_500L
        private const val NAV_BUSY_MS = 300L
        private const val NAV_BUSY_TIMEOUT_MS = 8_000L

        /** Leitura do banner pela imagem no máximo a cada tanto (só quando o texto não traz a manobra). */
        private const val NAV_OCR_INTERVAL_MS = 2_500L

        /** Folga depois de uma leitura das ofertas pela imagem. */
        private const val NAV_OCR_GAP_MS = 500L

        /** Parte de cima da janela do app de navegação lida pela imagem (o banner da manobra). */
        private const val NAV_TOP_FRACTION = 0.42f

        /** Textos guardados de uma leitura sem manobra (Registro, para calibrar). */
        private const val NAV_SAMPLE = 14

        /**
         * Liga o log (Logcat, tag "MAppReader") do texto bruto lido de cada tela. Use para capturar
         * textos reais e transformá-los em casos de teste dos parsers. Deixe desligado no dia a dia.
         */
        @Volatile
        var debugCapture: Boolean = false
    }
}
