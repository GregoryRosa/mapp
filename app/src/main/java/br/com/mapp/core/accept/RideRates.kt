package br.com.mapp.core.accept

import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.trip.ManualTrip
import java.text.Normalizer
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Oferta da Uber nas taxas de aceitação e cancelamento: [at] = 1ª leitura (a identidade da oferta no
 * histórico), [accepted] = marca do histórico (true = virou corrida; false = recusada à mão no
 * Histórico; null = sem marca), [cancelled] = aceita e cancelada depois pelo motorista (ou sem resposta
 * de quem cancelou), [riderCancelled] = aceita e cancelada pelo passageiro (resposta no aviso "Quem
 * cancelou?"). As duas vêm à parte porque o histórico tira a marca de aceita da corrida cancelada.
 */
data class RateOffer(
    val at: Long,
    val accepted: Boolean?,
    val cancelled: Boolean = false,
    val riderCancelled: Boolean = false,
) {
    /** Aceita (mesmo que cancelada depois): a Uber conta como aceita na taxa de aceitação. */
    val took: Boolean get() = accepted == true || cancelled || riderCancelled
}

/**
 * Quem cancelou a corrida aceita (aviso "Quem cancelou?" do copiloto): [DRIVER] = o motorista (conta na
 * taxa de cancelamento); [RIDER] = o passageiro (a Uber não conta: fica fora da taxa de cancelamento e
 * continua aceita na de aceitação); [ASKING] = aviso na tela, sem resposta ainda (conta como do
 * motorista, sem aviso de limite, até responder ou o aviso sumir).
 */
enum class CancelBy(val code: Char) {
    DRIVER('d'),
    RIDER('r'),
    ASKING('?'),
    ;

    companion object {
        fun of(code: Char): CancelBy? = entries.firstOrNull { it.code == code }

        /** "1700000000000d,1700000300000r" (versão antiga: só o horário = do motorista). */
        fun encode(marks: Map<Long, CancelBy>): String = marks.entries.joinToString(",") { "${it.key}${it.value.code}" }

        fun decode(text: String?): Map<Long, CancelBy> = text.orEmpty().split(',').mapNotNull { item ->
            val t = item.trim()
            if (t.isEmpty()) return@mapNotNull null
            val by = of(t.last())
            val at = (if (by != null) t.dropLast(1) else t).toLongOrNull() ?: return@mapNotNull null
            at to (by ?: DRIVER)
        }.toMap()
    }
}

/** Taxa lida na tela do perfil da Uber, em % (0–100), e quando: a base para o MApp ficar igual ao app. */
data class RateBase(val percent: Double, val at: Long)

/**
 * Taxas lidas numa tela da Uber (null = não estava na tela). [seen] = textos da tela em volta dos
 * rótulos, só para o Registro (calibrar a leitura sem print); fica fora da comparação.
 */
data class UberRates(val acceptance: Double?, val cancellation: Double?, val seen: List<String> = emptyList()) {
    override fun equals(other: Any?): Boolean =
        other is UberRates && other.acceptance == acceptance && other.cancellation == cancellation

    override fun hashCode(): Int = 31 * acceptance.hashCode() + cancellation.hashCode()
}

/** Últimas leituras da Uber guardadas no aparelho (`overlay/RideRatesStore`). */
data class RateBases(val acceptance: RateBase? = null, val cancellation: RateBase? = null) {

    /** Leitura nova: cada taxa lida vira a base, com o horário da leitura. */
    fun with(read: UberRates, now: Long): RateBases = RateBases(
        acceptance = read.acceptance?.let { RateBase(it, now) } ?: acceptance,
        cancellation = read.cancellation?.let { RateBase(it, now) } ?: cancellation,
    )

    fun encode(): String = listOf(
        "v2",
        acceptance?.let { "a=${it.percent}@${it.at}" } ?: "a=",
        cancellation?.let { "c=${it.percent}@${it.at}" } ?: "c=",
    ).joinToString(";")

    companion object {
        fun decode(text: String?): RateBases {
            val parts = text?.split(';') ?: return RateBases()
            val version = parts.firstOrNull()
            if (version != "v1" && version != "v2") return RateBases()
            val map = parts.drop(1).mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
            }.toMap()
            fun base(s: String?): RateBase? {
                val (p, at) = s?.split('@')?.takeIf { it.size == 2 } ?: return null
                val percent = p.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return null
                return at.toLongOrNull()?.let { RateBase(percent, it) }
            }
            // v1 (até a 0.3 de 01/12/2026): o cancelamento podia vir com o número da aceitação (rótulo sem
            // número próprio pegava o da linha de cima). Sai; a próxima leitura do perfil grava de novo.
            return RateBases(base(map["a"]), if (version == "v1") null else base(map["c"]))
        }
    }
}

/**
 * Uma taxa (aceitação ou cancelamento) na conta do MApp.
 * - [percent]: 0–100 (null = nada para contar ainda);
 * - [hits]/[count]: aceitas (ou canceladas) e total das decisões que o MApp viu e que entram na conta —
 *   com a [base] da Uber, só as depois da leitura;
 * - [base]: leitura da tela da Uber usada (null = só o que o MApp viu);
 * - [pending]: ofertas que ainda podem virar corrida (fora da conta até decidir).
 */
data class RideRate(
    val percent: Double?,
    val hits: Int,
    val count: Int,
    val base: RateBase? = null,
    val pending: Int = 0,
) {
    /** Janela cheia: com a leitura da Uber como base ou com [RideRates.WINDOW] decisões vistas. */
    val full: Boolean get() = base != null || count >= RideRates.WINDOW

    /** % inteira, como a Uber mostra (null = sem dados). */
    val rounded: Int? get() = percent?.roundToInt()
}

/** Cor da taxa no "M" e no painel: [BAD] = fora do exigido pelo Uber Pro, [NEAR] = perto disso. */
enum class RateTone { NONE, GOOD, NEAR, BAD }

/**
 * **Taxas de aceitação e de cancelamento da Uber**, contadas pelo MApp (Kotlin puro).
 *
 * Regras da Uber (termos do Uber Pro e blog da Uber, 2026):
 * - **aceitação** = % das últimas [WINDOW] solicitações **exclusivas** recebidas que foram aceitas;
 *   recusar ou **deixar expirar** conta como não aceita; o Radar de viagens não entra;
 * - **cancelamento** = % das últimas [WINDOW] solicitações **aceitas** que o motorista cancelou depois
 *   do aceite (cancelamento do passageiro, passageiro que não apareceu e motivo de segurança não contam).
 *
 * No MApp: cada oferta da Uber lida na tela ([counts]) é uma solicitação. Ela é **aceita** quando vira
 * corrida (marca do histórico), **não aceita** quando já não pode mais virar corrida (o
 * acompanhamento do aceite — `TripMatcher.canStillCount` — desistiu dela: recusada ou expirada) e
 * fica **pendente** enquanto ainda pode (ex.: aceita durante outra viagem, contada só quando a atual
 * acaba). **Cancelada** = aceita que acabou sem embarque (o MApp não sabe quem cancelou: o
 * cancelamento do passageiro entra também — a leitura da Uber acerta).
 *
 * **Igual ao app da Uber:** com a taxa lida na tela do perfil da Uber ([RateBase]), a conta parte dela:
 * das 100 da janela, as `100 − n` mais antigas ficam com a % da Uber e as `n` decisões vistas depois
 * da leitura entram com o resultado real (com 100 ou mais depois da leitura, só as vistas).
 */
object RideRates {
    /** Janela da Uber: últimas 100 solicitações. */
    const val WINDOW = 100

    /** Aceitação: aviso abaixo deste % (0 = sem aviso). Uber Pro: 20% a 60%, conforme a cidade e a categoria. */
    val ACCEPT_MIN_STEPS: List<Int> = listOf(0, 20, 30, 40, 45, 50, 55, 60, 65, 70, 80, 90)
    const val DEFAULT_ACCEPT_MIN = 60

    /** Cancelamento: aviso acima deste % (0 = sem aviso). Uber Pro: 15% (Ouro) e 10% (Platina e Diamante). */
    val CANCEL_MAX_STEPS: List<Int> = listOf(0, 3, 5, 8, 10, 12, 15, 20)
    const val DEFAULT_CANCEL_MAX = 10

    /** Recusas que ainda cabem até cair abaixo do mínimo: com até isto, a aceitação fica amarela. */
    const val NEAR_REFUSALS = 3

    /** Cancelamentos que ainda cabem até passar do máximo: com até isto, o cancelamento fica amarelo. */
    const val NEAR_CANCELS = 2

    /**
     * Sem a base da Uber e com poucas decisões, a % pula a cada oferta (1 recusa em 3 = 67%): avisos e
     * "faltam N recusas" só a partir disto.
     */
    const val SETTLED_COUNT = 20

    /** Conta firme o bastante para avisar: base da Uber, janela cheia ou [SETTLED_COUNT] decisões. */
    fun settled(rate: RideRate): Boolean = rate.percent != null && (rate.full || rate.count >= SETTLED_COUNT)

    /** Oferta que entra nas taxas: da Uber, lida na tela (não inserida à mão) e fora do Radar de viagens. */
    fun counts(raw: RawOffer): Boolean =
        raw.platform == Platform.UBER &&
            !raw.rawText.contains(ManualTrip.TAG) &&
            !raw.rawText.contains("radar", ignoreCase = true)

    /**
     * Taxa de aceitação. [pending] diz se a oferta de horário `at` (sem marca) ainda pode virar corrida;
     * [base] = última taxa lida na Uber.
     */
    fun acceptance(offers: List<RateOffer>, pending: (Long) -> Boolean, base: RateBase?): RideRate {
        val list = offers.sortedBy { it.at }.distinctBy { it.at }
        val open = list.filter { !it.took && it.accepted == null && pending(it.at) }
        val decided = list - open.toSet()
        return windowed(decided, base, open.size) { it.took }
    }

    /**
     * Taxa de cancelamento: das aceitas (mesmo canceladas depois), as canceladas pelo motorista. A
     * cancelada pelo passageiro fica fora (a Uber diz que ela não afeta a taxa).
     */
    fun cancellation(offers: List<RateOffer>, base: RateBase?): RideRate {
        val took = offers.sortedBy { it.at }.distinctBy { it.at }.filter { it.took && !it.riderCancelled }
        return windowed(took, base, 0) { it.cancelled }
    }

    private fun windowed(decided: List<RateOffer>, base: RateBase?, pending: Int, hit: (RateOffer) -> Boolean): RideRate {
        if (base != null) {
            val after = decided.filter { it.at > base.at }
            if (after.size < WINDOW) {
                val h = after.count(hit)
                val estimated = base.percent / 100.0 * (WINDOW - after.size) + h
                return RideRate(estimated / WINDOW * 100.0, h, after.size, base, pending)
            }
        }
        val last = decided.takeLast(WINDOW)
        val h = last.count(hit)
        return RideRate(if (last.isEmpty()) null else h * 100.0 / last.size, h, last.size, null, pending)
    }

    /**
     * Aceitação depois de mais [k] recusas seguidas. Janela cheia: cada recusa empurra para fora a mais
     * antiga, que era aceita na proporção da taxa; janela ainda enchendo: só soma no total.
     */
    fun afterRefusals(rate: RideRate, k: Int): Double? {
        val p = rate.percent ?: return null
        if (rate.full) return p * (1 - 1.0 / WINDOW).pow(k)
        return rate.hits * 100.0 / (rate.count + k)
    }

    /** Cancelamento depois de mais [k] cancelamentos seguidos (mesma ideia de [afterRefusals]). */
    fun afterCancels(rate: RideRate, k: Int): Double? {
        val p = rate.percent ?: return null
        if (rate.full) return 100.0 - (100.0 - p) * (1 - 1.0 / WINDOW).pow(k)
        return (rate.hits + k) * 100.0 / (rate.count + k)
    }

    /** Quantas recusas a mais deixam a aceitação abaixo de [min]%: 0 = já está; null = sem dados ou sem aviso. */
    fun refusalsLeft(rate: RideRate, min: Int): Int? {
        if (min <= 0 || rate.percent == null) return null
        for (k in 0..MAX_STEPS) {
            val p = afterRefusals(rate, k) ?: return null
            if (p < min) return k
        }
        return null
    }

    /** Quantos cancelamentos a mais deixam o cancelamento acima de [max]%: 0 = já está; null = sem dados ou sem aviso. */
    fun cancelsLeft(rate: RideRate, max: Int): Int? {
        if (max <= 0 || rate.percent == null) return null
        for (k in 0..MAX_STEPS) {
            val p = afterCancels(rate, k) ?: return null
            if (p > max) return k
        }
        return null
    }

    fun acceptanceTone(rate: RideRate?, min: Int): RateTone {
        val left = rate?.let { refusalsLeft(it, min) } ?: return RateTone.NONE
        return when {
            left == 0 -> RateTone.BAD
            left <= NEAR_REFUSALS -> RateTone.NEAR
            else -> RateTone.GOOD
        }
    }

    fun cancellationTone(rate: RideRate?, max: Int): RateTone {
        val left = rate?.let { cancelsLeft(it, max) } ?: return RateTone.NONE
        return when {
            left == 0 -> RateTone.BAD
            left <= NEAR_CANCELS -> RateTone.NEAR
            else -> RateTone.GOOD
        }
    }

    /** "Sem aviso" ou "60%". */
    fun limitLabel(percent: Int): String = if (percent <= 0) "Sem aviso" else "$percent%"

    private const val MAX_STEPS = 1000
}

/**
 * Taxas de aceitação e de cancelamento na tela do perfil da Uber (Menu → foto do perfil, onde a Uber
 * mostra "Taxa de aceitação" e "Taxa de cancelamento"), pela árvore de Acessibilidade. Ainda sem print
 * real, então aceita os jeitos comuns de montar a tela: rótulo antes ou depois do número, os dois
 * rótulos numa linha e os dois números na de baixo, e rótulo e número no mesmo texto ("Taxa de
 * aceitação: 85%").
 *
 * **Um número nunca vale para as duas taxas** (pedido do dono, 01/12/2026: o cancelamento aparecia com
 * a % da aceitação): com os dois rótulos na tela e exatamente dois números perto deles, eles vão na
 * mesma ordem dos rótulos; senão cada rótulo pega o número colado nele que ainda não tem dono — o
 * número logo depois de outro rótulo é dele, não do rótulo seguinte. Rótulo sem número próprio
 * ("Taxa de cancelamento", "—") fica sem leitura: o MApp segue com a conta dele. Texto com as duas
 * palavras ("Aceitação e cancelamento"), requisito do Uber Pro ("Taxa de aceitação mínima 60%") e
 * explicação longa não são rótulo. 99 e inDrive: null.
 */
object RateScreen {

    private enum class Kind { ACCEPT, CANCEL }

    private val ACCEPT = listOf("taxa de aceitacao", "acceptance rate", "aceitacao")
    private val CANCEL = listOf("taxa de cancelamento", "cancellation rate", "cancelamento")

    /** Palavras de requisito/meta: o número ao lado não é a taxa do motorista. */
    private val REQUIREMENT = listOf(
        "minim", "maxim", "requisito", "exigid", "meta", "pelo menos", "ou mais", "ou menos", "at least", "minimum", "maximum",
    )

    private val PERCENT = Regex("""^(\d{1,3})(?:[.,](\d{1,2}))? ?%$""")

    /** "< 1%" / "menos de 1%": a Uber arredondando para baixo; vale meio por cento. */
    private val UNDER_ONE = Regex("""^(?:<|menos de|less than) ?1 ?%$""")

    /** Rótulo e número juntos: "taxa de aceitacao 85%", "taxa de aceitacao: 85 %". */
    private fun inline(label: String) = Regex("""^${Regex.escape(label)}[: ·-]*(\d{1,3})(?:[.,](\d{1,2}))? ?%$""")

    /** Texto longo (explicação) não é rótulo. */
    private const val MAX_LABEL = 40

    /** Números a até esta distância dos rótulos entram na conta da ordem (rótulos numa linha, números na outra). */
    private const val WINDOW = 2

    fun read(platform: Platform, texts: List<String>): UberRates? {
        if (platform != Platform.UBER) return null
        val norm = texts.map(::normalize)
        val labels = Kind.entries.mapNotNull { kind ->
            norm.indices.firstOrNull { kindOf(norm[it]) == kind }?.let { kind to it }
        }.toMap()
        if (labels.isEmpty()) return null
        val values = HashMap<Kind, Double>()
        // 1. Rótulo e número no mesmo texto.
        labels.forEach { (kind, i) ->
            labelsOf(kind).firstNotNullOfOrNull { inline(it).matchEntire(norm[i]) }?.let { m -> valueOf(m)?.let { values[kind] = it } }
        }
        val loose = labels.filterKeys { it !in values }
        if (loose.isNotEmpty()) {
            val used = HashSet<Int>()
            // 2. Os dois rótulos e exatamente dois números perto: na ordem dos rótulos.
            val ordered = if (loose.size == 2) inOrder(norm, loose) else null
            if (ordered != null) {
                values.putAll(ordered)
            } else {
                // 3. Cada rótulo com o número colado nele, sem repetir número.
                loose.entries.sortedBy { it.value }.forEach { (kind, i) ->
                    adjacent(norm, i, used)?.let { (j, v) -> used += j; values[kind] = v }
                }
            }
        }
        if (values.isEmpty()) return null
        val from = (labels.values.minOrNull()!! - WINDOW - 1).coerceAtLeast(0)
        val to = (labels.values.maxOrNull()!! + WINDOW + 1).coerceAtMost(texts.size - 1)
        return UberRates(values[Kind.ACCEPT], values[Kind.CANCEL], texts.subList(from, to + 1).map { it.trim() })
    }

    /** Os dois rótulos e exatamente dois números entre/em volta deles: 1º rótulo = 1º número. */
    private fun inOrder(norm: List<String>, labels: Map<Kind, Int>): Map<Kind, Double>? {
        val first = labels.values.min()
        val last = labels.values.max()
        val nums = (first - WINDOW..last + WINDOW)
            .filter { it in norm.indices && it !in labels.values }
            .mapNotNull { j -> percent(norm[j])?.let { j to it } }
        if (nums.size != 2) return null
        val kinds = labels.entries.sortedBy { it.value }.map { it.key }
        return mapOf(kinds[0] to nums[0].second, kinds[1] to nums[1].second)
    }

    /**
     * Número colado no rótulo [i]: o de depois, a não ser que ele seja do rótulo seguinte (tela "número,
     * rótulo"); senão o de antes, a não ser que ele seja do rótulo de antes (tela "rótulo, número").
     */
    private fun adjacent(norm: List<String>, i: Int, used: Set<Int>): Pair<Int, Double>? {
        fun at(j: Int) = if (j in norm.indices && j !in used) percent(norm[j]) else null
        val after = at(i + 1)
        val before = at(i - 1)
        val afterBelongsToNext = isAnyLabel(norm.getOrNull(i + 2)) && before != null
        val beforeBelongsToPrevious = isAnyLabel(norm.getOrNull(i - 2))
        return when {
            after != null && !afterBelongsToNext -> (i + 1) to after
            before != null && !beforeBelongsToPrevious -> (i - 1) to before
            after != null && before == null -> (i + 1) to after
            else -> null
        }
    }

    private fun labelsOf(kind: Kind) = if (kind == Kind.ACCEPT) ACCEPT else CANCEL

    /** Qual rótulo é [t] (null = nenhum, ou os dois ao mesmo tempo, ou requisito/explicação). */
    private fun kindOf(t: String): Kind? {
        if (t.length > MAX_LABEL || REQUIREMENT.any { t.contains(it) }) return null
        val accept = ACCEPT.any { t.contains(it) }
        val cancel = CANCEL.any { t.contains(it) }
        return when {
            accept && !cancel -> Kind.ACCEPT
            cancel && !accept -> Kind.CANCEL
            else -> null
        }
    }

    /** Algum rótulo de texto (não número) — usado para ver a ordem rótulo/número da tela. */
    private fun isAnyLabel(t: String?): Boolean =
        t != null && t.length <= MAX_LABEL && percent(t) == null && t.any { it.isLetter() }

    private fun percent(t: String?): Double? {
        if (t == null) return null
        if (UNDER_ONE.matches(t)) return 0.5
        return PERCENT.matchEntire(t)?.let(::valueOf)
    }

    private fun valueOf(m: MatchResult): Double? {
        val whole = m.groupValues[1].toIntOrNull() ?: return null
        val frac = m.groupValues[2]
        val v = whole + (if (frac.isEmpty()) 0.0 else "0.$frac".toDouble())
        return v.takeIf { it in 0.0..100.0 }
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ',', ';')
}
