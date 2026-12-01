package br.com.mapp.core.bubble

import br.com.mapp.core.accept.RateTone
import br.com.mapp.core.accept.RideRate
import br.com.mapp.core.shift.ShiftMath

/** Informações que podem ir nas linhas em volta do botão "M" (painel ⚙ → Informações em volta do M). */
enum class BubbleInfo(val id: String, val label: String) {
    KM("km", "Km rodados"),
    CAR_COST("cost", "Custo do carro"),
    GROSS("gross", "Valor bruto"),
    NET("net", "Lucro líquido"),
    GOAL("goal", "Meta do dia"),
    ACCEPTANCE("accept", "Aceitação %"),
    CANCELLATION("cancel", "Cancelamento %"),
    RIDES("rides", "Corridas"),
    PER_KM("per_km", "R$/km"),
    PER_HOUR("per_hour", "R$/hora"),
    ;

    companion object {
        fun fromId(id: String): BubbleInfo? = entries.firstOrNull { it.id == id }
    }
}

/** Lado do "M" onde fica a linha. */
enum class BubbleSide(val label: String) {
    TOP("Em cima do M"),
    BOTTOM("Embaixo do M"),
}

/**
 * O que aparece em volta do "M": até [SLOTS] linhas em cima e [SLOTS] embaixo, uma informação por
 * linha, sem repetir. As listas vão **do "M" para fora** (`top[0]` = linha colada em cima do botão,
 * `bottom[0]` = colada embaixo) e não têm buracos. Mesmo jeito do Card ([br.com.mapp.core.card.CardLayout]):
 * espaço vazio recebe o item no fim da lista; espaço ocupado troca de lugar ou substitui.
 */
data class BubbleLines(
    val top: List<BubbleInfo>,
    val bottom: List<BubbleInfo>,
) {
    fun side(side: BubbleSide): List<BubbleInfo> = if (side == BubbleSide.TOP) top else bottom

    /** Itens que ainda não estão em nenhuma linha. */
    val available: List<BubbleInfo> get() = BubbleInfo.entries.filter { it !in top && it !in bottom }

    val isEmpty: Boolean get() = top.isEmpty() && bottom.isEmpty()

    operator fun contains(info: BubbleInfo): Boolean = info in top || info in bottom

    fun positionOf(info: BubbleInfo): Pair<BubbleSide, Int>? {
        top.indexOf(info).takeIf { it >= 0 }?.let { return BubbleSide.TOP to it }
        bottom.indexOf(info).takeIf { it >= 0 }?.let { return BubbleSide.BOTTOM to it }
        return null
    }

    /**
     * Coloca [info] no espaço [index] de [side]. Vazio: vai para o fim da lista (a próxima linha a partir
     * do "M"). Ocupado: troca de lugar com quem estava lá (se [info] vinha de outro espaço) ou devolve o
     * ocupante para os disponíveis.
     */
    fun place(info: BubbleInfo, side: BubbleSide, index: Int): BubbleLines {
        val from = positionOf(info)
        val lists = mutableMapOf(BubbleSide.TOP to top.toMutableList(), BubbleSide.BOTTOM to bottom.toMutableList())
        val target = lists.getValue(side)
        val occupant = target.getOrNull(index)
        if (occupant == info) return this
        if (occupant == null) {
            if (from == null && target.size >= SLOTS) return this
            from?.let { (s, i) -> lists.getValue(s).removeAt(i) }
            if (lists.getValue(side).size >= SLOTS) return this
            lists.getValue(side).add(info)
        } else if (from != null) {
            lists.getValue(from.first)[from.second] = occupant
            target[index] = info
        } else {
            target[index] = info
        }
        return BubbleLines(lists.getValue(BubbleSide.TOP), lists.getValue(BubbleSide.BOTTOM))
    }

    fun remove(info: BubbleInfo): BubbleLines = BubbleLines(top - info, bottom - info)

    /** "cost,km|gross,goal" (dentro do texto do [BubbleStyle]: sem ';' nem '='). */
    fun encode(): String = top.joinToString(",") { it.id } + "|" + bottom.joinToString(",") { it.id }

    companion object {
        /** Linhas de cada lado. */
        const val SLOTS = 3

        /** Como era antes: km e custo em cima (custo colado no "M"), valor bruto e meta embaixo. */
        val DEFAULT = BubbleLines(
            top = listOf(BubbleInfo.CAR_COST, BubbleInfo.KM),
            bottom = listOf(BubbleInfo.GROSS, BubbleInfo.GOAL),
        )

        /** Versão antiga (escolha Bruto/Líquido do número embaixo do "M"): líquido no lugar do bruto. */
        fun legacy(showNet: Boolean): BubbleLines =
            if (showNet) DEFAULT.copy(bottom = listOf(BubbleInfo.NET, BubbleInfo.GOAL)) else DEFAULT

        /** Lê o que [encode] gravou; null = texto ausente ou estragado. */
        fun decode(text: String?): BubbleLines? {
            val parts = text?.split('|')?.takeIf { it.size == 2 } ?: return null
            fun items(s: String) = s.split(',').mapNotNull { BubbleInfo.fromId(it.trim()) }.distinct()
            val top = items(parts[0]).take(SLOTS)
            val bottom = items(parts[1]).filter { it !in top }.take(SLOTS)
            return BubbleLines(top, bottom)
        }
    }
}

/** Números do dia de trabalho e taxas da Uber para os textos em volta do "M". */
data class BubbleValues(
    val km: Double = 0.0,
    val carCost: Double = 0.0,
    val gross: Double = 0.0,
    /** Lucro líquido do dia (com o adiantamento da meta batida). */
    val net: Double = 0.0,
    val goal: Double? = null,
    val goalReached: Boolean = false,
    val rides: Int = 0,
    val perKm: Double? = null,
    val perHour: Double? = null,
    val acceptance: RideRate? = null,
    val acceptanceTone: RateTone = RateTone.NONE,
    val cancellation: RideRate? = null,
    val cancellationTone: RateTone = RateTone.NONE,
)

/** Cor de cada texto (a View escolhe a cor de verdade). */
enum class BubbleTone { KM, COST, VALUE, NEGATIVE, GOAL_REACHED, TARGET, PLAIN, GOOD, NEAR, BAD }

data class BubbleText(val info: BubbleInfo, val text: String, val tone: BubbleTone)

/** Textos das linhas em volta do "M". */
object BubbleTexts {

    /**
     * Textos de cada lado, do "M" para fora. Item sem valor (meta sem meta definida) não ocupa linha: as
     * de fora chegam mais perto do botão.
     */
    fun of(lines: BubbleLines, v: BubbleValues): Pair<List<BubbleText>, List<BubbleText>> =
        lines.top.mapNotNull { text(it, lines, v) } to lines.bottom.mapNotNull { text(it, lines, v) }

    /**
     * Valor bruto e líquido sozinhos ficam só com o número (como antes); os dois juntos, o líquido ganha
     * "líq". Meta batida pinta de lilás o líquido (ou o bruto, sem o líquido nas linhas).
     */
    fun text(info: BubbleInfo, lines: BubbleLines, v: BubbleValues): BubbleText? = when (info) {
        BubbleInfo.KM -> BubbleText(info, ShiftMath.num(v.km, 1), BubbleTone.KM)
        BubbleInfo.CAR_COST -> BubbleText(info, ShiftMath.num(v.carCost, 2), BubbleTone.COST)
        BubbleInfo.GROSS -> BubbleText(
            info,
            ShiftMath.num(v.gross, 2),
            if (v.goalReached && BubbleInfo.NET !in lines) BubbleTone.GOAL_REACHED else BubbleTone.VALUE,
        )
        BubbleInfo.NET -> BubbleText(
            info,
            (if (BubbleInfo.GROSS in lines) "líq " else "") + ShiftMath.num(v.net, 2),
            when {
                v.goalReached -> BubbleTone.GOAL_REACHED
                v.net < 0 -> BubbleTone.NEGATIVE
                else -> BubbleTone.VALUE
            },
        )
        BubbleInfo.GOAL -> v.goal?.takeIf { it > 0 }?.let { BubbleText(info, "meta " + ShiftMath.num(it, 0), BubbleTone.TARGET) }
        BubbleInfo.ACCEPTANCE -> BubbleText(info, "aceit. " + percent(v.acceptance), tone(v.acceptanceTone))
        BubbleInfo.CANCELLATION -> BubbleText(info, "canc. " + percent(v.cancellation), tone(v.cancellationTone))
        BubbleInfo.RIDES -> BubbleText(info, "${v.rides} corr.", BubbleTone.PLAIN)
        BubbleInfo.PER_KM -> BubbleText(info, (v.perKm?.let { ShiftMath.num(it, 2) } ?: "—") + "/km", BubbleTone.PLAIN)
        BubbleInfo.PER_HOUR -> BubbleText(info, (v.perHour?.let { ShiftMath.num(it, 0) } ?: "—") + "/h", BubbleTone.PLAIN)
    }

    private fun percent(rate: RideRate?): String = rate?.rounded?.let { "$it%" } ?: "—"

    private fun tone(t: RateTone): BubbleTone = when (t) {
        RateTone.NONE -> BubbleTone.PLAIN
        RateTone.GOOD -> BubbleTone.GOOD
        RateTone.NEAR -> BubbleTone.NEAR
        RateTone.BAD -> BubbleTone.BAD
    }
}
