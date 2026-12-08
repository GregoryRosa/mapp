package br.com.mapp.overlay

import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pop-up **"Ir para lá?"** (tarefas 33 e 40, pedido do dono em 08/12/2026), no mesmo jeito do
 * "Quem cancelou?": parado há X min sem oferta, ou corrida finalizada sem outra na fila, o MApp mostra a
 * zona quente mais próxima que vale a pena, com os números dela (`core/heat/ZoneSuggest.lines`).
 * **Ir** abre a rota no app de navegação escolhido; **Agora não** fecha. Some sozinho em [ASK_MS] e
 * fecha quando chega oferta nova ([dismiss]). Janela no alto da tela, recebe toque só nela — nunca
 * toca na Uber.
 */
class GoToZoneAskView(private val host: OverlayHost) {

    private val context = host.context
    private val windowManager: WindowManager = host.windowManager
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var attached = false
    /** Resposta: true = ir, false = agora não, null = sumiu sozinho ou fechado por oferta nova. */
    private var answer: ((Boolean?) -> Unit)? = null

    val isAsking: Boolean get() = answer != null

    private val reasonView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(SECONDARY)
        gravity = Gravity.CENTER
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(WHITE)
        gravity = Gravity.CENTER
    }

    private val infoView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(INFO)
        gravity = Gravity.CENTER
        setLineSpacing(0f, 1.1f)
    }

    private val goButton = button("Ir", GO_BG, DARK) { close(true) }

    private val box = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(BG)
            setStroke(dp(1), BORDER)
        }
        elevation = dp(8).toFloat()
        addView(reasonView)
        addView(titleView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        addView(infoView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(goButton, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(button("Agora não", NO_BG, WHITE) { close(false) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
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
        title = "MApp – ir para a zona?"
    }

    private val timeout = Runnable { close(null) }

    /**
     * Pergunta se quer ir: [reason] = por que perguntou ("Corrida finalizada, nada na fila"), [place] =
     * nome do lugar, [lines] = números da zona, [navLabel] = app que abre a rota.
     */
    fun ask(reason: String, place: String, lines: List<String>, navLabel: String, onAnswer: (Boolean?) -> Unit) {
        close(null)
        answer = onAnswer
        reasonView.text = reason
        titleView.text = "Ir para $place?"
        infoView.text = lines.joinToString("\n")
        goButton.text = "Ir ($navLabel)"
        box.minimumWidth = (context.resources.displayMetrics.widthPixels * 0.86).toInt().coerceAtMost(dp(MAX_WIDTH_DP))
        handler.postDelayed(timeout, ASK_MS)
        if (attached) return
        try {
            windowManager.addView(box, params)
            attached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível sugerir a zona", e)
            answer = null
            handler.removeCallbacks(timeout)
        }
    }

    /** Fecha sem resposta (oferta nova chegou, corrida começou). */
    fun dismiss() = close(null)

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        answer = null
        detach()
    }

    private fun close(a: Boolean?) {
        handler.removeCallbacks(timeout)
        val cb = answer ?: return
        answer = null
        detach()
        cb(a)
    }

    private fun detach() {
        if (!attached) return
        try { windowManager.removeViewImmediate(box) } catch (e: Exception) { Log.w(TAG, "Falha ao fechar a sugestão", e) }
        attached = false
    }

    private fun button(label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(fg)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(bg) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private companion object {
        const val TAG = "MApp/GoToZone"
        /** Sem resposta neste tempo, a sugestão some. */
        const val ASK_MS = 120_000L
        const val TOP_DP = 72
        const val MAX_WIDTH_DP = 360
        val WHITE = 0xFFFFFFFF.toInt()
        val DARK = 0xFF07141B.toInt()
        val SECONDARY = 0xFFBDBDBD.toInt()
        val INFO = 0xFFE0F2F1.toInt()
        val BG = 0xF2202124.toInt()
        val BORDER = 0x33FFFFFF
        val GO_BG = 0xFF5EE6D8.toInt()
        val NO_BG = 0xFF3C4043.toInt()
    }
}
