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
 * Histórico; null = sem marca), [cancelled] = aceita e cancelada depois (busca que acabou sem
 * embarque — o histórico tira a marca de aceita dela, por isso vem à parte).
 */
data class RateOffer(val at: Long, val accepted: Boolean?, val cancelled: Boolean = false) {
    /** Aceita (mesmo que cancelada depois): a Uber conta como aceita na taxa de aceitação. */
    val took: Boolean get() = accepted == true || cancelled
}

/** Taxa lida na tela do perfil da Uber, em % (0–100), e quando: a base para o MApp ficar igual ao app. */
data class RateBase(val percent: Double, val at: Long)

/** Taxas lidas numa tela da Uber (null = não estava na tela). */
data class UberRates(val acceptance: Double?, val cancellation: Double?)

/** Últimas leituras da Uber guardadas no aparelho (`overlay/RideRatesStore`). */
data class RateBases(val acceptance: RateBase? = null, val cancellation: RateBase? = null) {

    /** Leitura nova: cada taxa lida vira a base, com o horário da leitura. */
    fun with(read: UberRates, now: Long): RateBases = RateBases(
        acceptance = read.acceptance?.let { RateBase(it, now) } ?: acceptance,
        cancellation = read.cancellation?.let { RateBase(it, now) } ?: cancellation,
    )

    fun encode(): String = listOf(
        "v1",
        acceptance?.let { "a=${it.percent}@${it.at}" } ?: "a=",
        cancellation?.let { "c=${it.percent}@${it.at}" } ?: "c=",
    ).joinToString(";")

    companion object {
        fun decode(text: String?): RateBases {
            val parts = text?.split(';') ?: return RateBases()
            if (parts.firstOrNull() != "v1") return RateBases()
            val map = parts.drop(1).mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
            }.toMap()
            fun base(s: String?): RateBase? {
                val (p, at) = s?.split('@')?.takeIf { it.size == 2 } ?: return null
                val percent = p.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return null
                return at.toLongOrNull()?.let { RateBase(percent, it) }
            }
            return RateBases(base(map["a"]), base(map["c"]))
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
        val open = list.filter { it.accepted == null && !it.cancelled && pending(it.at) }
        val decided = list - open.toSet()
        return windowed(decided, base, open.size) { it.took }
    }

    /** Taxa de cancelamento: das aceitas (mesmo canceladas depois), as canceladas. */
    fun cancellation(offers: List<RateOffer>, base: RateBase?): RideRate {
        val took = offers.sortedBy { it.at }.distinctBy { it.at }.filter { it.took }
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
 * real: aceita o rótulo antes ou depois do número ("Taxa de aceitação", "85%" ou "85%", "Taxa de
 * aceitação") e os dois no mesmo texto ("Taxa de aceitação: 85%"). Requisito do Uber Pro na tela
 * ("Taxa de aceitação mínima 60%") não é a taxa do motorista e fica de fora. 99 e inDrive: null.
 */
object RateScreen {

    private val ACCEPT = listOf("taxa de aceitacao", "acceptance rate", "aceitacao")
    private val CANCEL = listOf("taxa de cancelamento", "cancellation rate", "cancelamento")

    /** Palavras de requisito/meta: o número ao lado não é a taxa do motorista. */
    private val REQUIREMENT = listOf(
        "minim", "maxim", "requisito", "exigid", "meta", "pelo menos", "ou mais", "ou menos", "at least", "minimum", "maximum",
    )

    private val PERCENT = Regex("""^(\d{1,3})(?:[.,](\d{1,2}))? ?%$""")

    /** Rótulo e número juntos: "taxa de aceitacao 85%", "taxa de aceitacao: 85 %". */
    private fun inline(label: String) = Regex("""^${Regex.escape(label)}[: ·-]*(\d{1,3})(?:[.,](\d{1,2}))? ?%$""")

    /** Texto longo (explicação) não é rótulo. */
    private const val MAX_LABEL = 40

    fun read(platform: Platform, texts: List<String>): UberRates? {
        if (platform != Platform.UBER) return null
        val norm = texts.map(::normalize)
        val acceptance = valueFor(norm, ACCEPT)
        val cancellation = valueFor(norm, CANCEL)
        if (acceptance == null && cancellation == null) return null
        return UberRates(acceptance, cancellation)
    }

    private fun valueFor(norm: List<String>, labels: List<String>): Double? {
        norm.forEachIndexed { i, t ->
            if (!isLabel(t, labels)) return@forEachIndexed
            labels.firstNotNullOfOrNull { inline(it).matchEntire(t) }?.let { m -> return valueOf(m) }
            val after = percent(norm.getOrNull(i + 1))
            val before = percent(norm.getOrNull(i - 1))
            val v = when {
                after != null && before == null -> after
                before != null && after == null -> before
                // Número dos dois lados: rótulo depois do número quando o próximo par também é assim.
                after != null && before != null ->
                    if (isAnyLabel(norm.getOrNull(i + 2)) && !isAnyLabel(norm.getOrNull(i - 2))) before else after
                else -> null
            }
            if (v != null) return v
        }
        return null
    }

    private fun isLabel(t: String, labels: List<String>): Boolean =
        t.length <= MAX_LABEL && labels.any { t.contains(it) } && REQUIREMENT.none { t.contains(it) }

    /** Algum rótulo de texto (não número) — usado para ver a ordem rótulo/número da tela. */
    private fun isAnyLabel(t: String?): Boolean =
        t != null && t.length <= MAX_LABEL && PERCENT.matchEntire(t) == null && t.any { it.isLetter() }

    private fun percent(t: String?): Double? = t?.let { PERCENT.matchEntire(it) }?.let(::valueOf)

    private fun valueOf(m: MatchResult): Double? {
        val whole = m.groupValues[1].toIntOrNull() ?: return null
        val frac = m.groupValues[2]
        val v = whole + (if (frac.isEmpty()) 0.0 else "0.$frac".toDouble())
        return v.takeIf { it in 0.0..100.0 }
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(' ', ' ')
            .replace(' ', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ',', ';')
}
