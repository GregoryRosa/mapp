package br.com.mapp.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import br.com.mapp.core.bubble.BubbleInfo
import br.com.mapp.core.bubble.BubbleLines
import br.com.mapp.core.bubble.BubbleSide
import kotlin.math.abs

/**
 * Editor das linhas em volta do "M" (painel ⚙ do botão), no jeito do Card: os espaços ficam em cima
 * e embaixo de um "M" de exemplo, na mesma posição das linhas de verdade, e os itens disponíveis vêm
 * embaixo. **Cada espaço é uma posição**: qualquer um recebe item e os outros podem ficar em branco.
 * **Toque** num item disponível e depois num espaço; toque num item colocado para tirar (a linha fica
 * em branco); ou **segure e arraste** — para um espaço vazio muda de lugar, para um ocupado troca, de
 * volta para os disponíveis tira. Salva na hora ([onChange]). Só View comum: o painel é uma janela do
 * overlay (sem Compose).
 *
 * **Nunca tirar da tela a View que está sob o dedo** (causa do app fechando ao segurar e arrastar, 05/12/2026):
 * a lista de disponíveis só é refeita fora do toque ([requestRebuild], depois do gesto, pelo `post`).
 * Refazer no meio do toque fazia o Android cancelar o item tocado, o cancelamento refazia a lista de novo
 * dentro da primeira reconstrução e o `LinearLayout` ficava com filhos nulos → NullPointerException.
 */
@SuppressLint("ClickableViewAccessibility")
internal class BubbleLinesEditor(
    private val context: Context,
    private val onChange: (BubbleLines) -> Unit,
) {
    /** Espaço de uma linha: lado e posição a partir do "M" (0 = colada no botão). */
    private data class Slot(val side: BubbleSide, val index: Int)

    /** Item sendo arrastado e de onde veio (null = dos disponíveis). */
    private class Drag(val info: BubbleInfo, val from: Slot?)

    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()

    private var lines: BubbleLines = BubbleLines.DEFAULT
    private var selected: BubbleInfo? = null
    private var drag: Drag? = null
    private var hovered: Slot? = null

    /** Dedo em cima de um item (espaço ou disponível): a lista de disponíveis não é refeita. */
    private var touching = false
    /** Itens da lista de disponíveis montada agora (null = ainda não montada) e as Views deles. */
    private var built: List<BubbleInfo>? = null
    private val chips = mutableMapOf<BubbleInfo, TextView>()
    private var rebuildPosted = false

    private val slots: Map<Slot, TextView> = BubbleSide.entries.flatMap { side ->
        (0 until BubbleLines.SLOTS).map { i -> Slot(side, i) }
    }.associateWith { slot -> slotView(slot) }

    private val availableBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val availableCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(8))
        background = rounded(AVAILABLE_BG, 10)
        addView(text(11f, SECONDARY).apply { text = "DISPONÍVEIS — TOQUE OU SEGURE E ARRASTE PARA UMA LINHA" })
        addView(availableBox, full(4))
    }

    /** Item que segue o dedo no arrasto. */
    private val ghost = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(SELECTED_TEXT)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = rounded(SELECTED_BG, 12)
        elevation = dp(8).toFloat()
        visibility = View.GONE
    }

    val view: FrameLayout = FrameLayout(context).apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(12f, WHITE).apply { text = "Em cima do M" })
            // De cima para baixo: a linha de fora primeiro, a colada no "M" por último.
            for (i in BubbleLines.SLOTS - 1 downTo 0) addView(slots.getValue(Slot(BubbleSide.TOP, i)), full(4))
            addView(mBadge(), LinearLayout.LayoutParams(dp(M_DP), dp(M_DP)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(6)
                bottomMargin = dp(2)
            })
            for (i in 0 until BubbleLines.SLOTS) addView(slots.getValue(Slot(BubbleSide.BOTTOM, i)), full(4))
            addView(text(12f, WHITE).apply { text = "Embaixo do M" }, full(4))
            addView(availableCard, full(10))
            addView(text(11f, SECONDARY).apply {
                text = "Cada linha é uma posição: pode deixar qualquer uma em branco. Aceitação e cancelamento são da Uber (detalhes em Taxas da Uber, abaixo)."
            }, full(6))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(ghost, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Mostra [l] (estilo salvo, ou depois de "Restaurar padrão"). Ignorado no meio de um arrasto. */
    fun bind(l: BubbleLines) {
        if (drag != null) return
        if (l == lines && built != null) return
        lines = l
        if (selected?.let { it in l } == true) selected = null
        render()
    }

    // ------------------------------------------------------------------ ações

    private fun update(l: BubbleLines) {
        selected = null
        if (l != lines) {
            lines = l
            onChange(l)
        }
        render()
    }

    private fun itemAt(slot: Slot): BubbleInfo? = lines.side(slot.side).getOrNull(slot.index)

    private fun tapSlot(slot: Slot) {
        val sel = selected
        val occupant = itemAt(slot)
        when {
            sel != null -> update(lines.place(sel, slot.side, slot.index))
            occupant != null -> update(lines.remove(occupant))
        }
    }

    private fun tapChip(info: BubbleInfo) {
        selected = if (selected == info) null else info
        render()
    }

    // ------------------------------------------------------------------ arrastar

    private fun startDrag(info: BubbleInfo, from: Slot?, rawX: Float, rawY: Float) {
        drag = Drag(info, from)
        selected = null
        ghost.text = info.label
        ghost.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        ghost.visibility = View.VISIBLE
        moveDrag(rawX, rawY)
        render()
    }

    private fun moveDrag(rawX: Float, rawY: Float) {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val w = ghost.width.takeIf { it > 0 } ?: ghost.measuredWidth
        val h = ghost.height.takeIf { it > 0 } ?: ghost.measuredHeight
        ghost.x = rawX - loc[0] - w / 2f
        ghost.y = rawY - loc[1] - h - dp(10)
        val over = slotAt(rawX, rawY)
        if (over != hovered) {
            hovered = over
            render()
        }
    }

    private fun endDrag(rawX: Float, rawY: Float) {
        val d = drag ?: return
        drag = null
        hovered = null
        ghost.visibility = View.GONE
        val target = slotAt(rawX, rawY)
        when {
            target != null -> update(lines.place(d.info, target.side, target.index))
            d.from != null && availableCard.isUnder(rawX, rawY) -> update(lines.remove(d.info))
            else -> render()
        }
    }

    private fun cancelDrag() {
        drag = null
        hovered = null
        ghost.visibility = View.GONE
        render()
    }

    private fun slotAt(rawX: Float, rawY: Float): Slot? = slots.entries.firstOrNull { it.value.isUnder(rawX, rawY) }?.key

    private fun View.isUnder(rawX: Float, rawY: Float): Boolean {
        if (!isShown) return false
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        return rawX >= loc[0] && rawX < loc[0] + width && rawY >= loc[1] && rawY < loc[1] + height
    }

    /**
     * Toque curto = [onTap]; segurar (sem mexer) = arrastar [info] (null = nada a arrastar, ex.: espaço
     * vazio). Ao começar o arrasto o painel para de rolar com o dedo.
     */
    private fun View.tapOrDrag(info: () -> BubbleInfo?, from: Slot?, onTap: () -> Unit) {
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var moved = false
        val press = Runnable {
            val item = info() ?: return@Runnable
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            startDrag(item, from, lastX, lastY)
        }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; lastX = downX; lastY = downY
                    moved = false
                    touching = true
                    v.postDelayed(press, longPressMs)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = e.rawX; lastY = e.rawY
                    if (drag != null) {
                        moveDrag(e.rawX, e.rawY)
                    } else if (!moved && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) {
                        moved = true
                        v.removeCallbacks(press)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(press)
                    touching = false
                    if (drag != null) endDrag(e.rawX, e.rawY) else if (!moved) onTap()
                    requestRebuild()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(press)
                    touching = false
                    if (drag != null) cancelDrag()
                    requestRebuild()
                    true
                }
                else -> false
            }
        }
    }

    // ------------------------------------------------------------------ desenho

    /** Espaços e cores dos disponíveis na hora; a lista de disponíveis só é refeita fora do toque. */
    private fun render() {
        val dragging = drag
        slots.forEach { (slot, v) ->
            val item = itemAt(slot)
            v.text = item?.label ?: "+"
            v.setTextColor(if (item != null) WHITE else OUTLINE)
            v.alpha = if (dragging?.from == slot) DRAGGED_ALPHA else 1f
            val highlight = slot == hovered || selected != null || dragging != null
            val bg = v.background as GradientDrawable
            bg.setColor(if (item != null) FILLED_BG else EMPTY_BG)
            bg.setStroke(dp(if (highlight) 2 else 1), if (highlight) SELECTED_BG else OUTLINE)
        }
        paintChips()
        requestRebuild()
    }

    /** Selecionado em verde-água; o que está sendo arrastado fica apagado no lugar. */
    private fun paintChips() {
        chips.forEach { (info, chip) ->
            val on = selected == info
            chip.setTextColor(if (on) SELECTED_TEXT else WHITE)
            (chip.background as GradientDrawable).setColor(if (on) SELECTED_BG else CHIP_BG)
            chip.alpha = if (drag?.info == info) DRAGGED_ALPHA else 1f
        }
    }

    /**
     * Refaz a lista de disponíveis quando ela mudou — **nunca no meio de um toque** (ver a nota da
     * classe): com o dedo em cima de um item espera o gesto acabar; com o painel aberto vai pelo `post`,
     * fora do tratamento do toque.
     */
    private fun requestRebuild() {
        if (lines.available == built) return
        if (!view.isAttachedToWindow) {
            if (drag == null && !touching) rebuildAvailable()
            return
        }
        if (rebuildPosted) return
        rebuildPosted = true
        view.post {
            rebuildPosted = false
            if (drag == null && !touching && lines.available != built) rebuildAvailable()
        }
    }

    private fun rebuildAvailable() {
        val items = lines.available
        built = items
        chips.clear()
        availableBox.removeAllViews()
        if (items.isEmpty()) {
            availableBox.addView(text(11f, SECONDARY).apply { text = "Todos os itens já estão em volta do M." })
        }
        items.chunked(2).forEach { row ->
            availableBox.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                row.forEachIndexed { i, info ->
                    val c = chip(info).also { chips[info] = it }
                    addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(6) })
                }
                if (row.size == 1) addView(View(context), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(6) })
            }, full(4))
        }
        paintChips()
    }

    private fun slotView(slot: Slot) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(SLOT_DP)
        background = rounded(EMPTY_BG, 10)
        contentDescription = "${slot.side.label}, linha ${slot.index + 1} a partir do M"
        tapOrDrag(info = { itemAt(slot) }, from = slot) { tapSlot(slot) }
    }

    private fun chip(info: BubbleInfo) = TextView(context).apply {
        text = info.label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(CHIP_DP)
        setPadding(dp(6), 0, dp(6), 0)
        setTextColor(WHITE)
        background = rounded(CHIP_BG, 10)
        tapOrDrag(info = { info }, from = null) { tapChip(info) }
    }

    /** "M" de exemplo entre as linhas de cima e as de baixo. */
    private fun mBadge() = TextView(context).apply {
        text = "M"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(TEAL)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF000000.toInt())
            setStroke(dp(2), TEAL)
        }
    }

    private fun text(sizeSp: Float, color: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun full(topMarginDp: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(topMarginDp) }

    private fun dp(v: Int): Int = (v * density).toInt()

    private companion object {
        const val SLOT_DP = 34
        const val CHIP_DP = 38
        const val M_DP = 40
        const val DRAGGED_ALPHA = 0.35f
        val WHITE = 0xFFFFFFFF.toInt()
        val SECONDARY = 0xFFBDBDBD.toInt()
        val OUTLINE = 0xFF8A8F94.toInt()
        val EMPTY_BG = 0xFF26282B.toInt()
        val FILLED_BG = 0xFF3C4043.toInt()
        val CHIP_BG = 0xFF3C4043.toInt()
        val AVAILABLE_BG = 0xFF26282B.toInt()
        val TEAL = 0xFF5EE6D8.toInt()
        val SELECTED_BG = 0xFF5EE6D8.toInt()
        val SELECTED_TEXT = 0xFF07141B.toInt()
    }
}
