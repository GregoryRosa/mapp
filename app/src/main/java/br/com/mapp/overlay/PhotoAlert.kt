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
import br.com.mapp.core.geo.PhotoKind
import br.com.mapp.core.geo.PhotoMilestone
import br.com.mapp.core.geo.PhotoMilestones
import br.com.mapp.core.geo.StreetViewBudget
import br.com.mapp.reader.OfferAccessibilityService

/**
 * **Aviso a cada 1.000 imagens do Google no mês** (pedido do dono, 09/12/2026; regras em
 * `core/geo/PhotoMilestones`): fotos da rua e satélite contam cada um no seu contador. O pop-up fica no alto da
 * tela, por cima de qualquer app, e **não fecha sozinho** — só no botão *Fechar*. Marco atingido sem onde
 * mostrar (leitor desligado e sem "Sobrepor outros apps") fica guardado e aparece na próxima imagem ou quando o
 * copiloto liga. Vários marcos: um de cada vez.
 */
object PhotoAlert {

    private const val TAG = "MApp/PhotoAlert"
    private const val PREFS = "mapp_photo_alert"
    private const val KEY_QUEUE = "queue"

    private val main = Handler(Looper.getMainLooper())
    private var shown: PhotoAlertView? = null

    /** Chamado depois de gastar uma imagem do contador [kind] (qualquer thread). */
    fun spent(context: Context, kind: PhotoKind, month: String, before: StreetViewBudget, after: StreetViewBudget) {
        val milestone = PhotoMilestones.crossed(kind, month, before, after) ?: return
        val ctx = context.applicationContext
        synchronized(this) {
            val queue = PhotoMilestones.enqueue(load(ctx), milestone)
            save(ctx, queue)
        }
        TripLog.add(ctx, "📷 Marco de imagens do Google: ${milestone.title.substringAfter(' ')}")
        main.post { showNext(ctx) }
    }

    /** Mostra o aviso guardado, se houver (copiloto ligou, janela do MApp trocou). Main thread. */
    fun showPending(context: Context) {
        val ctx = context.applicationContext
        main.post { showNext(ctx) }
    }

    private fun showNext(ctx: Context) {
        if (shown?.isShown == true) return
        val next = synchronized(this) { load(ctx).firstOrNull() } ?: return
        val host = host(ctx) ?: return
        val view = PhotoAlertView(host)
        shown = view
        view.show(next) {
            shown = null
            synchronized(this) { save(ctx, load(ctx).filterNot { it == next }) }
            showNext(ctx)
        }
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

/** O pop-up do [PhotoAlert]: título, texto e *Fechar*. Recebe toque só nele; não some sozinho. */
private class PhotoAlertView(private val host: OverlayHost) {

    private val context = host.context
    private val density = context.resources.displayMetrics.density
    private var attached = false
    private var onClose: (() -> Unit)? = null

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

    private val closeButton = TextView(context).apply {
        text = "Fechar"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(DARK)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(BUTTON_BG) }
        isClickable = true
        setOnClickListener { close() }
    }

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
        addView(closeButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(12) })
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

    fun show(milestone: PhotoMilestone, onClose: () -> Unit) {
        this.onClose = onClose
        titleView.text = milestone.title
        messageView.text = milestone.message
        box.minimumWidth = (context.resources.displayMetrics.widthPixels * 0.86).toInt().coerceAtMost(dp(MAX_WIDTH_DP))
        if (attached) return
        try {
            host.windowManager.addView(box, params)
            attached = true
        } catch (e: Exception) {
            Log.w("MApp/PhotoAlert", "Não foi possível mostrar o aviso de imagens", e)
            this.onClose = null
        }
    }

    private fun close() {
        if (attached) {
            try { host.windowManager.removeViewImmediate(box) } catch (e: Exception) { Log.w("MApp/PhotoAlert", "Falha ao fechar", e) }
            attached = false
        }
        val cb = onClose ?: return
        onClose = null
        cb()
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
    }
}
