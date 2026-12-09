package br.com.mapp.overlay

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import br.com.mapp.core.nav.NextStreetSize
import kotlin.math.hypot

/**
 * Quadro da **foto da próxima rua** (pedido do dono, 09/12/2026): no canto de cima, à direita — logo abaixo do
 * banner do Waze/Google Maps —, pequeno para não tapar a navegação. Embaixo da foto, a manobra ("↱ R. Leme ·
 * 450 m") e o crédito do Google.
 *
 * Toques (só no quadro; o resto da tela continua da navegação): **tocar** troca o tamanho — Muito pequena (30% da
 * largura) → Pequena (45%) → Média (75%) → Grande (100%) → Muito pequena, salvo como o tamanho dos Ajustes —,
 * **arrastar** muda de lugar, **segurar** fecha até a próxima manobra. O tamanho é relido a cada leitura: mudar
 * nos Ajustes vale na hora.
 *
 * **Posição:** onde o dedo larga o quadro fica salvo (`OverlayPrefs.nextStreetPosition`: distância da borda
 * direita e do topo) e é relido toda vez que o quadro abre — foto nova, navegação fechada e aberta, opção
 * desligada e ligada, celular reiniciado —, até *Voltar a foto para o canto* nos Ajustes. Num tamanho maior que
 * não caiba ali, o quadro encosta na borda só naquela vez; a posição salva não muda.
 */
class NextStreetView(
    private val host: OverlayHost,
    private val onDismiss: () -> Unit,
    private val onMoved: (x: Int, y: Int) -> Unit,
) {
    private val context = host.context
    private val windowManager: WindowManager = host.windowManager
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var attached = false
    /** Tamanho aplicado agora (null = ainda não aplicado). */
    private var size: NextStreetSize? = null

    val isShown: Boolean get() = attached

    private val image = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private val message = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(DIM)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(8), dp(8), dp(8))
        visibility = View.GONE
    }

    private val picture = FrameLayout(context).apply {
        setBackgroundColor(PHOTO_BG)
        addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(message, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private val label = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(WHITE)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), dp(4), dp(8), 0)
    }

    private val credit = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        setTextColor(DIM)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), 0, dp(8), dp(4))
    }

    private val box = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(BG)
            setStroke(dp(1), BORDER)
        }
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        elevation = dp(6).toFloat()
        addView(picture)
        addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(credit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        host.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        title = "MApp – foto da próxima rua"
    }

    // ---- toques
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var longFired = false
    private val longPress = Runnable {
        longFired = true
        hide()
        onDismiss()
    }

    init {
        box.setOnTouchListener { _, e -> onTouch(e) }
    }

    /**
     * Foto da rua + manobra embaixo. [whole] = imagem inteira, sem recorte (satélite: o logo e os créditos do
     * Google estão dentro dela).
     */
    fun showPhoto(bitmap: Bitmap, text: String, creditText: String, whole: Boolean = false) {
        image.scaleType = if (whole) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        image.setImageBitmap(bitmap)
        image.visibility = View.VISIBLE
        message.visibility = View.GONE
        label.text = text
        credit.text = creditText
        credit.visibility = if (creditText.isBlank()) View.GONE else View.VISIBLE
        attach()
    }

    /** Sem foto (rua sem Street View, sem internet…): o aviso no lugar da foto. */
    fun showMessage(text: String, msg: String) {
        image.setImageDrawable(null)
        image.visibility = View.GONE
        message.text = msg
        message.visibility = View.VISIBLE
        label.text = text
        credit.visibility = View.GONE
        attach()
    }

    /** Distância nova da mesma manobra (e o tamanho, se mudou nos Ajustes). */
    fun update(text: String) {
        if (label.text?.toString() != text) label.text = text
        if (attached && applySize()) keepOnScreen()
    }

    fun hide() {
        handler.removeCallbacks(longPress)
        if (!attached) return
        try {
            windowManager.removeViewImmediate(box)
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao fechar a foto da próxima rua", e)
        }
        attached = false
        image.setImageDrawable(null)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        hide()
    }

    private fun attach() {
        applySize()
        if (attached) {
            keepOnScreen()
            return
        }
        val saved = OverlayPrefs.nextStreetPosition(context)
        params.x = saved?.first ?: dp(MARGIN_DP)
        params.y = saved?.second ?: (screenHeight() * DEFAULT_TOP_FRACTION).toInt()
        clampPosition()
        try {
            windowManager.addView(box, params)
            attached = true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível mostrar a foto da próxima rua", e)
        }
    }

    /**
     * Largura pelo tamanho salvo (Pequena/Média/Grande, Ajustes ou toque); foto em 4:3. true = mudou (o quadro
     * precisa ser refeito na tela).
     */
    private fun applySize(): Boolean {
        val wanted = OverlayPrefs.nextStreetSize(context)
        if (wanted == size) return false
        size = wanted
        val width = (screenWidth() * wanted.widthFraction).toInt().coerceAtLeast(dp(MIN_WIDTH_DP))
        picture.layoutParams = LinearLayout.LayoutParams(width, width * 3 / 4)
        label.maxWidth = width
        credit.maxWidth = width
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (wanted.widthFraction >= BIG_TEXT_FRACTION) 14f else 12f)
        return true
    }

    /** Depois de crescer, o quadro não pode passar da borda de baixo nem da esquerda. */
    private fun keepOnScreen() {
        clampPosition()
        updateLayout()
    }

    private fun clampPosition() {
        val width = (screenWidth() * (size ?: NextStreetSize.DEFAULT).widthFraction).toInt()
        val height = width * 3 / 4 + dp(CAPTION_DP)
        params.y = params.y.coerceIn(0, (screenHeight() - height).coerceAtLeast(0))
        params.x = params.x.coerceIn(0, (screenWidth() - width).coerceAtLeast(0))
    }

    private fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                startX = params.x
                startY = params.y
                dragging = false
                longFired = false
                handler.postDelayed(longPress, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && hypot(dx, dy) > touchSlop) {
                    dragging = true
                    handler.removeCallbacks(longPress)
                }
                if (dragging && attached) {
                    // Preso à direita: arrastar para a direita diminui a distância da borda.
                    params.x = (startX - dx).toInt().coerceIn(0, (screenWidth() - box.width).coerceAtLeast(0))
                    params.y = (startY + dy).toInt().coerceIn(0, (screenHeight() - box.height).coerceAtLeast(0))
                    updateLayout()
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                when {
                    longFired -> Unit
                    dragging -> onMoved(params.x, params.y)
                    else -> {
                        // Próximo tamanho, salvo: vale também para as próximas fotos e aparece nos Ajustes.
                        val next = (size ?: OverlayPrefs.nextStreetSize(context)).next()
                        OverlayPrefs.setNextStreetSize(context, next)
                        applySize()
                        keepOnScreen()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                // O sistema tirou o toque no meio do arrasto: guarda onde o quadro ficou.
                if (dragging && !longFired) onMoved(params.x, params.y)
            }
        }
        return true
    }

    private fun updateLayout() {
        if (!attached) return
        try {
            windowManager.updateViewLayout(box, params)
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao mover a foto da próxima rua", e)
        }
    }

    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels

    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    private fun dp(v: Int): Int = (v * density).toInt()

    private companion object {
        const val TAG = "MApp/NextStreet"

        /** Logo abaixo do banner da manobra do Google Maps/Waze (print do dono: banner até ~22% da altura). */
        const val DEFAULT_TOP_FRACTION = 0.24
        const val MARGIN_DP = 8
        const val MIN_WIDTH_DP = 110

        /** Altura da manobra + crédito embaixo da foto (para não passar da borda de baixo). */
        const val CAPTION_DP = 40

        /** A partir desta largura a manobra embaixo da foto fica com letra maior. */
        const val BIG_TEXT_FRACTION = 0.7
        const val LONG_PRESS_MS = 650L
        val WHITE = 0xFFFFFFFF.toInt()
        val DIM = 0xFFB0BEC5.toInt()
        val BG = 0xEE14232B.toInt()
        val PHOTO_BG = 0xFF0B161C.toInt()
        val BORDER = 0x667FD8EA
    }
}
