package br.com.mapp.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import br.com.mapp.core.accept.RateTone
import br.com.mapp.core.accept.RideRate
import br.com.mapp.core.accept.RideRates
import br.com.mapp.core.bubble.BubbleHide
import br.com.mapp.core.bubble.BubbleInfo
import br.com.mapp.core.bubble.BubbleLines
import br.com.mapp.core.bubble.BubbleSize
import br.com.mapp.core.bubble.BubbleStyle
import br.com.mapp.core.bubble.ColorBar
import br.com.mapp.core.bubble.SparkLevel
import br.com.mapp.core.bubble.SpinSpeed
import br.com.mapp.core.bubble.BubbleText
import br.com.mapp.core.bubble.BubbleTexts
import br.com.mapp.core.bubble.BubbleTone
import br.com.mapp.core.bubble.BubbleValues
import br.com.mapp.core.goal.DayGoal
import br.com.mapp.core.goal.FixedDayGoal
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.shift.ManualRide
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.sound.GoalSound
import br.com.mapp.core.sound.RideSound
import br.com.mapp.core.status.ReaderCheck
import br.com.mapp.reader.ReaderStatus
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ícone flutuante do copiloto (fica por cima da Uber/99/inDrive enquanto o copiloto está ativo).
 * Toque = abre o menu circular (botões redondos com ícone em volta do "M"); arraste = muda de lugar;
 * segurar 3 s parado (no "M" ou no ✕ do menu) = desliga o copiloto (anel vermelho enche).
 * A engrenagem do menu abre os **ajustes do próprio botão**: cores do fundo, do "M", do anel de
 * dentro (status) e do anel de fora (meta), velocidade do giro, som da meta batida, o aviso de
 * corrida iniciada (som e faíscas) e tamanho do botão e dos números em volta dele.
 * O 📋 abre as **Atividades**: no topo, **Corrida em andamento** (tarefa 11, 08/12/2026 — antes ficava
 * nos ajustes do botão), para encerrar à mão a corrida que o copiloto ainda vê aberta (✓ finalizada,
 * ✕ não aconteceu); embaixo, corrida atual e próxima, com os dados da notificação da corrida aceita.
 * Só mexe nas configurações do próprio MApp — nunca toca no app de corrida.
 */
class QuickBubbleView(
    private val host: OverlayHost,
    private val actions: Actions,
    scope: CoroutineScope,
) {
    interface Actions {
        fun toggleVoice()
        fun openApp()
        fun stopCopilot()

        // Jornada (▶/⏸ do menu circular)
        fun startShift()
        fun pauseShift()
        /** Segurar ▶/⏸ 3 s. false = não encerrou (corrida aberta: `ManualRide.endBlocked`). */
        fun endShift(): Boolean

        /** Corrida atual e próxima (menu Atividades). */
        fun activities(): RideActivities

        /** Corridas que o copiloto vê em andamento (seção "Corrida em andamento" das Atividades). */
        fun rideState(): ManualRide.State

        /** ✓ à mão: a corrida aberta mais antiga terminou (entra no ganho/lucro). */
        fun finishRide()

        /** ✕ à mão: a corrida aberta mais recente não aconteceu (sai da jornada; ex.: +1 sem querer). */
        fun cancelRide()

        /** Marca um pin no local atual (zona para desenhar depois no editor). */
        fun markPin(type: ZoneType)

        /** Aviso na tela por [durationMs] (explica o "!" do ícone). */
        fun notice(message: String, durationMs: Long)
    }

    private val context: Context = host.context
    private val windowManager: WindowManager = host.windowManager
    private val prefs = OverlayPrefs.of(context)
    private val density = context.resources.displayMetrics.density

    private var bubbleAttached = false
    private var panelAttached = false
    /** MApp aberto na frente: o "M" e os números em volta ficam escondidos ([setAppOpen]). */
    private var hiddenForApp = false
    private var reader: ReaderStatus.Snapshot = ReaderStatus.Snapshot()
    private var shift: Shift? = null

    /** Aparência salva do botão (painel ⚙). */
    private var style: BubbleStyle = OverlayPrefs.bubbleStyle(context)
    /** O que está na tela agora: igual a [style], ou a prévia enquanto o dedo arrasta uma barra. */
    private var shown: BubbleStyle = style
    private var confirmReset = false
    private var soundPlayer: GreatSoundPlayer? = null

    /** Lado do botão em px e escala dos números em volta ([BubbleSize], barras do painel ⚙). */
    private var sizePx = dp(BubbleSize.iconDp(style.iconSize))
    private var labelScale = BubbleSize.textScale(style.textSize)
    /** Altura de cada linha dos números em volta do "M". */
    private var labelLine = dp(LABEL_LINE_DP)

    // ------------------------------------------------------------------ bolha

    private val bubble = LogoBubble(context, ringBg = RING_BG).apply {
        contentDescription = "MApp – toque abre o menu, segure 3 segundos para desligar"
        elevation = dp(6).toFloat()
        isClickable = true
        setOnClickListener { onBubbleTap() }
    }

    private val bubbleParams = WindowManager.LayoutParams(
        sizePx,
        sizePx,
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.getInt(OverlayPrefs.KEY_BUBBLE_X, context.resources.displayMetrics.widthPixels - sizePx - dp(4))
        y = prefs.getInt(OverlayPrefs.KEY_BUBBLE_Y, (context.resources.displayMetrics.heightPixels * 0.45).toInt())
        title = "MApp – ícone"
    }

    /** Faíscas em volta do botão quando a corrida começa (janela própria, só durante o efeito). */
    private val sparks = SparkOverlay(host)

    // ------------------------------------------------------------------ textos do dia (em volta do "M")

    /**
     * Números do dia junto ao "M" (mesma conta de Ganhos e gastos → Hoje) e a meta diária; [net] =
     * lucro líquido, que enche o anel da meta. O que aparece em cada linha é escolhido no painel ⚙
     * ([BubbleStyle.lines]).
     */
    data class DayInfo(
        val km: Double,
        val carCost: Double,
        val gross: Double,
        val net: Double,
        val goal: Double?,
        val hasData: Boolean,
        val rides: Int = 0,
        val perKm: Double? = null,
        val perHour: Double? = null,
        /** Custo fixo que o dia já descontou (% das corridas + lucro acima da meta): enche o anel do fixo. */
        val fixedPaid: Double = 0.0,
        /** Meta de custo fixo do dia (`FixedToday.dayGoal`); null = sem custo fixo a pagar (sem anel). */
        val fixedGoal: Double? = null,
    )

    private var day: DayInfo? = null
    /** Taxas de aceitação e cancelamento da Uber (`core/accept/RideRates`), contadas pelo copiloto. */
    private var acceptance: RideRate? = null
    private var cancellation: RideRate? = null
    private var labelsAttached = false
    /** Linhas em cima do "M", da colada no botão para fora. */
    private val topLabels = List(BubbleLines.SLOTS) { dayLabel(DAY_KM) }
    /** Linhas embaixo do "M", da colada no botão para fora. */
    private val bottomLabels = List(BubbleLines.SLOTS) { dayLabel(DAY_GROSS) }

    /**
     * Textos centralizados com o "M": até 3 linhas em cima e 3 embaixo, com o que foi escolhido no painel
     * ⚙ (km, custo, bruto, líquido, meta, aceitação, cancelamento...). Contorno preto para ler em fundo
     * claro; sem fundo e não recebe toques.
     */
    private val labelsRoot = FrameLayout(context).apply {
        (topLabels + bottomLabels).forEach {
            addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(LABEL_LINE_DP)))
        }
        visibility = View.GONE
    }

    private val labelsParams = WindowManager.LayoutParams(
        dp(LABEL_WIDTH_DP),
        dp(2 * BubbleLines.SLOTS * LABEL_LINE_DP) + sizePx,
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "MApp – resumo do dia"
    }

    // ------------------------------------------------------------------ menu circular

    private var radialAttached = false
    private val shiftButton = roundButton(NeonIcon.Kind.PLAY, NEON_YELLOW, "Jornada") { onShiftTap() }
    private val activitiesButton = roundButton(NeonIcon.Kind.LIST, NEON_CYAN, "Atividades: corrida atual e próxima") {
        closeRadial(); openActivities()
    }
    private val settingsButton = roundButton(NeonIcon.Kind.GEAR, NEON_GREEN, "Ajustes do botão (cores, giro e som)") {
        closeRadial(); openPanel()
    }
    private val voiceRound = roundButton(NeonIcon.Kind.VOICE_ON, NEON_PURPLE, "Voz") {
        actions.toggleVoice(); refreshVoice()
    }
    private val homeButton = roundButton(NeonIcon.Kind.HOME, NEON_BLUE, "Abrir MApp") {
        closeRadial(); actions.openApp()
    }
    private val pinButton = roundButton(NeonIcon.Kind.PIN, NEON_ORANGE, "Marcar este local (zona para desenhar depois)") {
        showPinChoices()
    }
    /** Ordem de cima para baixo no arco; o 📍 fica no meio (mais fácil de alcançar). */
    private val radialItems = listOf(settingsButton, shiftButton, activitiesButton, pinButton, voiceRound, homeButton)

    /** 2º passo do 📍: escolher o tipo. Um toque marca e fecha. */
    private val pinChoices = listOf(
        Triple(NeonIcon.Kind.WARNING, NEON_RED, ZoneType.DANGER),
        Triple(NeonIcon.Kind.FLAME, NEON_GREEN, ZoneType.HIGH_DEMAND),
        Triple(NeonIcon.Kind.STAR, NEON_BLUE, ZoneType.CUSTOM),
    ).map { (kind, color, type) ->
        roundButton(kind, color, "Marcar: ${type.label}") { closeRadial(); actions.markPin(type) }
    }
    private var radialOnRight = true
    /** ✕ no lugar do "M": toque fecha o menu; segurar 3 s desliga o copiloto (igual ao "M"). */
    private val closeButton = roundButton(
        NeonIcon.Kind.CLOSE, WHITE, "Fechar menu (segure 3 segundos para desligar o copiloto)", sizeDp = BubbleSize.BASE_ICON_DP,
    ) { closeRadial() }

    @SuppressLint("ClickableViewAccessibility")
    private val radialRoot = FrameLayout(context).apply {
        (radialItems + pinChoices).forEach { addView(it, FrameLayout.LayoutParams(dp(ITEM_DP), dp(ITEM_DP))) }
        addView(closeButton, FrameLayout.LayoutParams(sizePx, sizePx))
        // Toque fora dos botões (ou fora da janela) fecha o menu.
        setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE || e.actionMasked == MotionEvent.ACTION_UP) {
                closeRadial(); true
            } else e.actionMasked == MotionEvent.ACTION_DOWN
        }
    }

    private val radialParams = WindowManager.LayoutParams(
        dp(RADIAL_SIZE_DP),
        dp(RADIAL_SIZE_DP),
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "MApp – menu"
    }

    // ---- Segurar 3 s: ▶/⏸ encerra a jornada; "M" (ou ✕ do menu) desliga o copiloto
    private val shiftHold = HoldToConfirm(shiftButton, NEON_RED, 4f * density, HOLD_MS, graceMs = 0L) {
        // Corrida aberta: não encerra e abre as Atividades, onde o ✓/✕ fecha a corrida.
        if (!actions.endShift()) { closeRadial(); openActivities() }
    }
    /** O anel do "M" só aparece depois de um instante: toque normal não pisca vermelho. */
    private val bubbleHold = HoldToConfirm(bubble, NEON_RED, 4f * density, HOLD_MS, graceMs = HOLD_GRACE_MS) {
        closePanel()
        actions.stopCopilot()
    }
    private val closeHold = HoldToConfirm(closeButton, NEON_RED, 4f * density, HOLD_MS, graceMs = HOLD_GRACE_MS) {
        closeRadial()
        actions.stopCopilot()
    }

    // ------------------------------------------------------------------ painel: ajustes do próprio botão

    /** Prévias no topo do painel: sem corrida com a meta enchendo; em corrida com a meta batida (girando). */
    private val previewIdle = LogoBubble(context, ringBg = RING_BG).apply { setGoal(PREVIEW_GOAL, false); setFixed(PREVIEW_FIXED, false) }
    private val previewRide = LogoBubble(context, ringBg = RING_BG).apply {
        thickRing = true; riding = true; setGoal(1f, true); setFixed(1f, true)
    }

    /** Barra ligada a um campo do estilo: [read] = posição salva na barra. */
    private class Bound(val view: StyleBarView, val read: (BubbleStyle) -> Double)

    private val backgroundBar = bar(StyleBarView.Kind.BACKGROUND, { ColorBar.fractionOf(it.background) }) { s, f ->
        s.copy(background = ColorBar.backgroundAt(f))
    }
    private val logoStartBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.logoStart) }) { s, f ->
        s.copy(logoStart = ColorBar.colorAt(f))
    }
    private val logoEndBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.logoEnd) }) { s, f ->
        s.copy(logoEnd = ColorBar.colorAt(f))
    }
    private val idleBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.idleRing) }) { s, f ->
        s.copy(idleRing = ColorBar.colorAt(f))
    }
    private val rideBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.rideRing) }) { s, f ->
        s.copy(rideRing = ColorBar.colorAt(f))
    }
    private val goalStartBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.goalStart) }) { s, f ->
        s.copy(goalStart = ColorBar.colorAt(f))
    }
    private val goalEndBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.goalEnd) }) { s, f ->
        s.copy(goalEnd = ColorBar.colorAt(f))
    }
    private val spinBar = bar(StyleBarView.Kind.SPEED, { SpinSpeed.fractionOf(it.spinSeconds) }, steps = SpinSpeed.STEPS.size) { s, f ->
        s.copy(spinSeconds = SpinSpeed.secondsAt(f))
    }
    private val fixedStartBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.fixedStart) }) { s, f ->
        s.copy(fixedStart = ColorBar.colorAt(f))
    }
    private val fixedEndBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.fixedEnd) }) { s, f ->
        s.copy(fixedEnd = ColorBar.colorAt(f))
    }
    private val fixedSpinBar = bar(
        StyleBarView.Kind.SPEED, { SpinSpeed.fractionOf(it.fixedSpinSeconds) }, steps = SpinSpeed.STEPS.size,
    ) { s, f -> s.copy(fixedSpinSeconds = SpinSpeed.secondsAt(f)) }
    private val iconSizeBar = bar(
        StyleBarView.Kind.SPEED, { BubbleSize.fractionOf(BubbleSize.ICON_STEPS, it.iconSize) }, steps = BubbleSize.ICON_STEPS.size,
    ) { s, f -> s.copy(iconSize = BubbleSize.percentAt(BubbleSize.ICON_STEPS, f)) }
    private val textSizeBar = bar(
        StyleBarView.Kind.SPEED, { BubbleSize.fractionOf(BubbleSize.TEXT_STEPS, it.textSize) }, steps = BubbleSize.TEXT_STEPS.size,
    ) { s, f -> s.copy(textSize = BubbleSize.percentAt(BubbleSize.TEXT_STEPS, f)) }
    private val pinSizeBar = bar(
        StyleBarView.Kind.SPEED, { BubbleSize.fractionOf(BubbleSize.PIN_STEPS, it.pinSize) }, steps = BubbleSize.PIN_STEPS.size,
    ) { s, f -> s.copy(pinSize = BubbleSize.percentAt(BubbleSize.PIN_STEPS, f)) }
    private val arrowSizeBar = bar(
        StyleBarView.Kind.SPEED, { BubbleSize.fractionOf(BubbleSize.ARROW_STEPS, it.arrowSize) }, steps = BubbleSize.ARROW_STEPS.size,
    ) { s, f -> s.copy(arrowSize = BubbleSize.percentAt(BubbleSize.ARROW_STEPS, f)) }
    /** Cor da seta: sem cor escolhida a barra mostra o começo do "M" (a seta acompanha o gradiente). */
    private val arrowColorBar = bar(StyleBarView.Kind.COLOR, { ColorBar.fractionOf(it.arrowColor ?: it.logoStart) }) { s, f ->
        s.copy(arrowColor = ColorBar.colorAt(f))
    }
    private val bars = listOf(
        backgroundBar, logoStartBar, logoEndBar, arrowColorBar, idleBar, rideBar, goalStartBar, goalEndBar, spinBar,
        fixedStartBar, fixedEndBar, fixedSpinBar, iconSizeBar, textSizeBar, pinSizeBar, arrowSizeBar,
    )
    private val spinLabel = text(12f, color = WHITE)
    private val fixedSpinLabel = text(12f, color = WHITE)
    private val iconSizeLabel = text(12f, color = WHITE)
    private val textSizeLabel = text(12f, color = WHITE)
    private val pinSizeLabel = text(12f, color = WHITE)
    private val arrowSizeLabel = text(12f, color = WHITE)

    /** Um botão por som; tocar escolhe e já toca para ouvir. */
    private val soundChips = GoalSound.entries.associateWith { sound ->
        button(sound.label) {
            commitStyle(style.copy(goalSound = sound))
            playGoal(sound)
        }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    }
    /** Força do efeito que sai do botão quando a corrida começa. */
    private val sparkChips = SparkLevel.entries.associateWith { level ->
        button(level.label) {
            commitStyle(style.copy(sparkLevel = level))
            celebrateRideStart()
        }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    }

    /** Som quando o custo fixo do dia fica pago; tocar escolhe e já toca para ouvir. */
    private val fixedSoundChips = GoalSound.entries.associateWith { sound ->
        button(sound.label) {
            commitStyle(style.copy(fixedSound = sound))
            playGoal(sound)
        }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    }

    /** Anel do custo fixo do dia: mostrar (true) ou esconder (false). */
    private val fixedChips = listOf(true to "Mostrar", false to "Esconder").associate { (on, label) ->
        on to button(label) { commitStyle(style.copy(fixedRing = on)) }
            .apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    }

    /** Números em volta do "M": mostrar (true) ou esconder (false). */
    private val textChips = listOf(true to "Mostrar", false to "Esconder").associate { (on, label) ->
        on to button(label) { commitStyle(style.copy(showTexts = on)) }
            .apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    }

    /** Linhas em volta do "M", arrastando como no Card. */
    private val linesEditor = BubbleLinesEditor(context) { lines -> commitStyle(style.copy(lines = lines)) }

    private val valueBox = section("INFORMAÇÕES EM VOLTA DO M").apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(true, false).forEachIndexed { i, on ->
                addView(
                    textChips.getValue(on),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) },
                )
            }
        }, fullWidth(6))
        addView(text(11f, color = SECONDARY).apply {
            text = "Esconder tira os textos; o anel da meta continua no botão. Bruto = tudo o que entrou no dia. " +
                "Líquido = o que sobra depois do desgaste dos km, dos custos fixos e dos gastos lançados (o do anel da meta)."
        }, fullWidth(4))
        addView(linesEditor.view, fullWidth(10))
    }

    // ------------------------------------------------------------------ taxas da Uber

    private val acceptLabel = text(13f, color = WHITE, bold = true)
    private val acceptDetail = text(11f, color = SECONDARY)
    private val cancelLabel = text(13f, color = WHITE, bold = true)
    private val cancelDetail = text(11f, color = SECONDARY)
    private val acceptMinLabel = text(12f, color = WHITE)
    private val cancelMaxLabel = text(12f, color = WHITE)

    private val acceptMinBar = StyleBarView(
        context, StyleBarView.Kind.SPEED, RideRates.ACCEPT_MIN_STEPS.size,
        onChange = { f -> showLimits(stepAt(RideRates.ACCEPT_MIN_STEPS, f), OverlayPrefs.cancelMax(context)) },
        onCommit = { f -> OverlayPrefs.setAcceptMin(context, stepAt(RideRates.ACCEPT_MIN_STEPS, f)); bindRates() },
    )
    private val cancelMaxBar = StyleBarView(
        context, StyleBarView.Kind.SPEED, RideRates.CANCEL_MAX_STEPS.size,
        onChange = { f -> showLimits(OverlayPrefs.acceptMin(context), stepAt(RideRates.CANCEL_MAX_STEPS, f)) },
        onCommit = { f -> OverlayPrefs.setCancelMax(context, stepAt(RideRates.CANCEL_MAX_STEPS, f)); bindRates() },
    )

    private val ratesBox = section("TAXAS DA UBER").apply {
        addView(acceptLabel, fullWidth(6))
        addView(acceptDetail, fullWidth(2))
        addView(cancelLabel, fullWidth(8))
        addView(cancelDetail, fullWidth(2))
        addView(acceptMinLabel, fullWidth(10))
        addView(acceptMinBar, fullWidth(2))
        addView(cancelMaxLabel, fullWidth(10))
        addView(cancelMaxBar, fullWidth(2))
        addView(text(11f, color = SECONDARY).apply {
            text = "Aceitação = das últimas 100 ofertas exclusivas da Uber (com o selo \"Exclusivo\" no Card), quantas " +
                "você aceitou (recusar ou deixar expirar conta contra; oferta sem o selo e Radar de viagens não contam). Cancelamento = das últimas 100 aceitas, quantas foram canceladas " +
                "depois do aceite (cancelamento do passageiro fica entre as aceitas sem contar). Para ficar igual ao " +
                "app da Uber, abra na Uber a página de detalhes de cada taxa (Menu → sua foto → toque na taxa): o MApp " +
                "lê as contagens (aceitas, recusadas, canceladas e as últimas 10) e conta a partir delas — quando as " +
                "últimas que ele viu batem com as da Uber, ele sabe até qual sai da conta a cada corrida nova. " +
                "Quando uma busca é cancelada, o MApp pergunta " +
                "quem cancelou: só o seu conta (sem resposta em 2 min, conta como seu). Se a Uber mostrar na tela " +
                "que a corrida foi cancelada, já fica como do passageiro. Uber Pro: aceitação mínima de " +
                "20% a 60% conforme a cidade; cancelamento máximo de 10% (15% no Ouro)."
        }, fullWidth(8))
    }

    /** Som do aviso de corrida iniciada; tocar escolhe e já toca com o efeito, para ver e ouvir. */
    private val rideChips = RideSound.entries.associateWith { sound ->
        button(sound.label) {
            commitStyle(style.copy(rideSound = sound))
            playRide(sound)
            celebrateRideStart()
        }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    }

    private val resetButton = button("Restaurar padrão") { onResetTapped() }

    // ------------------------------------------------------------------ corrida em andamento (encerrar à mão)

    private val rideStateTitle = text(13f, color = WHITE, bold = true)
    private val rideStateHint = text(11f, color = SECONDARY)
    private val finishRideButton: TextView = button("✓ Finalizada") { onRideButton(finishConfirm) }
        .apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
    private val cancelRideButton: TextView = button("✕ Não aconteceu") { onRideButton(cancelConfirm) }
        .apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }

    /** 2 toques para encerrar: o 1º pede "Confirmar?" (ninguém encerra corrida sem querer). */
    private val finishConfirm: Confirm = Confirm(finishRideButton, "✓ Finalizada") {
        actions.finishRide()
        refreshActivities()
    }
    private val cancelConfirm: Confirm = Confirm(cancelRideButton, "✕ Não aconteceu") {
        actions.cancelRide()
        refreshActivities()
    }

    private val tripBox = section("CORRIDA EM ANDAMENTO").apply {
        addView(rideStateTitle, fullWidth(6))
        addView(rideStateHint, fullWidth(2))
        addView(row(finishRideButton, cancelRideButton, labelWeight = false), fullWidth(8))
        addView(text(11f, color = SECONDARY).apply {
            text = "Para quando o MApp não viu o fim da corrida. ✓ soma o valor no ganho e no lucro do dia. " +
                "✕ tira a corrida da jornada — use quando ela não aconteceu. Toque duas vezes para confirmar."
        }, fullWidth(6))
    }

    private val previewRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        listOf(previewIdle to "Sem corrida · meta 60% · fixo 35%", previewRide to "Em corrida · metas completas").forEachIndexed { i, (view, caption) ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(view, LinearLayout.LayoutParams(dp(PREVIEW_DP), dp(PREVIEW_DP)))
                addView(text(11f, color = SECONDARY).apply { text = caption; gravity = Gravity.CENTER })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(6) })
        }
    }

    private val soundBox = section("SOM DA META BATIDA").apply {
        GoalSound.entries.chunked(3).forEach { rowSounds ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                rowSounds.forEachIndexed { i, sound ->
                    addView(
                        soundChips.getValue(sound),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) },
                    )
                }
            }, fullWidth(6))
        }
        addView(button("▶ Testar som") { playGoal(style.goalSound) }, fullWidth(6))
    }

    /** Anel mais de fora: custo fixo do dia (mostrar, cores, giro e som quando completa). */
    private val fixedBox = section("ANEL MAIS DE FORA · CUSTO FIXO DO DIA").apply {
        addView(text(11f, color = SECONDARY).apply {
            text = "Enche com o custo fixo que o dia já descontou (% das corridas + lucro acima da meta da semana). " +
                "Meta de hoje = o que falta pagar no mês ÷ dias rodados que faltam."
        }, fullWidth(2))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(true, false).forEachIndexed { i, on ->
                addView(
                    fixedChips.getValue(on),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) },
                )
            }
        }, fullWidth(6))
        labeled("Começo", fixedStartBar)
        labeled("Fim", fixedEndBar)
        addView(fixedSpinLabel, fullWidth(10))
        addView(fixedSpinBar.view, fullWidth(2))
        addView(text(12f, color = WHITE).apply { text = "Som quando o fixo do dia fica pago" }, fullWidth(10))
        GoalSound.entries.chunked(3).forEach { rowSounds ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                rowSounds.forEachIndexed { i, sound ->
                    addView(
                        fixedSoundChips.getValue(sound),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) },
                    )
                }
            }, fullWidth(4))
        }
        addView(button("▶ Testar som") { playGoal(style.fixedSound) }, fullWidth(6))
    }

    private val rideBox = section("AO INICIAR A CORRIDA").apply {
        addView(text(11f, color = SECONDARY).apply {
            text = "Quando a corrida começa (indo buscar o passageiro): faíscas saindo do botão e um aviso sonoro."
        }, fullWidth(2))
        addView(text(12f, color = WHITE).apply { text = "Efeito" }, fullWidth(8))
        SparkLevel.entries.chunked(2).forEach { row ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                row.forEachIndexed { i, level ->
                    addView(
                        sparkChips.getValue(level),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) },
                    )
                }
            }, fullWidth(4))
        }
        addView(text(12f, color = WHITE).apply { text = "Som" }, fullWidth(10))
        RideSound.entries.chunked(3).forEach { row ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                row.forEachIndexed { i, sound ->
                    addView(
                        rideChips.getValue(sound),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) },
                    )
                }
            }, fullWidth(4))
        }
        addView(button("▶ Testar aviso") { playRide(style.rideSound); celebrateRideStart() }, fullWidth(6))
    }

    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))

        addView(text(12f, color = SECONDARY).apply { text = "MApp ${ReaderStatus.versionOf(context)} · AJUSTES DO BOTÃO" })
        addView(previewRow, fullWidth(8))
        addView(valueBox, fullWidth(8))
        addView(ratesBox, fullWidth(8))
        addView(section("TAMANHO").apply {
            addView(iconSizeLabel, fullWidth(8))
            addView(iconSizeBar.view, fullWidth(2))
            addView(textSizeLabel, fullWidth(10))
            addView(textSizeBar.view, fullWidth(2))
            addView(pinSizeLabel, fullWidth(10))
            addView(pinSizeBar.view, fullWidth(2))
            addView(arrowSizeLabel, fullWidth(10))
            addView(arrowSizeBar.view, fullWidth(2))
            addView(text(11f, color = SECONDARY).apply {
                text = "Ícone e texto: veja no botão ao lado. Pin e seta (só aparecem em corrida): veja na prévia \"Em corrida\"."
            }, fullWidth(4))
        }, fullWidth(8))
        addView(section("BOTÃO").apply {
            labeled("Fundo", backgroundBar)
            labeled("Letra M · partida", logoStartBar)
            labeled("Letra M · chegada", logoEndBar)
            labeled("Seta (carro, em corrida)", arrowColorBar)
            addView(text(11f, color = SECONDARY).apply {
                text = "Sem mexer, a seta acompanha as cores do M. Restaurar padrão volta a isso."
            }, fullWidth(4))
        }, fullWidth(8))
        addView(section("ANEL DE DENTRO · STATUS").apply {
            labeled("Ligado, sem corrida", idleBar)
            labeled("Em corrida", rideBar)
            addView(text(11f, color = SECONDARY).apply { text = "Leitor desligado continua cinza com \"!\"" }, fullWidth(4))
        }, fullWidth(8))
        addView(section("ANEL DE FORA · META DE LUCRO DO DIA").apply {
            labeled("Começo", goalStartBar)
            labeled("Fim", goalEndBar)
            addView(spinLabel, fullWidth(10))
            addView(spinBar.view, fullWidth(2))
        }, fullWidth(8))
        addView(fixedBox, fullWidth(8))
        addView(rideBox, fullWidth(8))
        addView(soundBox, fullWidth(8))
        addView(row(resetButton, button("Fechar") { closePanel() }, labelWeight = false), fullWidth(8))
    }

    /** Painel rolável: passa da altura da tela em celular pequeno. */
    private val panelRoot = ScrollView(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(PANEL_BG)
        }
        elevation = dp(8).toFloat()
        isVerticalScrollBarEnabled = true
        addView(panel, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Toque fora do painel fecha o painel.
        setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { closePanel(); true } else false
        }
    }

    private val panelParams = WindowManager.LayoutParams(
        0,
        WindowManager.LayoutParams.WRAP_CONTENT,
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "MApp – ajustes do botão"
    }

    // ------------------------------------------------------------------ Atividades (corrida atual e próxima)

    private var activitiesAttached = false
    private val activities = ActivitiesView(host, scope, onChanged = { remeasureActivities() }) { closeActivities() }

    private val activitiesRoot = ScrollView(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(PANEL_BG)
        }
        elevation = dp(8).toFloat()
        isVerticalScrollBarEnabled = true
        // Corrida em andamento no topo das Atividades (tarefa 11), logo abaixo do título.
        activities.root.addView(tripBox, 1, fullWidth(8))
        addView(activities.root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Toque fora fecha (o toque na tela cheia do mapa/foto não conta: ela volta para cá).
        setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && !activities.isFullscreen) { closeActivities(); true } else false
        }
    }

    private val activitiesParams = WindowManager.LayoutParams(
        0,
        WindowManager.LayoutParams.WRAP_CONTENT,
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "MApp – atividades"
    }

    init {
        installDrag()
        installHold(shiftButton, shiftHold) { shift != null } // sem jornada não há o que encerrar
        installHold(closeButton, closeHold) { true }
        layoutLabels()
        showStyle(style)
    }

    // ------------------------------------------------------------------ API

    fun show() {
        if (bubbleAttached) return
        glueToEdge()
        clampBubble()
        try {
            windowManager.addView(bubble, bubbleParams)
            bubbleAttached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível mostrar o ícone (permissão de sobreposição?)", e)
            return
        }
        placeLabels()
        try {
            windowManager.addView(labelsRoot, labelsParams)
            labelsAttached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível mostrar o resumo do dia", e)
        }
        bindDay()
    }

    /**
     * MApp aberto na frente (pedido do dono, 06/12/2026, como o ícone da Uber): o "M" e os números em volta
     * somem com zoom para dentro e o ícone para de receber toques (menu, painel e Atividades fecham); ao sair
     * do app voltam com zoom para fora, passando um pouco do tamanho. [animate] = false aplica na hora (ícone
     * criado com o app já aberto). O tempo de cada parte está em [BubbleHide].
     */
    fun setAppOpen(open: Boolean, animate: Boolean = true) {
        if (hiddenForApp == open) return
        hiddenForApp = open
        val views = listOf<View>(bubble, labelsRoot)
        views.forEach { it.animate().cancel() }
        setTouchable(!open)
        val run = animate && bubbleAttached
        if (open) {
            closeRadial()
            closePanel()
            closeActivities()
            bubbleHold.cancel()
            if (!run) {
                views.forEach { it.scaleX = 0f; it.scaleY = 0f; it.alpha = 0f }
                bubble.visibility = View.INVISIBLE
                return
            }
            views.forEach { v ->
                v.animate().scaleX(0f).scaleY(0f).alpha(0f)
                    .setStartDelay(0L).setDuration(BubbleHide.HIDE_MS).setInterpolator(AccelerateInterpolator())
                    .apply { if (v === bubble) withEndAction { if (hiddenForApp) bubble.visibility = View.INVISIBLE } }
                    .start()
            }
        } else {
            bubble.visibility = View.VISIBLE
            if (!run) {
                views.forEach { it.scaleX = 1f; it.scaleY = 1f; it.alpha = 1f }
                return
            }
            views.forEach { v ->
                v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setStartDelay(if (v === bubble) 0L else BubbleHide.LABELS_DELAY_MS)
                    .setDuration(BubbleHide.SHOW_MS)
                    .setInterpolator(OvershootInterpolator(BubbleHide.OVERSHOOT))
                    .start()
            }
        }
    }

    /** Escondido com o app aberto, a janela do "M" deixa o toque passar para a tela do MApp embaixo dela. */
    private fun setTouchable(touchable: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (touchable) bubbleParams.flags and flag.inv() else bubbleParams.flags or flag
        if (flags == bubbleParams.flags) return
        bubbleParams.flags = flags
        if (!bubbleAttached) return
        try { windowManager.updateViewLayout(bubble, bubbleParams) } catch (e: Exception) { Log.w(TAG, "Falha ao trocar o toque do ícone", e) }
    }

    /** Números e meta do dia; null = esconde os textos e o anel da meta. */
    fun updateDay(info: DayInfo?) {
        day = info
        bindDay()
    }

    fun updateReader(snapshot: ReaderStatus.Snapshot) {
        val wasConnected = reader.connected
        reader = snapshot
        if (wasConnected != snapshot.connected) paintBubble()
    }

    /** Jornada atual (null = nenhuma): botão ▶/⏸ do menu e cor/espessura do anel. */
    fun updateShift(current: Shift?) {
        shift = current
        bindRadial()
        paintBubble()
        refreshRideState()
    }

    /** Corrida aceita em andamento pelo acompanhamento do aceite (vale também sem jornada aberta). */
    fun updateRide(open: Boolean) {
        if (rideOpen == open) return
        rideOpen = open
        paintBubble()
        refreshRideState()
    }

    /** Atividades abertas: a seção "Corrida em andamento" acompanha a jornada e o acompanhamento do aceite. */
    private fun refreshRideState() {
        if (!activitiesAttached) return
        bindRideState()
        remeasureActivities()
    }

    private var rideOpen = false

    /**
     * Corrida começando (indo buscar o passageiro): faíscas saindo do botão, na força escolhida nos
     * ajustes ([BubbleStyle.sparkLevel]; desligado não faz nada). O som é tocado por quem chama.
     */
    fun celebrateRideStart() {
        if (!bubbleAttached || hiddenForApp) return
        sparks.burst(style, bubbleParams.x + sizePx / 2, bubbleParams.y + sizePx / 2, sizePx)
    }

    /** Corridas mudaram (aceita, terminou, endereço localizado): atualiza o menu Atividades aberto. */
    fun refreshActivities() {
        if (!activitiesAttached) return
        bindRideState()
        activities.bind(actions.activities(), activitiesParams.width)
        remeasureActivities()
    }

    fun destroy() {
        closeRadial()
        closePanel()
        closeActivities()
        activities.destroy()
        sparks.destroy()
        soundPlayer?.stop()
        soundPlayer = null
        if (labelsAttached) {
            try { windowManager.removeViewImmediate(labelsRoot) } catch (e: Exception) { Log.w(TAG, "Falha ao remover resumo", e) }
            labelsAttached = false
        }
        if (bubbleAttached) {
            try { windowManager.removeViewImmediate(bubble) } catch (e: Exception) { Log.w(TAG, "Falha ao remover ícone", e) }
            bubbleAttached = false
        }
    }

    // ------------------------------------------------------------------ menu circular

    private fun onBubbleTap() = when {
        panelAttached -> closePanel()
        activitiesAttached -> closeActivities()
        radialAttached -> closeRadial()
        else -> {
            explainWarning()
            openRadial()
        }
    }

    /** Com o "!" cinza, o toque no "M" diz o que está errado e como resolver (o mesmo texto da tela inicial). */
    private fun explainWarning() {
        if (reader.connected) return
        val text = ReaderCheck.notice(ReaderStatus.problem(context, reader)) ?: return
        actions.notice(text, WARNING_MS)
    }

    private fun onShiftTap() {
        val s = shift
        if (s == null || s.paused) actions.startShift() else actions.pauseShift()
    }

    /**
     * Abre os botões em meia-lua ao redor do "M", virados para o meio da tela.
     * Perto do topo/rodapé o "M" desliza o necessário para o arco caber na tela.
     */
    private fun openRadial() {
        if (radialAttached) return
        refreshVoice()
        bindRadial()
        val dm = context.resources.displayMetrics
        val size = dp(RADIAL_SIZE_DP)
        val half = size / 2
        val bubbleHalf = sizePx / 2
        val reach = dp(RADIUS_DP + ITEM_DP / 2 + 4)
        val minY = reach - bubbleHalf
        val maxY = dm.heightPixels - reach - bubbleHalf
        if (minY <= maxY && bubbleParams.y !in minY..maxY) {
            bubbleParams.y = bubbleParams.y.coerceIn(minY, maxY)
            updateBubble()
        }
        val cx = bubbleParams.x + bubbleHalf
        val cy = bubbleParams.y + bubbleHalf
        radialParams.x = cx - half
        radialParams.y = cy - half

        radialOnRight = cx > dm.widthPixels / 2
        radialItems.forEach { it.visibility = View.VISIBLE }
        pinChoices.forEach { it.visibility = View.GONE }
        placeOnArc(radialItems, ARC_DEG)
        // ✕ do tamanho do "M" e no mesmo lugar (segurar nele desliga, como no "M").
        (closeButton.layoutParams as FrameLayout.LayoutParams).apply {
            width = sizePx
            height = sizePx
            leftMargin = half - sizePx / 2
            topMargin = half - sizePx / 2
        }
        val pad = sizePx * 26 / 100
        closeButton.setPadding(pad, pad, pad, pad)
        try {
            windowManager.addView(radialRoot, radialParams)
            radialAttached = true
            animateRadial(radialItems)
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível abrir o menu", e)
        }
    }

    /** Distribui [items] num arco de [arcDeg] graus virado para o meio da tela. */
    private fun placeOnArc(items: List<View>, arcDeg: Double) {
        val half = dp(RADIAL_SIZE_DP) / 2
        val n = items.size
        val step = if (n > 1) arcDeg / (n - 1) else 0.0
        val radius = dp(RADIUS_DP)
        items.forEachIndexed { i, v ->
            // y cresce para baixo: 270° = cima, 90° = baixo, 180° = esquerda, 0° = direita.
            val deg = if (radialOnRight) 180.0 + arcDeg / 2 - i * step else -arcDeg / 2 + i * step
            val rad = Math.toRadians(deg)
            val lp = v.layoutParams as FrameLayout.LayoutParams
            lp.leftMargin = half + (radius * cos(rad)).toInt() - dp(ITEM_DP) / 2
            lp.topMargin = half + (radius * sin(rad)).toInt() - dp(ITEM_DP) / 2
            v.layoutParams = lp
        }
    }

    /** 📍 tocado: o arco troca para os 3 tipos de zona (⚠ perigo, 🔥 demanda, ★ outro). */
    private fun showPinChoices() {
        if (!radialAttached) return
        radialItems.forEach {
            // Animação de abertura cortada no meio não pode deixar o botão apagado na próxima vez.
            it.animate().cancel()
            it.alpha = 1f; it.scaleX = 1f; it.scaleY = 1f; it.translationX = 0f; it.translationY = 0f
            it.visibility = View.GONE
        }
        pinChoices.forEach { it.visibility = View.VISIBLE; it.alpha = 1f }
        placeOnArc(pinChoices, PIN_ARC_DEG)
        animateRadial(pinChoices)
    }

    /** Botões saem do centro para a posição final. */
    private fun animateRadial(items: List<View>) {
        val half = dp(RADIAL_SIZE_DP) / 2f
        items.forEachIndexed { i, v ->
            val lp = v.layoutParams as FrameLayout.LayoutParams
            v.translationX = half - (lp.leftMargin + dp(ITEM_DP) / 2f)
            v.translationY = half - (lp.topMargin + dp(ITEM_DP) / 2f)
            val targetAlpha = v.alpha
            v.scaleX = 0.3f; v.scaleY = 0.3f; v.alpha = 0f
            v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(targetAlpha)
                .setStartDelay(i * 18L).setDuration(170L).start()
        }
    }

    private fun closeRadial() {
        shiftHold.cancel()
        closeHold.cancel()
        if (!radialAttached) return
        try { windowManager.removeViewImmediate(radialRoot) } catch (e: Exception) { Log.w(TAG, "Falha ao fechar menu", e) }
        radialAttached = false
    }

    private fun bindRadial() {
        val s = shift
        val running = s != null && !s.paused
        shiftButton.setImageDrawable(NeonIcon(if (running) NeonIcon.Kind.PAUSE else NeonIcon.Kind.PLAY, NEON_YELLOW))
        shiftButton.contentDescription = when {
            s == null -> "Iniciar jornada"
            running -> "Pausar jornada (segure 3 segundos para encerrar)"
            else -> "Continuar jornada (segure 3 segundos para encerrar)"
        }
        val voiceOn = OverlayPrefs.isVoiceEnabled(context)
        voiceRound.setImageDrawable(NeonIcon(if (voiceOn) NeonIcon.Kind.VOICE_ON else NeonIcon.Kind.VOICE_OFF, NEON_PURPLE))
        voiceRound.contentDescription = if (voiceOn) "Voz ligada" else "Voz desligada"
    }

    // ------------------------------------------------------------------ segurar 3 s (▶/⏸ = encerrar jornada, ✕ = desligar)

    /**
     * Toque = [View.performClick] (play/pausa, fechar menu); segurar [HOLD_MS] = ação do [hold]
     * (anel vermelho enche). Sair do botão com o dedo cancela. [enabled] = false: só o toque vale.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun installHold(button: View, hold: HoldToConfirm, enabled: () -> Boolean) {
        var left = false
        button.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    left = false
                    v.isPressed = true
                    if (enabled()) hold.start() else hold.reset()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val out = e.x < 0 || e.y < 0 || e.x > v.width || e.y > v.height
                    if (out && !left) { left = true; v.isPressed = false; hold.cancel() }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    hold.cancel()
                    if (!hold.done && !left) v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { v.isPressed = false; hold.cancel(); true }
                else -> false
            }
        }
    }

    // ------------------------------------------------------------------ painel

    private fun openPanel() {
        if (panelAttached) return
        closeActivities()
        confirmReset = false
        resetButton.text = "Restaurar padrão"
        bindBars()
        bindRates()
        showStyle(style)
        val dm = context.resources.displayMetrics
        panelParams.width = dp(PANEL_WIDTH_DP).coerceAtMost(dm.widthPixels - sizePx - dp(16))
        placePanel()
        measurePanel()
        try {
            windowManager.addView(panelRoot, panelParams)
            panelAttached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível abrir o painel", e)
        }
    }

    private fun closePanel() {
        if (!panelAttached) return
        try { windowManager.removeViewImmediate(panelRoot) } catch (e: Exception) { Log.w(TAG, "Falha ao fechar painel", e) }
        panelAttached = false
        confirmReset = false
        finishConfirm.reset()
        cancelConfirm.reset()
        showStyle(style) // prévia de um arrasto interrompido não fica no botão
    }

    /** Painel ao lado do "M", do lado de dentro da tela (acompanha o botão quando o tamanho muda). */
    private fun placePanel() {
        val dm = context.resources.displayMetrics
        val width = panelParams.width
        val bubbleOnRight = bubbleParams.x + sizePx / 2 > dm.widthPixels / 2
        panelParams.x = if (bubbleOnRight) max(0, bubbleParams.x - width - dp(8)) else bubbleParams.x + sizePx + dp(8)
    }

    // ------------------------------------------------------------------ Atividades

    private fun openActivities() {
        if (activitiesAttached) return
        closePanel()
        val dm = context.resources.displayMetrics
        val width = dp(ACTIVITIES_WIDTH_DP).coerceAtMost(dm.widthPixels - sizePx - dp(16))
        activitiesParams.width = width
        val bubbleOnRight = bubbleParams.x + sizePx / 2 > dm.widthPixels / 2
        activitiesParams.x = if (bubbleOnRight) max(0, bubbleParams.x - width - dp(8)) else bubbleParams.x + sizePx + dp(8)
        finishConfirm.reset()
        cancelConfirm.reset()
        rideState = null
        bindRideState()
        activities.bind(actions.activities(), width)
        measureActivities()
        try {
            windowManager.addView(activitiesRoot, activitiesParams)
            activitiesAttached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível abrir as atividades", e)
            activities.closed()
        }
    }

    private fun closeActivities() {
        if (!activitiesAttached) return
        try { windowManager.removeViewImmediate(activitiesRoot) } catch (e: Exception) { Log.w(TAG, "Falha ao fechar atividades", e) }
        activitiesAttached = false
        activities.closed()
    }

    private fun measureActivities() {
        val dm = context.resources.displayMetrics
        activities.root.measure(
            View.MeasureSpec.makeMeasureSpec(activitiesParams.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        activitiesParams.height = activities.root.measuredHeight.coerceAtMost(dm.heightPixels - dp(48))
        activitiesParams.y = (bubbleParams.y + sizePx / 2 - activitiesParams.height / 2)
            .coerceIn(0, max(0, dm.heightPixels - activitiesParams.height - dp(24)))
    }

    /** Conteúdo mudou (mapa/foto chegou, corrida terminou): altura nova, mesmo lugar. */
    private fun remeasureActivities() {
        if (!activitiesAttached) return
        val before = activitiesParams.height to activitiesParams.y
        measureActivities()
        if (before == activitiesParams.height to activitiesParams.y) return // GPS/relógio: só o texto mudou
        try { windowManager.updateViewLayout(activitiesRoot, activitiesParams) } catch (e: Exception) { Log.w(TAG, "Falha ao atualizar atividades", e) }
    }

    private fun remeasurePanel() {
        if (!panelAttached) return
        val before = panelParams.height to panelParams.y
        measurePanel()
        if (before == panelParams.height to panelParams.y) return
        try { windowManager.updateViewLayout(panelRoot, panelParams) } catch (e: Exception) { Log.w(TAG, "Falha ao atualizar painel", e) }
    }

    /** Altura = conteúdo, limitada à tela (o resto rola); posição perto do ícone. */
    private fun measurePanel() {
        val dm = context.resources.displayMetrics
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(panelParams.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val maxHeight = dm.heightPixels - dp(48)
        panelParams.height = panel.measuredHeight.coerceAtMost(maxHeight)
        panelParams.y = bubbleParams.y.coerceIn(0, max(0, dm.heightPixels - panelParams.height - dp(24)))
    }

    // ------------------------------------------------------------------ aparência do botão

    /** Cria uma barra do painel: arrastar mostra no botão na hora, soltar grava. */
    private fun bar(
        kind: StyleBarView.Kind,
        read: (BubbleStyle) -> Double,
        steps: Int = 0,
        write: (BubbleStyle, Double) -> BubbleStyle,
    ) = Bound(
        StyleBarView(
            context, kind, steps,
            onChange = { f -> showStyle(write(style, f)) },
            onCommit = { f -> commitStyle(write(style, f)) },
        ),
        read,
    )

    /** Mostra [s] no botão, nas prévias e no painel (sem gravar). */
    private fun showStyle(s: BubbleStyle) {
        shown = s
        bubble.style = s
        previewIdle.style = s
        previewIdle.statusColor = s.idleRing
        previewIdle.invalidate()
        previewRide.style = s
        previewRide.statusColor = s.rideRing
        previewRide.invalidate()
        paintBubble()
        applySize(s)
        spinLabel.text = "Giro com a meta batida: " + SpinSpeed.label(s.spinSeconds)
        fixedSpinLabel.text = "Giro com o fixo do dia pago: " + SpinSpeed.label(s.fixedSpinSeconds)
        previewIdle.setFixed(if (s.fixedRing) PREVIEW_FIXED else null, false)
        previewRide.setFixed(if (s.fixedRing) 1f else null, true)
        fixedSoundChips.forEach { (sound, chip) -> paintChip(chip, sound == s.fixedSound) }
        fixedChips.forEach { (on, chip) -> paintChip(chip, on == s.fixedRing) }
        iconSizeLabel.text = "Tamanho do ícone: " + BubbleSize.label(s.iconSize)
        textSizeLabel.text = "Tamanho do texto: " + BubbleSize.label(s.textSize)
        pinSizeLabel.text = "Tamanho do pin de chegada: " + BubbleSize.label(s.pinSize)
        arrowSizeLabel.text = "Tamanho da seta: " + BubbleSize.label(s.arrowSize)
        soundChips.forEach { (sound, chip) -> paintChip(chip, sound == s.goalSound) }
        sparkChips.forEach { (level, chip) -> paintChip(chip, level == s.sparkLevel) }
        rideChips.forEach { (sound, chip) -> paintChip(chip, sound == s.rideSound) }
        textChips.forEach { (on, chip) -> paintChip(chip, on == s.showTexts) }
        linesEditor.bind(s.lines)
        bindDay()
    }

    /** Botão de escolha: o selecionado fica com o fundo verde-água do MApp. */
    private fun paintChip(chip: TextView, selected: Boolean) {
        (chip.background as? GradientDrawable)?.setColor(if (selected) SELECTED_BG else BUTTON_BG)
        chip.setTextColor(if (selected) SELECTED_TEXT else WHITE)
    }

    /** Grava [s] (vale também para o ícone recriado e para o som da meta no copiloto). */
    private fun commitStyle(s: BubbleStyle) {
        val resized = s.iconSize != style.iconSize
        style = s
        OverlayPrefs.setBubbleStyle(context, s)
        showStyle(s)
        if (resized) {
            savePosition() // tamanho novo muda o x/y grudado na borda
            // O painel só acompanha o botão ao soltar a barra: mexer a janela debaixo do dedo
            // durante o arrasto mudaria o valor da própria barra.
            if (panelAttached) {
                placePanel()
                try { windowManager.updateViewLayout(panelRoot, panelParams) } catch (e: Exception) { Log.w(TAG, "Falha ao mover painel", e) }
            }
        }
    }

    /**
     * Tamanho do botão e dos números em volta ([s] salvo ou prévia do arrasto). O botão continua
     * grudado na mesma borda e com o mesmo centro na altura.
     */
    private fun applySize(s: BubbleStyle) {
        val size = dp(BubbleSize.iconDp(s.iconSize))
        val scale = BubbleSize.textScale(s.textSize)
        if (size == sizePx && scale == labelScale) return
        if (size != sizePx) {
            val centerY = bubbleParams.y + sizePx / 2
            val onRight = bubbleParams.x + sizePx / 2 > context.resources.displayMetrics.widthPixels / 2
            sizePx = size
            bubbleParams.width = size
            bubbleParams.height = size
            bubbleParams.y = centerY - size / 2
            glueToEdge(onRight)
            clampBubble()
        }
        labelScale = scale
        layoutLabels()
        updateBubble()
    }

    private fun bindBars() {
        bars.forEach { it.view.bind(it.read(style)) }
    }

    // ------------------------------------------------------------------ corrida em andamento

    /**
     * Ação do painel que só acontece no **2º toque** (o 1º troca o texto por "Confirmar?" por
     * [CONFIRM_MS]): encerrar corrida é coisa que não dá para desfazer sem trabalho.
     */
    private inner class Confirm(
        private val button: TextView,
        private val label: String,
        private val action: () -> Unit,
    ) {
        private var armed = false

        fun tap() {
            if (!armed) {
                armed = true
                button.text = "Confirmar?"
                button.postDelayed({ reset() }, CONFIRM_MS)
                return
            }
            reset()
            action()
        }

        fun reset() {
            if (!armed) return
            armed = false
            button.text = label
        }
    }

    /** Sem corrida aberta o botão só avisa (nem arma a confirmação). */
    private fun onRideButton(confirm: Confirm) {
        if (rideState?.any != true) {
            actions.notice("Nenhuma corrida em andamento", CONFIRM_MS)
            return
        }
        confirm.tap()
    }

    /** Última corrida mostrada na seção (o relógio da jornada chama isso a cada segundo). */
    private var rideState: ManualRide.State? = null

    /**
     * Seção "CORRIDA EM ANDAMENTO": o que está aberto agora e se os botões têm o que fechar.
     * Não mexe no texto dos botões: a confirmação armada tem de sobreviver ao relógio da jornada.
     */
    private fun bindRideState() {
        val s = actions.rideState()
        if (s == rideState) return
        rideState = s
        val label = ManualRide.label(s.oldest)
        rideStateTitle.text = when {
            !s.any -> "Nenhuma corrida em andamento"
            label != null -> label
            else -> "Corrida aceita (oferta não lida)"
        }
        rideStateHint.text = when {
            !s.any -> "Os botões abaixo só valem com corrida aberta."
            else -> listOfNotNull(
                "+${s.queued} na fila".takeIf { s.queued > 0 },
                if (s.outsideShift) "fora da jornada: nada a somar no lucro" else "soma no lucro ao finalizar",
            ).joinToString(" · ")
        }
        val on = s.any
        listOf(finishRideButton, cancelRideButton).forEach {
            it.alpha = if (on) 1f else 0.45f
        }
    }

    private fun onResetTapped() {
        if (!confirmReset) {
            confirmReset = true
            resetButton.text = "Confirmar?"
            panel.postDelayed({
                if (confirmReset) { confirmReset = false; resetButton.text = "Restaurar padrão" }
            }, CONFIRM_MS)
            return
        }
        confirmReset = false
        resetButton.text = "Restaurar padrão"
        commitStyle(BubbleStyle())
        bindBars()
    }

    private fun playRide(sound: RideSound) {
        val player = soundPlayer ?: GreatSoundPlayer(context).also { soundPlayer = it }
        player.playRide(sound)
    }

    private fun playGoal(sound: GoalSound) {
        val player = soundPlayer ?: GreatSoundPlayer(context).also { soundPlayer = it }
        player.playGoal(sound)
    }

    /** Em corrida: corrida em andamento na jornada ou no acompanhamento do aceite. */
    private fun inRide(): Boolean = shift?.pendingTrip != null || rideOpen

    /** Status no anel de dentro: cores dos ajustes; cinza com "!" = Acessibilidade desligada. */
    private fun paintBubble() {
        val ok = reader.connected
        val s = shown
        val color = when {
            !ok -> GRAY_LIGHT
            inRide() -> s.rideRing   // em corrida
            else -> s.idleRing       // ligado, sem corrida
        }
        bubble.statusColor = color
        bubble.warning = !ok
        bubble.thickRing = shift?.paused == false // anel mais grosso = jornada rodando
        bubble.riding = ok && inRide() // em corrida: a seta (carro) percorre o "M"
        bubble.invalidate()
    }

    private fun refreshVoice() {
        if (radialAttached) bindRadial()
    }

    // ------------------------------------------------------------------ arrastar

    @SuppressLint("ClickableViewAccessibility")
    private fun installDrag() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        bubble.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = bubbleParams.x; startY = bubbleParams.y
                    dragging = false
                    bubbleHold.start() // segurar parado 3 s = desligar o copiloto
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        bubbleHold.cancel()
                        closePanel(); closeRadial(); closeActivities()
                    }
                    if (dragging && bubbleAttached) {
                        bubbleParams.x = startX + dx.toInt()
                        bubbleParams.y = startY + dy.toInt()
                        updateBubble()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bubbleHold.cancel()
                    when {
                        dragging -> snapToEdge()
                        bubbleHold.done -> Unit // desligou: não abre o menu
                        e.actionMasked == MotionEvent.ACTION_UP -> v.performClick()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    /** Gruda na borda mais próxima e salva a posição. */
    private fun snapToEdge() {
        glueToEdge()
        clampBubble()
        updateBubble()
        savePosition()
    }

    /** x na borda ([onRight] = direita), com 4 dp de folga — vale para qualquer tamanho do botão. */
    private fun glueToEdge(onRight: Boolean = bubbleParams.x + sizePx / 2 > context.resources.displayMetrics.widthPixels / 2) {
        val w = context.resources.displayMetrics.widthPixels
        bubbleParams.x = if (onRight) w - sizePx - dp(4) else dp(4)
    }

    private fun savePosition() {
        prefs.edit()
            .putInt(OverlayPrefs.KEY_BUBBLE_X, bubbleParams.x)
            .putInt(OverlayPrefs.KEY_BUBBLE_Y, bubbleParams.y)
            .apply()
    }

    private fun clampBubble() {
        val dm = context.resources.displayMetrics
        bubbleParams.x = bubbleParams.x.coerceIn(0, max(0, dm.widthPixels - sizePx))
        bubbleParams.y = bubbleParams.y.coerceIn(0, max(0, dm.heightPixels - sizePx))
    }

    private fun updateBubble() {
        if (!bubbleAttached) return
        try { windowManager.updateViewLayout(bubble, bubbleParams) } catch (e: Exception) { Log.w(TAG, "Falha ao mover ícone", e) }
        placeLabels()
        if (labelsAttached) {
            try { windowManager.updateViewLayout(labelsRoot, labelsParams) } catch (e: Exception) { Log.w(TAG, "Falha ao mover resumo", e) }
        }
    }

    // ------------------------------------------------------------------ resumo do dia

    /** Textos centralizados com o "M" (a janela pode sair um pouco da tela; os números são curtos). */
    private fun placeLabels() {
        labelsParams.x = bubbleParams.x + sizePx / 2 - labelsParams.width / 2
        labelsParams.y = bubbleParams.y - BubbleLines.SLOTS * labelLine
    }

    /**
     * Tamanho da letra, das linhas e da janela dos textos: [BubbleLines.SLOTS] linhas em cima do "M"
     * (a 1ª colada no botão) e as mesmas embaixo.
     */
    private fun layoutLabels() {
        labelLine = (dp(LABEL_LINE_DP) * labelScale).roundToInt()
        labelsParams.width = max((dp(LABEL_WIDTH_DP) * labelScale).roundToInt(), sizePx + dp(8))
        labelsParams.height = 2 * BubbleLines.SLOTS * labelLine + sizePx
        val tops = topLabels.mapIndexed { i, label -> label to (BubbleLines.SLOTS - 1 - i) * labelLine }
        val bottoms = bottomLabels.mapIndexed { i, label -> label to BubbleLines.SLOTS * labelLine + sizePx + i * labelLine }
        (tops + bottoms).forEach { (label, top) ->
            label.layoutParams = (label.layoutParams as FrameLayout.LayoutParams).apply {
                height = labelLine
                topMargin = top
            }
            label.setSize(LABEL_SP * density * labelScale, 3f * density * labelScale.coerceAtLeast(0.8f))
        }
        placeLabels()
    }

    /** Taxas de aceitação e de cancelamento da Uber (null = ainda sem conta: copiloto abrindo). */
    fun updateRates(acceptance: RideRate?, cancellation: RideRate?) {
        this.acceptance = acceptance
        this.cancellation = cancellation
        bindDay()
        if (panelAttached) {
            bindRates()
            remeasurePanel()
        }
    }

    private fun bindDay() {
        val d = day
        // Anel da meta: enche com o lucro líquido do dia; batida = anel com o gradiente do MApp por fora.
        val fraction = d?.let { DayGoal.fraction(it.net, it.goal) }
        val reached = d != null && DayGoal.reached(d.net, d.goal)
        bubble.setGoal(fraction?.toFloat(), reached)
        // Anel mais de fora: custo fixo do dia (escondido nos ajustes = sem anel).
        val fixedFraction = d?.takeIf { shown.fixedRing }?.let { FixedDayGoal.fraction(it.fixedPaid, it.fixedGoal) }
        bubble.setFixed(fixedFraction?.toFloat(), d != null && FixedDayGoal.reached(d.fixedPaid, d.fixedGoal))
        bubble.contentDescription = "MApp – toque abre o menu, segure 3 segundos para desligar" +
            (fraction?.let { " · meta do dia ${(it * 100).toInt()}%" } ?: "") +
            (fixedFraction?.let { " · custo fixo do dia ${(it * 100).toInt()}%" } ?: "")
        // Textos em volta do botão (linhas escolhidas no painel ⚙): escondidos = só o botão (o anel da
        // meta continua). Sem números do dia ainda, só as taxas da Uber aparecem.
        val hasDay = d != null && d.hasData
        val hasRates = acceptance?.percent != null || cancellation?.percent != null
        val show = shown.showTexts && (hasDay || hasRates)
        labelsRoot.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val values = BubbleValues(
            km = d?.km ?: 0.0,
            carCost = d?.carCost ?: 0.0,
            gross = d?.gross ?: 0.0,
            net = d?.net ?: 0.0,
            goal = d?.goal,
            goalReached = reached,
            rides = d?.rides ?: 0,
            perKm = d?.perKm,
            perHour = d?.perHour,
            acceptance = acceptance,
            acceptanceTone = RideRates.acceptanceTone(acceptance, OverlayPrefs.acceptMin(context)),
            cancellation = cancellation,
            cancellationTone = RideRates.cancellationTone(cancellation, OverlayPrefs.cancelMax(context)),
        )
        val (top, bottom) = BubbleTexts.of(shown.lines, values)
        // Cada linha é uma posição fixa: espaço vazio (ou sem valor) fica em branco, sem puxar as de fora.
        fun keep(t: BubbleText) = hasDay || t.info in RATE_INFOS
        fun fill(labels: List<OutlineLabel>, texts: List<BubbleText?>) {
            labels.forEachIndexed { i, label ->
                val t = texts.getOrNull(i)?.takeIf(::keep)
                label.visibility = if (t != null) View.VISIBLE else View.GONE
                if (t != null) {
                    label.text = t.text
                    label.color = colorOf(t.tone)
                }
            }
        }
        fill(topLabels, top)
        fill(bottomLabels, bottom)
    }

    private fun colorOf(tone: BubbleTone): Int = when (tone) {
        BubbleTone.KM -> DAY_KM
        BubbleTone.COST -> DAY_COST
        BubbleTone.VALUE -> DAY_GROSS
        BubbleTone.NEGATIVE -> DAY_NEGATIVE
        BubbleTone.GOAL_REACHED -> DAY_GOAL
        BubbleTone.TARGET -> DAY_TARGET
        BubbleTone.PLAIN -> DAY_KM
        BubbleTone.GOOD -> RATE_GOOD
        BubbleTone.NEAR -> RATE_NEAR
        BubbleTone.BAD -> DAY_NEGATIVE
    }

    // ------------------------------------------------------------------ taxas da Uber (painel ⚙)

    private fun stepAt(steps: List<Int>, fraction: Double): Int =
        steps[(fraction.coerceIn(0.0, 1.0) * (steps.size - 1)).roundToInt()]

    private fun fractionOf(steps: List<Int>, value: Int): Double {
        val i = steps.indexOf(value).takeIf { it >= 0 } ?: 0
        return i.toDouble() / (steps.size - 1)
    }

    /** Textos dos avisos (também durante o arrasto da barra, antes de gravar). */
    private fun showLimits(min: Int, max: Int) {
        acceptMinLabel.text = "Aviso de aceitação abaixo de: " + RideRates.limitLabel(min)
        cancelMaxLabel.text = "Aviso de cancelamento acima de: " + RideRates.limitLabel(max)
    }

    /** Seção "Taxas da Uber" do painel: números de agora, de onde vêm e os avisos. */
    private fun bindRates() {
        val min = OverlayPrefs.acceptMin(context)
        val max = OverlayPrefs.cancelMax(context)
        acceptMinBar.bind(fractionOf(RideRates.ACCEPT_MIN_STEPS, min))
        cancelMaxBar.bind(fractionOf(RideRates.CANCEL_MAX_STEPS, max))
        showLimits(min, max)
        val a = acceptance
        acceptLabel.text = "Aceitação: " + (a?.rounded?.let { "$it%" } ?: "—")
        acceptLabel.setTextColor(rateColor(RideRates.acceptanceTone(a, min)))
        acceptDetail.text = rateDetail(a, "ofertas", "aguardando decisão") +
            (a?.takeIf(RideRates::settled)?.let { RideRates.refusalsLeft(it, min) }?.takeIf { it > 0 }
                ?.let { "\nMais $it ${if (it == 1) "recusa" else "recusas"} seguidas e fica abaixo de $min%." } ?: "")
        val c = cancellation
        cancelLabel.text = "Cancelamento: " + (c?.rounded?.let { "$it%" } ?: "—")
        cancelLabel.setTextColor(rateColor(RideRates.cancellationTone(c, max)))
        cancelDetail.text = rateDetail(c, "aceitas", null) +
            (c?.takeIf(RideRates::settled)?.let { RideRates.cancelsLeft(it, max) }?.takeIf { it > 0 }
                ?.let { "\nMais $it ${if (it == 1) "cancelamento" else "cancelamentos"} e passa de $max%." } ?: "")
    }

    private fun rateDetail(r: RideRate?, what: String, pendingLabel: String?): String {
        if (r == null) return "Ligando…"
        val pending = r.pending.takeIf { it > 0 && pendingLabel != null }?.let { " · $it $pendingLabel" } ?: ""
        val base = r.base
        return when {
            base != null -> "Base: ${base.describe()} lido na Uber em ${timeOf(base.at)}" +
                (if (r.count > 0) " + ${r.count} $what depois (${r.hits} ${if (what == "aceitas") "canceladas" else "aceitas"})" else "") + pending
            r.percent == null -> "Nenhuma oferta da Uber contada ainda" + pending
            else -> "${r.hits} de ${r.count} $what vistas pelo MApp" +
                (if (r.count < RideRates.WINDOW) " (a Uber conta as últimas ${RideRates.WINDOW})" else "") + pending
        }
    }

    private fun timeOf(at: Long): String =
        java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm"))

    private fun rateColor(tone: RateTone): Int = when (tone) {
        RateTone.NONE -> WHITE
        RateTone.GOOD -> RATE_GOOD
        RateTone.NEAR -> RATE_NEAR
        RateTone.BAD -> DAY_NEGATIVE
    }

    // ------------------------------------------------------------------ views

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun text(sizeSp: Float, color: Int = WHITE, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, color: Int = BUTTON_BG, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(WHITE)
        gravity = Gravity.CENTER
        minWidth = dp(44)
        minHeight = dp(44)
        setPadding(dp(10), 0, dp(10), 0)
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(color) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun row(first: View, middle: View, last: View? = null, labelWeight: Boolean) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        if (labelWeight) {
            addView(first)
            addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            last?.let { addView(it) }
        } else {
            addView(first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** Número pequeno (tamanho fixo em dp, cabe na janela mesmo com fonte grande) com contorno preto. */
    private fun dayLabel(color: Int) = OutlineLabel(context, LABEL_SP * density, 3f * density).apply { this.color = color }

    /** Botão redondo: fundo preto, anel neon e ícone da mesma cor. */
    private fun roundButton(
        kind: NeonIcon.Kind,
        color: Int,
        description: String,
        sizeDp: Int = ITEM_DP,
        onClick: () -> Unit,
    ) = ImageView(context).apply {
        setImageDrawable(NeonIcon(kind, color))
        contentDescription = description
        val pad = sizeDp * 26 / 100
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(RING_BG)
            setStroke(dp(3), color)
        }
        elevation = dp(6).toFloat()
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun fullWidth(topMarginDp: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(topMarginDp) }

    /** Bloco do painel com título pequeno. */
    private fun section(title: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(10))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(SECTION_BG) }
        addView(text(11f, color = SECONDARY).apply { text = title })
    }

    /** Nome + barra, dentro de uma [section]. */
    private fun LinearLayout.labeled(label: String, bound: Bound) {
        addView(text(12f, color = WHITE).apply { text = label }, fullWidth(8))
        addView(bound.view, fullWidth(2))
    }

    companion object {
        private const val TAG = "MApp/Bubble"
        /** Prévias do painel ⚙ (o botão de verdade segue o tamanho escolhido). */
        private const val PREVIEW_DP = 52
        private const val LABEL_LINE_DP = 17
        private const val LABEL_SP = 13f
        private const val LABEL_WIDTH_DP = 112
        /** Itens que aparecem mesmo sem números do dia (as taxas são das últimas 100 ofertas). */
        private val RATE_INFOS = setOf(BubbleInfo.ACCEPTANCE, BubbleInfo.CANCELLATION)
        private const val PANEL_WIDTH_DP = 290
        private const val ACTIVITIES_WIDTH_DP = 320
        private const val CONFIRM_MS = 4_000L
        /** Aviso do "!": texto longo, com tempo para ler. */
        private const val WARNING_MS = 10_000L
        /** Segurar para encerrar a jornada (▶/⏸) ou desligar o copiloto ("M" / ✕). */
        private const val HOLD_MS = 3_000L
        /** No "M" e no ✕ o anel vermelho só aparece depois disso (toque comum não pisca). */
        private const val HOLD_GRACE_MS = 300L
        private const val ITEM_DP = 56
        private const val RADIUS_DP = 118
        private const val RADIAL_SIZE_DP = 2 * (RADIUS_DP + ITEM_DP / 2 + 6)
        private const val ARC_DEG = 180.0
        private const val PIN_ARC_DEG = 100.0
        private const val PREVIEW_GOAL = 0.6f
        private const val PREVIEW_FIXED = 0.35f

        private val WHITE = 0xFFFFFFFF.toInt()
        private val SECONDARY = 0xFFBDBDBD.toInt()
        private val PANEL_BG = 0xF2202124.toInt()
        private val SECTION_BG = 0xFF2D2F33.toInt()
        private val BUTTON_BG = 0xFF3C4043.toInt()
        /** Som escolhido: verde-água do MApp com letra escura. */
        private val SELECTED_BG = 0xFF5EE6D8.toInt()
        private val SELECTED_TEXT = 0xFF07141B.toInt()
        private val RING_BG = 0xF0000000.toInt()
        private val DAY_KM = 0xFFF2F2F2.toInt()
        private val DAY_COST = 0xFFFFCC80.toInt()
        private val DAY_GROSS = 0xFF8EE69A.toInt()
        /** Lilás da marca: valor embaixo do "M" com a meta do dia batida. */
        private val DAY_GOAL = 0xFFC9B5FF.toInt()
        /** Líquido do dia negativo (o custo ainda passa do que entrou). */
        private val DAY_NEGATIVE = 0xFFFF8A80.toInt()
        /** Meta do dia, embaixo do valor: azul-claro, diferente do verde/lilás do valor. */
        private val DAY_TARGET = 0xFF8FD3FF.toInt()
        /** Taxas da Uber: dentro do Uber Pro (verde) e perto do limite (amarelo); fora = vermelho. */
        private val RATE_GOOD = 0xFF8EE69A.toInt()
        private val RATE_NEAR = 0xFFFFD54F.toInt()
        private val GRAY_LIGHT = 0xFF9E9E9E.toInt()
        private val NEON_GREEN = 0xFF00E64D.toInt()
        private val NEON_YELLOW = 0xFFFFD600.toInt()
        private val NEON_CYAN = 0xFF00E5D4.toInt()
        private val NEON_PURPLE = 0xFFB040FF.toInt()
        private val NEON_BLUE = 0xFF2F8CFF.toInt()
        private val NEON_RED = 0xFFFF1744.toInt()
        private val NEON_ORANGE = 0xFFFF9100.toInt()
    }
}

/** Ícones de traço (estilo neon) desenhados em grade 24×24 — sem arquivos de imagem. */
private class NeonIcon(private val kind: Kind, color: Int) : Drawable() {
    enum class Kind { PLAY, PAUSE, LIST, GEAR, VOICE_ON, VOICE_OFF, HOME, POWER, CLOSE, PIN, WARNING, FLAME, STAR }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).toFloat()
        if (side <= 0f) return
        val u = side / 24f
        canvas.save()
        canvas.translate(b.exactCenterX() - side / 2, b.exactCenterY() - side / 2)
        canvas.scale(u, u)
        stroke.strokeWidth = 2f
        when (kind) {
            Kind.PLAY -> canvas.drawPath(path(7.5f, 4.5f, 7.5f, 19.5f, 19.5f, 12f, close = true), stroke)
            Kind.PAUSE -> { stroke.strokeWidth = 2.6f; canvas.drawLine(8.5f, 5f, 8.5f, 19f, stroke); canvas.drawLine(15.5f, 5f, 15.5f, 19f, stroke) }
            Kind.LIST -> {
                // Atividades: prancheta com 2 linhas (corrida atual e próxima).
                canvas.drawRoundRect(RectF(5f, 4.5f, 19f, 21f), 2.5f, 2.5f, stroke)
                canvas.drawRoundRect(RectF(9f, 2.5f, 15f, 6.5f), 1.2f, 1.2f, stroke)
                canvas.drawCircle(8.7f, 11.5f, 1.1f, fill)
                canvas.drawCircle(8.7f, 16.5f, 1.1f, fill)
                canvas.drawLine(11.5f, 11.5f, 16f, 11.5f, stroke)
                canvas.drawLine(11.5f, 16.5f, 16f, 16.5f, stroke)
            }
            Kind.GEAR -> {
                canvas.drawCircle(12f, 12f, 3f, stroke)
                canvas.drawCircle(12f, 12f, 6.5f, stroke)
                stroke.strokeWidth = 3f
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val c = cos(a).toFloat(); val s = sin(a).toFloat()
                    canvas.drawLine(12f + 7f * c, 12f + 7f * s, 12f + 9.5f * c, 12f + 9.5f * s, stroke)
                }
            }
            Kind.VOICE_ON, Kind.VOICE_OFF -> {
                canvas.drawPath(path(3f, 9.5f, 7f, 9.5f, 12f, 5f, 12f, 19f, 7f, 14.5f, 3f, 14.5f, close = true), stroke)
                if (kind == Kind.VOICE_ON) {
                    canvas.drawArc(RectF(11f, 8.5f, 18f, 15.5f), -50f, 100f, false, stroke)
                    canvas.drawArc(RectF(10f, 5f, 22f, 19f), -50f, 100f, false, stroke)
                } else {
                    canvas.drawLine(15.5f, 9.5f, 20.5f, 14.5f, stroke)
                    canvas.drawLine(20.5f, 9.5f, 15.5f, 14.5f, stroke)
                }
            }
            Kind.HOME -> {
                canvas.drawPath(path(3f, 11.5f, 12f, 4f, 21f, 11.5f), stroke)
                canvas.drawPath(path(5.5f, 10f, 5.5f, 20f, 18.5f, 20f, 18.5f, 10f), stroke)
                canvas.drawPath(path(10f, 20f, 10f, 14.5f, 14f, 14.5f, 14f, 20f), stroke)
            }
            Kind.POWER -> {
                canvas.drawArc(RectF(4.5f, 5f, 19.5f, 20f), -55f, 290f, false, stroke)
                canvas.drawLine(12f, 3f, 12f, 11.5f, stroke)
            }
            Kind.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, stroke)
                canvas.drawLine(18f, 6f, 6f, 18f, stroke)
            }
            Kind.PIN -> {
                canvas.drawPath(Path().apply {
                    moveTo(12f, 21.5f)
                    cubicTo(7f, 15.5f, 5f, 12.5f, 5f, 9.5f)
                    cubicTo(5f, 5.5f, 8.2f, 2.5f, 12f, 2.5f)
                    cubicTo(15.8f, 2.5f, 19f, 5.5f, 19f, 9.5f)
                    cubicTo(19f, 12.5f, 17f, 15.5f, 12f, 21.5f)
                    close()
                }, stroke)
                canvas.drawCircle(12f, 9.5f, 2.6f, stroke)
            }
            Kind.WARNING -> {
                canvas.drawPath(path(12f, 3.5f, 21.5f, 20f, 2.5f, 20f, close = true), stroke)
                canvas.drawLine(12f, 9.5f, 12f, 14f, stroke)
                canvas.drawCircle(12f, 17f, 0.9f, fill)
            }
            Kind.FLAME -> canvas.drawPath(Path().apply {
                moveTo(12f, 21.5f)
                cubicTo(7.5f, 21.5f, 5f, 18.5f, 5f, 15f)
                cubicTo(5f, 10.5f, 9.5f, 8.5f, 10f, 2.5f)
                cubicTo(13.5f, 5f, 15f, 8f, 14.5f, 11f)
                cubicTo(16f, 10f, 16.8f, 8.8f, 17f, 7.5f)
                cubicTo(18.5f, 9.5f, 19f, 12f, 19f, 15f)
                cubicTo(19f, 18.5f, 16.5f, 21.5f, 12f, 21.5f)
                close()
            }, stroke)
            Kind.STAR -> {
                val pts = FloatArray(20)
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) 9.5f else 4f
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    pts[2 * i] = 12f + r * cos(a).toFloat()
                    pts[2 * i + 1] = 12.8f + r * sin(a).toFloat()
                }
                canvas.drawPath(path(*pts, close = true), stroke)
            }
        }
        canvas.restore()
    }

    private fun path(vararg p: Float, close: Boolean = false) = Path().apply {
        moveTo(p[0], p[1])
        var i = 2
        while (i + 1 < p.size) { lineTo(p[i], p[i + 1]); i += 2 }
        if (close) close()
    }

    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { stroke.colorFilter = colorFilter; fill.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Segurar para confirmar: depois de [graceMs] o anel vermelho ([HoldRing], no foreground do botão)
 * começa a encher; em [durationMs] vibra e chama [onDone]. [cancel] apaga o anel; [done] = já confirmou.
 */
private class HoldToConfirm(
    private val view: View,
    color: Int,
    width: Float,
    private val durationMs: Long,
    private val graceMs: Long,
    private val onDone: () -> Unit,
) {
    private val ring = HoldRing(color, width)
    private var anim: ValueAnimator? = null
    var done = false
        private set

    private val showRing = Runnable {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(graceMs.toFloat() / durationMs, 1f).apply {
            duration = (durationMs - graceMs).coerceAtLeast(1L)
            addUpdateListener { ring.progress = it.animatedValue as Float }
            start()
        }
    }
    private val finish = Runnable {
        done = true
        stopRing()
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onDone()
    }

    init {
        view.foreground = ring
    }

    fun start() {
        cancel()
        done = false
        if (graceMs > 0) view.postDelayed(showRing, graceMs) else showRing.run()
        view.postDelayed(finish, durationMs)
    }

    fun cancel() {
        view.removeCallbacks(showRing)
        view.removeCallbacks(finish)
        stopRing()
    }

    /** Toque sem segurar (botão sem ação de segurar agora). */
    fun reset() {
        cancel()
        done = false
    }

    private fun stopRing() {
        anim?.cancel()
        anim = null
        ring.progress = 0f
    }
}

/** Arco de progresso desenhado por cima do anel do botão (segurar para encerrar). */
private class HoldRing(color: Int, private val width: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = width
        this.color = color
    }
    private val oval = RectF()

    var progress = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidateSelf() }

    override fun draw(canvas: Canvas) {
        if (progress <= 0f) return
        oval.set(bounds)
        oval.inset(width / 2, width / 2)
        canvas.drawArc(oval, -90f, 360f * progress, false, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Texto de uma linha centralizado, com contorno (traço preto por baixo do preenchimento). */
private class OutlineLabel(context: Context, sizePx: Float, outlinePx: Float) : View(context) {
    var text: String = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    var color: Int = 0xFFFFFFFF.toInt()
        set(value) { if (field != value) { field = value; invalidate() } }

    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = outlinePx
        strokeJoin = Paint.Join.ROUND
        setColor(0xF0000000.toInt())
        textSize = sizePx
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = sizePx
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    /** Tamanho da letra e do contorno (barra "Tamanho do texto" do painel ⚙). */
    fun setSize(sizePx: Float, outlinePx: Float) {
        if (fill.textSize == sizePx && outline.strokeWidth == outlinePx) return
        outline.textSize = sizePx
        outline.strokeWidth = outlinePx
        fill.textSize = sizePx
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (text.isEmpty()) return
        val x = width / 2f
        val fm = fill.fontMetrics
        val y = height / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, y, outline)
        fill.color = color
        canvas.drawText(text, x, y, fill)
    }
}

/**
 * Ícone flutuante com o logo do MApp: "M" em forma de rota (gradiente verde-água → lilás). **Só em
 * corrida** ([riding]) aparecem a **seta** na partida (o carro) e o **pin vermelho** na chegada (o
 * endereço de destino), e a seta percorre o "M" até o pin, some e volta do começo, em loop; fora de
 * corrida fica só a letra "M". O anel mostra o
 * status: laranja = ligado sem corrida, verde = em corrida, cinza + "!" = leitor desligado.
 * Cores, gradientes e giro vêm de [style] (ajustes do botão; o padrão é o visual acima).
 *
 * **Meta do dia** ([setGoal]): com meta definida, um segundo anel fica **por fora** do círculo (o
 * círculo encolhe um pouco para ele caber). Ele enche com o gradiente do MApp a partir do topo, no
 * sentido horário, parado. Em 100% fecha o círculo e passa a **pulsar e girar** devagar no sentido horário.
 *
 * **Custo fixo do dia** ([setFixed]): mais um anel, o **mais de fora**, no mesmo estilo e com as cores,
 * o giro e o som próprios ([BubbleStyle.fixedStart]/[BubbleStyle.fixedEnd]/[BubbleStyle.fixedSpinSeconds]).
 * Com os dois anéis eles ficam um pouco mais finos.
 */
private class LogoBubble(context: Context, private val ringBg: Int) : View(context) {
    var statusColor: Int = 0xFF00E64D.toInt()
    var warning = false
    var thickRing = false

    /** Aparência escolhida nos ajustes do botão; trocar refaz os gradientes. */
    var style: BubbleStyle = BubbleStyle()
        set(value) {
            if (field == value) return
            field = value
            shaderSide = 0f
            invalidate()
        }

    /** Em corrida (aceita ou em viagem): seta e pin aparecem e a seta anda pelo "M" até o pin, em loop. */
    var riding = false
        set(value) {
            if (field == value) return
            field = value
            removeCallbacks(tick)
            if (animating()) post(tick)
            invalidate()
        }

    /** Fração 0..1 da meta (null = sem meta). */
    private var goal: Float? = null
    private var reached = false
    /** Fração 0..1 do custo fixo do dia (null = sem anel). */
    private var fixed: Float? = null
    private var fixedReached = false
    private val animStart = System.currentTimeMillis()
    /** Redesenho contínuo só com a meta batida (pulso + giro) ou em corrida (seta andando); fora disso fica parado. */
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            if (animating()) postDelayed(this, FRAME_MS)
        }
    }
    private val spin = android.graphics.Matrix()

    private val gray = 0xFF9E9E9E.toInt()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = GOAL_TRACK
    }
    private val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fixedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val path = android.graphics.Path()
    private val arrow = android.graphics.Path()
    private val pin = android.graphics.Path()
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    /** Caminho da seta em corrida: da partida, pelo "M", até o pin (refeito quando o tamanho muda). */
    private val travel = android.graphics.Path()
    private val travelMeasure = android.graphics.PathMeasure()
    private var travelU = 0f
    private var travelPin = 0
    private var travelArrow = 0
    private var travelLength = 0f
    private val posA = FloatArray(2)
    private val posB = FloatArray(2)
    private val arc = RectF()
    private val pinOval = RectF()
    private var shaderSide = 0f
    private var shaderWarning = false

    /** Meta do dia: [fraction] 0..1 (null = sem meta), [isReached] = 100%. */
    fun setGoal(fraction: Float?, isReached: Boolean) {
        goal = fraction
        reached = fraction != null && isReached
        removeCallbacks(tick)
        if (animating()) post(tick)
        invalidate()
    }

    /** Custo fixo do dia: [fraction] 0..1 (null = sem anel), [isReached] = 100%. */
    fun setFixed(fraction: Float?, isReached: Boolean) {
        fixed = fraction
        fixedReached = fraction != null && isReached
        removeCallbacks(tick)
        if (animating()) post(tick)
        invalidate()
    }

    /** Escondido (MApp aberto na frente) não redesenha: o giro e a seta voltam quando o "M" reaparece. */
    private fun animating(): Boolean = (reached || fixedReached || riding) && isAttachedToWindow && isShown

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        removeCallbacks(tick)
        if (animating()) post(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        if (animating()) post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val u = side / 24f
        val cx = width / 2f
        val cy = height / 2f
        canvas.save()
        canvas.translate(cx - side / 2, cy - side / 2)
        val c = side / 2

        // Com meta, o círculo encolhe um pouco para o anel da meta (e o do custo fixo) caber por fora.
        val g = goal
        val f = fixed
        val rings = (if (g != null) 1 else 0) + (if (f != null) 1 else 0)
        val outerW = (if (rings == 2) OUTER_W_DOUBLE else OUTER_W) * u
        val band = outerW + OUTER_GAP * u
        val scale = 1f - rings * band / c
        val statusW = u * if (thickRing) 2.2f else 1.5f

        // Gradientes refeitos só quando o tamanho ou o aviso mudam (a meta batida redesenha ~25×/s).
        if (shaderSide != side || shaderWarning != warning) {
            shaderSide = side
            shaderWarning = warning
            bg.shader = android.graphics.RadialGradient(
                side * 0.35f, side * 0.3f, side * 0.75f, style.background, ringBg, android.graphics.Shader.TileMode.CLAMP,
            )
            line.shader = android.graphics.LinearGradient(
                6.5f * u, 7.5f * u, 17.5f * u, 17.5f * u,
                if (warning) gray else style.logoStart, if (warning) gray else style.logoEnd, android.graphics.Shader.TileMode.CLAMP,
            )
            outer.shader = android.graphics.SweepGradient(c, c, style.goalColors(), null)
            fixedPaint.shader = android.graphics.SweepGradient(c, c, style.fixedColors(), null)
        }

        canvas.save()
        canvas.scale(scale, scale, c, c)
        canvas.drawCircle(c, c, c, bg)
        ring.color = statusColor
        ring.strokeWidth = statusW
        canvas.drawCircle(c, c, c - statusW / 2, ring)
        drawLogo(canvas, u)
        canvas.restore()

        // Anel mais de fora = custo fixo do dia; por dentro dele (ou sozinho, por fora) = meta de lucro.
        var r = c - outerW / 2
        if (f != null) {
            drawRing(canvas, c, r, outerW, f, fixedReached, fixedPaint, style.fixedSpinSeconds)
            r -= band
        }
        if (g != null) drawRing(canvas, c, r, outerW, g, reached, outer, style.spinSeconds)
        canvas.restore()
    }

    /**
     * Um anel de meta de raio [r]: enchendo = trilho escuro + gradiente do topo no sentido horário,
     * parado; completo ([done]) = anel inteiro pulsando e girando no sentido horário ([spinSeconds] por
     * volta; 0 = parado).
     */
    private fun drawRing(canvas: Canvas, c: Float, r: Float, w: Float, fraction: Float, done: Boolean, paint: Paint, spinSeconds: Int) {
        arc.set(c - r, c - r, c + r, c + r)
        if (!done) {
            track.strokeWidth = w
            canvas.drawCircle(c, c, r, track)
            spin.setRotate(-90f, c, c) // começo do gradiente no topo, junto com o começo do arco
            paint.shader?.setLocalMatrix(spin)
            paint.strokeWidth = w
            paint.alpha = 255
            if (fraction > 0f) canvas.drawArc(arc, -90f, 360f * fraction, false, paint)
        } else {
            val now = System.currentTimeMillis() - animStart
            val spinMs = spinSeconds * 1_000L
            val turn = if (spinMs > 0) (now % spinMs) / spinMs.toFloat() else 0f
            val beat = 0.5f + 0.5f * kotlin.math.cos(2 * Math.PI * (now % PULSE_MS) / PULSE_MS).toFloat()
            spin.setRotate(-90f + 360f * turn, c, c)
            paint.shader?.setLocalMatrix(spin)
            paint.strokeWidth = w * (0.85f + 0.15f * beat)
            paint.alpha = (150 + 105 * beat).toInt()
            canvas.drawCircle(c, c, r, paint)
        }
    }

    private fun drawLogo(canvas: Canvas, u: Float) {
        val c1 = if (warning) gray else style.logoStart
        val c2 = if (warning) gray else style.logoEnd
        line.strokeWidth = 2.4f * u
        // Em corrida as pernas param onde ficam a seta (partida) e o pin (chegada); sem corrida o "M"
        // fica inteiro, com as duas pernas descendo até a mesma altura.
        val leftEnd = if (riding) 17f else M_BOTTOM
        val rightEnd = if (riding) 15f else M_BOTTOM
        path.reset()
        path.moveTo(6.5f * u, leftEnd * u)
        path.lineTo(6.5f * u, 7.5f * u)
        path.lineTo(12f * u, 13.5f * u)
        path.lineTo(17.5f * u, 7.5f * u)
        path.lineTo(17.5f * u, rightEnd * u)
        canvas.drawPath(path, line)

        // Seta e pin só em corrida (aceita, indo buscar ou em viagem); fora dela fica só a letra "M".
        if (riding) {
            drawPin(canvas, u)
            if (!warning) {
                drawMovingArrow(canvas, u, c1, c2)
            } else {
                // Leitor desligado no meio da corrida: seta parada na partida, virada para cima.
                drawArrow(canvas, u, START_X * u, arrowStartY() * u, -90f, c1, 255)
            }
        }

        if (warning) {
            dot.color = 0xFFFFB300.toInt()
            canvas.drawCircle(19.5f * u, 4.5f * u, 3.6f * u, dot)
            badge.color = 0xFF000000.toInt()
            badge.textSize = 6f * u
            canvas.drawText("!", 19.5f * u, 6.6f * u, badge)
        }
    }

    /**
     * Pin de chegada no fim do "M", como o destino nos mapas: gota **vermelha** com bolinha branca e
     * contorno escuro — não segue as cores do logo, para não sumir no gradiente (cinza com o leitor
     * desligado). Tamanho dos ajustes do botão ([BubbleStyle.pinSize]): a ponta fica no lugar e a
     * cabeça cresce para cima, então cabe no círculo em qualquer tamanho (a ponta para antes do anel
     * de status, mesmo grosso).
     */
    private fun drawPin(canvas: Canvas, u: Float) {
        val x = PIN_X * u
        val y = pinHeadY() * u
        val r = PIN_R * BubbleSize.pinScale(style.pinSize) * u
        val tip = PIN_TIP_Y * u
        // Lados retos da ponta tangentes à cabeça.
        val phi = kotlin.math.acos(r / (tip - y))
        val sx = r * sin(phi)
        val sy = r * cos(phi)
        val deg = Math.toDegrees(phi.toDouble()).toFloat()
        pinOval.set(x - r, y - r, x + r, y + r)
        pin.reset()
        pin.moveTo(x, tip)
        pin.lineTo(x - sx, y + sy)
        pin.arcTo(pinOval, 90f + deg, 360f - 2 * deg, false)
        pin.close()
        outline.color = ringBg
        outline.alpha = 255
        outline.strokeWidth = 0.7f * u
        canvas.drawPath(pin, outline)
        dot.style = Paint.Style.FILL
        dot.color = if (warning) gray else PIN_RED
        canvas.drawPath(pin, dot)
        dot.color = WHITE_DOT
        canvas.drawCircle(x, y, 1.0f * u, dot)
    }

    /**
     * Seta de navegação (o carro) com a ponta virada para [degrees]; contorno escuro para destacar da
     * linha. Tamanho dos ajustes do botão ([BubbleStyle.arrowSize]).
     */
    private fun drawArrow(canvas: Canvas, u: Float, x: Float, y: Float, degrees: Float, color: Int, alpha: Int) {
        if (alpha <= 0) return
        val k = u * BubbleSize.arrowScale(style.arrowSize)
        arrow.reset()
        arrow.moveTo(2.0f * k, 0f)
        arrow.lineTo(-1.6f * k, -1.6f * k)
        arrow.lineTo(-0.7f * k, 0f)
        arrow.lineTo(-1.6f * k, 1.6f * k)
        arrow.close()
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(degrees)
        outline.color = ringBg
        outline.alpha = alpha
        outline.strokeWidth = 0.9f * k
        canvas.drawPath(arrow, outline)
        dot.style = Paint.Style.FILL
        dot.color = color
        dot.alpha = alpha
        canvas.drawPath(arrow, dot)
        dot.alpha = 255
        canvas.restore()
    }

    /**
     * Em corrida: a seta sai da partida, percorre o "M" e some ao chegar no pin; volta do começo, em
     * loop de [TRAVEL_MS]. A direção é a média de um trecho curto (vira suave nas pontas do "M") e a
     * cor é a escolhida nos ajustes ([BubbleStyle.arrowColor]) ou, sem escolha, vai do começo ao fim
     * do gradiente do logo.
     */
    private fun drawMovingArrow(canvas: Canvas, u: Float, c1: Int, c2: Int) {
        if (travelU != u || travelPin != style.pinSize || travelArrow != style.arrowSize) {
            travelU = u
            travelPin = style.pinSize
            travelArrow = style.arrowSize
            travel.reset()
            travel.moveTo(START_X * u, arrowStartY() * u)
            travel.lineTo(6.5f * u, 7.5f * u)
            travel.lineTo(12f * u, 13.5f * u)
            travel.lineTo(17.5f * u, 7.5f * u)
            travel.lineTo(PIN_X * u, pinHeadY() * u)
            travelMeasure.setPath(travel, false)
            travelLength = travelMeasure.length
        }
        if (travelLength <= 0f) return
        val t = (System.currentTimeMillis() - animStart) % TRAVEL_MS / TRAVEL_MS.toFloat()
        val d = t * travelLength
        val half = 1.2f * u
        travelMeasure.getPosTan(d, posA, null)
        val x = posA[0]
        val y = posA[1]
        travelMeasure.getPosTan((d - half).coerceAtLeast(0f), posA, null)
        travelMeasure.getPosTan((d + half).coerceAtMost(travelLength), posB, null)
        val degrees = Math.toDegrees(kotlin.math.atan2((posB[1] - posA[1]).toDouble(), (posB[0] - posA[0]).toDouble())).toFloat()
        // Aparece no começo e some chegando no pin.
        val alpha = when {
            t < FADE_IN -> t / FADE_IN
            t > 1f - FADE_OUT -> (1f - t) / FADE_OUT
            else -> 1f
        }
        drawArrow(canvas, u, x, y, degrees, style.arrowColor ?: blend(c1, c2, t), (255 * alpha).toInt())
    }

    /**
     * Centro da seta parada na partida (em 1/24 do ícone): a base fica no lugar e a seta sobe quando
     * cresce, para caber no círculo.
     */
    private fun arrowStartY(): Float = START_Y - (BubbleSize.arrowScale(style.arrowSize) - 1f) * 1.6f

    /** Centro da cabeça do pin (em 1/24 do ícone): a ponta fica fixa, a cabeça sobe quando o pin cresce. */
    private fun pinHeadY(): Float = PIN_TIP_Y - (PIN_TIP_Y - PIN_HEAD_Y) * BubbleSize.pinScale(style.pinSize)

    private fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(shift: Int) = (((a shr shift) and 0xFF) + (((b shr shift) and 0xFF) - ((a shr shift) and 0xFF)) * f).toInt() and 0xFF
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private companion object {
        /** Fim das duas pernas do "M" sem corrida (cabe dentro do anel de status, mesmo grosso). */
        const val M_BOTTOM = 18f
        /** Seta parada na partida e pin na chegada (em 1/24 do ícone). */
        const val START_X = 6.5f
        const val START_Y = 18.0f
        const val PIN_X = 17.5f
        /** Pin vermelho com 100%: centro da cabeça (onde o "M" termina), raio e ponta (a ponta não muda com o tamanho). */
        const val PIN_HEAD_Y = 15.3f
        const val PIN_R = 2.5f
        const val PIN_TIP_Y = 19.7f
        /** Vermelho do destino (um tom mais vivo que o do mapa, para destacar no fundo escuro). */
        val PIN_RED: Int = 0xFFE53935.toInt()
        val WHITE_DOT: Int = 0xFFFFFFFF.toInt()
        /** Em corrida: uma volta da seta pelo "M" e quanto dela é aparecer/sumir. */
        const val TRAVEL_MS = 3_000L
        const val FADE_IN = 0.08f
        const val FADE_OUT = 0.15f
        /** Meta batida: pulso de 1,4 s (a volta do gradiente vem dos ajustes), a ~25 quadros/s. */
        const val PULSE_MS = 1_400L
        const val FRAME_MS = 40L
        /** Anel da meta por fora (em 1/24 do ícone) e o espaço até o círculo. */
        const val OUTER_W = 1.6f
        /** Com os dois anéis (meta e custo fixo), cada um um pouco mais fino. */
        const val OUTER_W_DOUBLE = 1.3f
        const val OUTER_GAP = 0.4f
        /** Trilho da meta ainda não batida (escuro, discreto). */
        val GOAL_TRACK: Int = 0x66000000
    }
}
