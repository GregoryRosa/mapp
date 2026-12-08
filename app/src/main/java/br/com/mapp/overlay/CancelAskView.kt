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
import android.widget.LinearLayout
import android.widget.TextView
import android.view.WindowManager

/**
 * Aviso pequeno **"Quem cancelou?"** quando o copiloto vê uma corrida aceita acabar sem embarque
 * (pedido do dono, 01/12/2026): a Uber só conta na taxa de cancelamento o que o motorista cancelou, e o
 * MApp não tem como saber pela tela. Botões **Fui eu**, **Passageiro** e **Não foi cancelada** (a
 * corrida continua: o motorista só saiu da tela dela — ela volta para a jornada); some sozinho depois
 * de [ASK_MS] (sem resposta = conta como do motorista, o mesmo que a Uber faria se foi ele). Janela no
 * alto da tela, recebe toque só nela (o resto passa para o app de corrida). Uma pergunta por vez: a
 * nova fecha a anterior como sem resposta. Só pergunta e grava — nunca toca na Uber.
 *
 * **Aviso do passageiro** (07/12/2026): quando a Uber mostra na tela que a corrida foi cancelada, quem
 * cancelou foi o passageiro — o aviso só confirma ("Passageiro cancelou"), some em [RIDER_MS] e sem
 * resposta fica do passageiro; os botões continuam para corrigir.
 */
class CancelAskView(private val host: OverlayHost) {

    /** Resposta do aviso. */
    enum class Answer { DRIVER, RIDER, NOT_CANCELLED, NO_ANSWER }


    private val context = host.context
    private val windowManager: WindowManager = host.windowManager
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var attached = false
    /** Pergunta na tela: [answer] recebe a resposta ([Answer.NO_ANSWER] quando some sozinha). */
    private var answer: ((Answer) -> Unit)? = null

    /** Há pergunta na tela esperando resposta. */
    val isAsking: Boolean get() = answer != null

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(WHITE)
        gravity = Gravity.CENTER
    }

    private val hint = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(SECONDARY)
        gravity = Gravity.CENTER
        text = ASK_HINT
    }

    private val box = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(BG)
            setStroke(dp(1), BORDER)
        }
        elevation = dp(8).toFloat()
        addView(titleView)
        addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Fui eu", DRIVER_BG, WHITE) { close(Answer.DRIVER) }, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(button("Passageiro", RIDER_BG, DARK) { close(Answer.RIDER) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        addView(
            button("Não foi cancelada", KEEP_BG, WHITE) { close(Answer.NOT_CANCELLED) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(8) },
        )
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
        title = "MApp – quem cancelou"
    }

    private val timeout = Runnable { close(Answer.NO_ANSWER) }

    /**
     * Pergunta quem cancelou a corrida [label] ("UberX R$ 12,50"); [onAnswer] recebe a resposta.
     * [riderSaid] = a Uber avisou na tela que o passageiro cancelou: só confirma, por menos tempo.
     */
    fun ask(label: String, riderSaid: Boolean = false, onAnswer: (Answer) -> Unit) {
        close(Answer.NO_ANSWER) // pergunta anterior sem resposta
        answer = onAnswer
        if (riderSaid) {
            titleView.text = "Passageiro cancelou · $label"
            hint.text = "A Uber avisou na tela: não conta na sua taxa de cancelamento. Foi você ou a corrida continua? Toque abaixo."
        } else {
            titleView.text = "Corrida cancelada · $label\nQuem cancelou?"
            hint.text = ASK_HINT
        }
        box.minimumWidth = (context.resources.displayMetrics.widthPixels * 0.8).toInt().coerceAtMost(dp(MAX_WIDTH_DP))
        handler.postDelayed(timeout, if (riderSaid) RIDER_MS else ASK_MS)
        if (attached) return
        try {
            windowManager.addView(box, params)
            attached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível perguntar quem cancelou", e)
        }
    }

    /** Responde a pergunta aberta sem o toque (a tela da corrida voltou: [Answer.NOT_CANCELLED]). */
    fun respond(a: Answer) = close(a)

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        answer = null // copiloto parando: a pergunta aberta fica como do motorista (já é o que está gravado)
        detach()
    }

    private fun close(a: Answer) {
        handler.removeCallbacks(timeout)
        val cb = answer ?: return
        answer = null
        detach()
        cb(a)
    }

    private fun detach() {
        if (!attached) return
        try { windowManager.removeViewImmediate(box) } catch (e: Exception) { Log.w(TAG, "Falha ao fechar a pergunta", e) }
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
        const val TAG = "MApp/CancelAsk"
        /** Sem resposta neste tempo, a pergunta some e o cancelamento fica como do motorista. */
        const val ASK_MS = 120_000L
        /** Aviso do passageiro (a Uber já disse quem cancelou): some antes. */
        const val RIDER_MS = 30_000L
        const val ASK_HINT = "Só o que você cancelou conta na taxa de cancelamento da Uber. Corrida continua? Toque em Não foi cancelada."
        const val TOP_DP = 72
        const val MAX_WIDTH_DP = 340
        val WHITE = 0xFFFFFFFF.toInt()
        val DARK = 0xFF07141B.toInt()
        val SECONDARY = 0xFFBDBDBD.toInt()
        val BG = 0xF2202124.toInt()
        val BORDER = 0x33FFFFFF
        val DRIVER_BG = 0xFF3C4043.toInt()
        val RIDER_BG = 0xFF5EE6D8.toInt()
        val KEEP_BG = 0xFF2E5E4E.toInt()
    }
}
