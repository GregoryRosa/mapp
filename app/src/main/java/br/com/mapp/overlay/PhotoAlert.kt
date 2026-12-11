package br.com.mapp.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import br.com.mapp.core.geo.PhotoDays
import br.com.mapp.core.geo.PhotoForecast
import br.com.mapp.core.geo.PhotoKind
import br.com.mapp.core.geo.PhotoMilestone
import br.com.mapp.core.geo.PhotoMilestones
import br.com.mapp.core.geo.PhotoPace
import br.com.mapp.core.geo.SatelliteView
import br.com.mapp.core.geo.StreetView
import br.com.mapp.core.geo.StreetViewBudget
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.reader.OfferAccessibilityService
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * **Aviso a cada 1.000 imagens do Google no mês** (pedido do dono, 09/12/2026; regras em
 * `core/geo/PhotoMilestones`): fotos da rua e satélite contam cada um no seu contador. O pop-up fica no alto da
 * tela, por cima de qualquer app, e **não fecha sozinho** — só no botão *Fechar*. Marco atingido sem onde
 * mostrar (leitor desligado e sem "Sobrepor outros apps") fica guardado e aparece na próxima imagem ou quando o
 * copiloto liga. Vários marcos: um de cada vez.
 *
 * **Ritmo do mês** (pedido do dono, 11/12/2026; regras em `core/geo/PhotoPace`): cada imagem também entra na
 * contagem por dia, e o MApp estima quando cada contador chega ao limite. Se for antes de o mês fechar e a foto
 * da próxima rua estiver ligada, o pop-up pergunta (uma vez por dia) se ele quer mantê-la: *Desativar* desliga
 * na hora a foto da próxima rua (Waze/Google Maps) e o teste dela; Card, notificação e Atividades continuam.
 * O aviso de cada 1.000 também mostra a estimativa.
 */
object PhotoAlert {

    private const val TAG = "MApp/PhotoAlert"
    private const val PREFS = "mapp_photo_alert"
    private const val KEY_QUEUE = "queue"
    private const val KEY_DAYS = "days_"
    private const val KEY_ASKED = "pace_asked"

    private val main = Handler(Looper.getMainLooper())
    private var shown: PhotoAlertView? = null

    /** O ritmo pede a pergunta (mostrada quando não houver marco na frente). */
    @Volatile
    private var askPending = false

    /** Chamado depois de gastar uma imagem do contador [kind] (qualquer thread). */
    fun spent(context: Context, kind: PhotoKind, month: String, before: StreetViewBudget, after: StreetViewBudget) {
        val ctx = context.applicationContext
        val now = ZonedDateTime.now()
        synchronized(this) { saveDays(ctx, kind, days(ctx, kind).add(now.toLocalDate())) }
        PhotoMilestones.crossed(kind, month, before, after)?.let { milestone ->
            synchronized(this) {
                val queue = PhotoMilestones.enqueue(load(ctx), milestone)
                save(ctx, queue)
            }
            TripLog.add(ctx, "📷 Marco de imagens do Google: ${milestone.title.substringAfter(' ')}")
        }
        checkPace(ctx, now)
        main.post { showNext(ctx) }
    }

    /** Mostra o aviso guardado, se houver (copiloto ligou, janela do MApp trocou). Main thread. */
    fun showPending(context: Context) {
        val ctx = context.applicationContext
        checkPace(ctx, ZonedDateTime.now())
        main.post { showNext(ctx) }
    }

    /**
     * Estimativa de cada contador (fotos da rua e satélite) no ritmo atual; sem ritmo ou com o limite já batido,
     * o contador fica de fora. Usada no pop-up e em Ajustes → Foto da próxima rua.
     */
    fun forecasts(context: Context, now: ZonedDateTime = ZonedDateTime.now()): List<PhotoForecast> {
        val ctx = context.applicationContext
        val month = StreetViewBudget.monthOf(now.toInstant().toEpochMilli(), now.zone)
        val street = OverlayPrefs.streetViewBudget(ctx).usedIn(month)
        val satellite = OverlayPrefs.satelliteBudget(ctx).usedIn(month)
        val (streetDays, satelliteDays) = synchronized(this) { days(ctx, PhotoKind.STREET) to days(ctx, PhotoKind.SATELLITE) }
        return listOfNotNull(
            PhotoPace.forecast(PhotoKind.STREET, street, StreetView.LIMIT_PER_MONTH, streetDays, now),
            PhotoPace.forecast(PhotoKind.SATELLITE, satellite, SatelliteView.LIMIT_PER_MONTH, satelliteDays, now),
        )
    }

    /** Foto da próxima rua ligada de verdade (opção e chave do Google). */
    private fun nextStreetOn(ctx: Context): Boolean =
        OverlayPrefs.isNextStreetOn(ctx) && OverlayPrefs.streetViewKey(ctx) != null

    private fun checkPace(ctx: Context, now: ZonedDateTime) {
        if (askPending) return
        if (PhotoPace.shouldAsk(forecasts(ctx, now), nextStreetOn(ctx), askedDay(ctx), now.toLocalDate())) askPending = true
    }

    private fun showNext(ctx: Context) {
        if (shown?.isShown == true) return
        val next = synchronized(this) { load(ctx).firstOrNull() }
        if (next != null) {
            showMilestone(ctx, next)
            return
        }
        if (askPending) showAsk(ctx)
    }

    private fun showMilestone(ctx: Context, next: PhotoMilestone) {
        val host = host(ctx) ?: return
        val view = PhotoAlertView(host)
        shown = view
        // A estimativa do mês junto do marco: no ritmo de agora, quando acaba.
        val pace = forecasts(ctx).firstOrNull { it.kind == next.kind }?.let { "\n\nNo ritmo de agora: ${PhotoPace.line(it)}." }
        val done = {
            shown = null
            synchronized(this) { save(ctx, load(ctx).filterNot { it == next }) }
            showNext(ctx)
        }
        view.show(next.title, next.message + pace.orEmpty(), alignStart = false, listOf(PhotoAlertView.Action("Fechar", primary = true, run = done)))
    }

    /** Pergunta do ritmo: só se ainda vale agora (opção ligada, acaba antes do mês fechar, não perguntado hoje). */
    private fun showAsk(ctx: Context) {
        val now = ZonedDateTime.now()
        val today = now.toLocalDate()
        val forecasts = forecasts(ctx, now)
        if (!PhotoPace.shouldAsk(forecasts, nextStreetOn(ctx), askedDay(ctx), today)) {
            askPending = false
            return
        }
        val host = host(ctx) ?: return
        val view = PhotoAlertView(host)
        shown = view
        fun closed() {
            shown = null
            showNext(ctx)
        }
        view.show(
            PhotoPace.ASK_TITLE,
            PhotoPace.askMessage(forecasts),
            alignStart = true,
            listOf(
                PhotoAlertView.Action(PhotoPace.TURN_OFF, primary = false) {
                    turnOffNextStreet(ctx)
                    closed()
                },
                PhotoAlertView.Action(PhotoPace.KEEP, primary = true) {
                    TripLog.add(ctx, "📷 Ritmo das fotos: foto da próxima rua mantida")
                    closed()
                },
            ),
        )
        if (!view.isShown) {
            shown = null
            return
        }
        askPending = false
        setAskedDay(ctx, today)
        val summary = forecasts.filter { it.beforeMonthEnd }.joinToString("; ") { PhotoPace.line(it) }
        TripLog.add(ctx, "📷 Ritmo das fotos: $summary — perguntei se mantém a foto da próxima rua")
    }

    /**
     * *Desativar*: a foto da próxima rua (e o teste dela) desliga na hora — o leitor para de ler a navegação e o
     * quadro some no próximo segundo. Fotos do Card, da notificação e de Atividades continuam.
     */
    private fun turnOffNextStreet(ctx: Context) {
        OverlayPrefs.setNextStreetOn(ctx, false)
        NavTurns.wanted = false
        NextStreetTester.stop(ctx)
        TripLog.add(ctx, "📷 Ritmo das fotos: foto da próxima rua desligada pelo aviso (Card e notificação seguem com foto)")
    }

    /** Janela da Acessibilidade (por cima até da Uber) ou, sem o leitor, a sobreposição comum. */
    private fun host(ctx: Context): OverlayHost? {
        OfferAccessibilityService.windowContext.value?.let { a11y ->
            a11y.getSystemService(WindowManager::class.java)?.let {
                return OverlayHost(a11y, it, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            }
        }
        if (!Settings.canDrawOverlays(ctx)) return null
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return null
        return OverlayHost(ctx, wm, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
    }

    private fun days(ctx: Context, kind: PhotoKind): PhotoDays =
        PhotoDays.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DAYS + kind.id, null))

    private fun saveDays(ctx: Context, kind: PhotoKind, days: PhotoDays) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DAYS + kind.id, days.encode()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao guardar as imagens do dia", e)
        }
    }

    private fun askedDay(ctx: Context): LocalDate? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ASKED, null)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun setAskedDay(ctx: Context, day: LocalDate) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ASKED, day.toString()).apply()
    }

    private fun load(ctx: Context): List<PhotoMilestone> =
        PhotoMilestones.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_QUEUE, null))

    private fun save(ctx: Context, queue: List<PhotoMilestone>) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_QUEUE, PhotoMilestones.encode(queue)).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao guardar o aviso de imagens", e)
        }
    }
}

/** O pop-up do [PhotoAlert]: título, texto e os botões. Recebe toque só nele; não some sozinho. */
private class PhotoAlertView(private val host: OverlayHost) {

    /** Um botão: fecha o pop-up e roda [run]. [primary] = cheio na cor do MApp; senão, contornado. */
    class Action(val label: String, val primary: Boolean, val run: () -> Unit)

    private val context = host.context
    private val density = context.resources.displayMetrics.density
    private var attached = false

    val isShown: Boolean get() = attached

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(WHITE)
        gravity = Gravity.CENTER
    }

    private val messageView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(INFO)
        gravity = Gravity.CENTER
        setLineSpacing(0f, 1.1f)
    }

    private val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

    private val box = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(BG)
            setStroke(dp(1), BORDER)
        }
        elevation = dp(8).toFloat()
        addView(titleView)
        addView(messageView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(12) })
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = dp(TOP_DP)
        title = "MApp – imagens do Google no mês"
    }

    fun show(title: String, message: String, alignStart: Boolean, actions: List<Action>) {
        titleView.text = title
        messageView.text = message
        messageView.gravity = if (alignStart) Gravity.START else Gravity.CENTER
        buttons.removeAllViews()
        actions.forEachIndexed { i, action ->
            buttons.addView(
                button(action),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(10) },
            )
        }
        box.minimumWidth = (context.resources.displayMetrics.widthPixels * 0.86).toInt().coerceAtMost(dp(MAX_WIDTH_DP))
        if (attached) return
        try {
            host.windowManager.addView(box, params)
            attached = true
        } catch (e: Exception) {
            Log.w("MApp/PhotoAlert", "Não foi possível mostrar o aviso de imagens", e)
        }
    }

    private fun button(action: Action) = TextView(context).apply {
        text = action.label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (action.primary) DARK else WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            if (action.primary) setColor(BUTTON_BG) else setStroke(dp(1), BUTTON_LINE)
        }
        isClickable = true
        setOnClickListener {
            if (!attached) return@setOnClickListener
            close()
            action.run()
        }
    }

    private fun close() {
        if (!attached) return
        try { host.windowManager.removeViewImmediate(box) } catch (e: Exception) { Log.w("MApp/PhotoAlert", "Falha ao fechar", e) }
        attached = false
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private companion object {
        const val TOP_DP = 96
        const val MAX_WIDTH_DP = 360
        val WHITE = 0xFFFFFFFF.toInt()
        val DARK = 0xFF07141B.toInt()
        val INFO = 0xFFE0F2F1.toInt()
        val BG = 0xF2202124.toInt()
        val BORDER = 0x33FFFFFF
        val BUTTON_BG = 0xFF5EE6D8.toInt()
        val BUTTON_LINE = 0x99FFFFFF.toInt()
    }
}
