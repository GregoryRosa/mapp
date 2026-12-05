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
 * O que aparece em volta do "M": [SLOTS] linhas em cima e [SLOTS] embaixo, uma informação por linha,
 * sem repetir. **Cada linha é uma posição fixa** (pedido do dono, 05/12/2026): `top[i]`/`bottom[i]`
 * contam **do "M" para fora** (`top[0]` = linha colada em cima do botão, `bottom[0]` = colada embaixo)
 * e `null` = linha em branco — dá para pôr um item só na linha de fora e deixar as outras vazias. As
 * duas listas têm sempre [SLOTS] itens (o construtor completa com `null` e tira repetidos).
 * Colocar num espaço vazio só muda aquele espaço; num ocupado troca de lugar ou substitui.
 */
class BubbleLines(top: List<BubbleInfo?>, bottom: List<BubbleInfo?>) {

    val top: List<BubbleInfo?>
    val bottom: List<BubbleInfo?>

    init {
        val seen = mutableSetOf<BubbleInfo>()
        fun fixed(items: List<BubbleInfo?>): List<BubbleInfo?> =
            List(SLOTS) { i -> items.getOrNull(i)?.takeIf { seen.add(it) } }
        this.top = fixed(top)
        this.bottom = fixed(bottom)
    }

    fun side(side: BubbleSide): List<BubbleInfo?> = if (side == BubbleSide.TOP) top else bottom

    /** Itens que ainda não estão em nenhuma linha. */
    val available: List<BubbleInfo> get() = BubbleInfo.entries.filter { it !in this }

    val isEmpty: Boolean get() = top.all { it == null } && bottom.all { it == null }

    operator fun contains(info: BubbleInfo): Boolean = info in top || info in bottom

    fun positionOf(info: BubbleInfo): Pair<BubbleSide, Int>? {
        top.indexOf(info).takeIf { it >= 0 }?.let { return BubbleSide.TOP to it }
        bottom.indexOf(info).takeIf { it >= 0 }?.let { return BubbleSide.BOTTOM to it }
        return null
    }

    /**
     * Coloca [info] no espaço [index] de [side]. Vazio: [info] vai para lá (se vinha de outro espaço,
     * aquele fica em branco). Ocupado: troca de lugar com quem estava lá (se [info] vinha de outro
     * espaço) ou devolve o ocupante para os disponíveis.
     */
    fun place(info: BubbleInfo, side: BubbleSide, index: Int): BubbleLines {
        if (index !in 0 until SLOTS) return this
        val lists = mapOf(BubbleSide.TOP to top.toMutableList(), BubbleSide.BOTTOM to bottom.toMutableList())
        val target = lists.getValue(side)
        val occupant = target[index]
        if (occupant == info) return this
        val from = positionOf(info)
        if (from != null) lists.getValue(from.first)[from.second] = occupant
        target[index] = info
        return BubbleLines(lists.getValue(BubbleSide.TOP), lists.getValue(BubbleSide.BOTTOM))
    }

    /** Tira [info]: a linha dele fica em branco (as outras não mudam de lugar). */
    fun remove(info: BubbleInfo): BubbleLines =
        BubbleLines(top.map { if (it == info) null else it }, bottom.map { if (it == info) null else it })

    /** "cost,km,|gross,goal," — uma posição por vírgula, vazio = linha em branco (sem ';' nem '='). */
    fun encode(): String = top.joinToString(",") { it?.id ?: "" } + "|" + bottom.joinToString(",") { it?.id ?: "" }

    override fun equals(other: Any?): Boolean = other is BubbleLines && top == other.top && bottom == other.bottom

    override fun hashCode(): Int = 31 * top.hashCode() + bottom.hashCode()

    override fun toString(): String = "BubbleLines(top=$top, bottom=$bottom)"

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
            if (showNet) BubbleLines(DEFAULT.top, listOf(BubbleInfo.NET, BubbleInfo.GOAL)) else DEFAULT

        /**
         * Lê o que [encode] gravou, posição por posição (vazio ou desconhecido = linha em branco; repetido
         * fica só na 1ª posição). O texto das versões anteriores ("cost,km|gross,goal", sem brancos) lê
         * igual ao de antes. null = texto ausente ou estragado.
         */
        fun decode(text: String?): BubbleLines? {
            val parts = text?.split('|')?.takeIf { it.size == 2 } ?: return null
            fun items(s: String) = s.split(',').map { BubbleInfo.fromId(it.trim()) }
            return BubbleLines(items(parts[0]), items(parts[1]))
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
     * Textos de cada lado, do "M" para fora, **um por posição** ([BubbleLines.SLOTS] em cada lado):
     * null = linha em branco (espaço vazio ou item sem valor, como a meta sem meta definida). As outras
     * linhas não mudam de lugar.
     */
    fun of(lines: BubbleLines, v: BubbleValues): Pair<List<BubbleText?>, List<BubbleText?>> =
        lines.top.map { it?.let { info -> text(info, lines, v) } } to
            lines.bottom.map { it?.let { info -> text(info, lines, v) } }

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
