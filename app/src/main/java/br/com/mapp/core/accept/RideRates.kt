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
    /** Números do cartão: acham o mesmo cartão relido com outro horário ([RideRates.requests]). */
    val card: RateCard? = null,
    /**
     * Cartão com o selo **Exclusivo** (a solicitação foi só para você): só essas entram na taxa de
     * aceitação, como na Uber ("Solicitações de viagem exclusivas"). Lido em [RideRates.isExclusive].
     */
    val exclusive: Boolean = true,
) {
    /** Aceita (mesmo que cancelada depois): a Uber conta como aceita na taxa de aceitação. */
    val took: Boolean get() = accepted == true || cancelled || riderCancelled
}

/**
 * Números do cartão da oferta (preço e trechos). O leitor às vezes perde o cartão por um instante e o
 * lê de novo como outra oferta (outro horário de 1ª leitura): para a Uber é **uma** solicitação só.
 */
data class RateCard(
    val price: Double,
    val pickupMin: Int? = null,
    val pickupKm: Double? = null,
    val tripMin: Int? = null,
    val tripKm: Double? = null,
) {
    /**
     * Mesmo cartão? A regra do `reader/OfferTracker`: os trechos que as duas leituras têm precisam
     * bater (um diferente só com 2+ iguais e o mesmo preço); sem trechos em comum, o mesmo preço.
     */
    fun sameAs(o: RateCard): Boolean {
        val legs = listOf(pickupMin to o.pickupMin, pickupKm to o.pickupKm, tripMin to o.tripMin, tripKm to o.tripKm)
            .filter { it.first != null && it.second != null }
        val agree = legs.count { (a, b) -> a!!.toDouble() == b!!.toDouble() }
        val conflict = legs.size - agree
        val samePrice = kotlin.math.abs(price - o.price) < 0.005
        return when {
            legs.isEmpty() -> samePrice
            conflict == 0 -> agree >= 2 || samePrice
            conflict == 1 -> agree >= 2 && samePrice
            else -> false
        }
    }
}

/**
 * Marca de aceita dada pelo copiloto agora e ainda não gravada no histórico (a gravação é assíncrona).
 * Sem isto, logo depois do aceite a oferta já estava "contada" no acompanhamento e ainda sem a marca no
 * histórico: entrava como **recusa** por um instante — a aceitação caía ao aceitar e o aviso "mais N
 * recusas" aparecia. A marca daqui vale até o histórico ficar igual a ela.
 */
class RateMarks {
    private val marks = LinkedHashMap<Long, Boolean?>()

    @Synchronized
    fun set(at: Long, accepted: Boolean?) {
        marks.remove(at)
        marks[at] = accepted
        while (marks.size > MAX) marks.remove(marks.keys.first())
    }

    /** Marca que vale para a oferta [at]: a do copiloto até o histórico ([stored]) chegar nela. */
    @Synchronized
    fun resolve(at: Long, stored: Boolean?): Boolean? {
        if (!marks.containsKey(at)) return stored
        val mine = marks[at]
        if (mine == stored) marks.remove(at)
        return mine
    }

    private companion object {
        const val MAX = 50
    }
}

/**
 * Quem cancelou a corrida aceita (aviso "Quem cancelou?" do copiloto): [DRIVER] = o motorista (conta na
 * taxa de cancelamento); [RIDER] = o passageiro (a Uber chama de "cancelamento protegido": a viagem
 * continua entre as aceitas, mas não conta como cancelada); [ASKING] = aviso na tela, sem resposta ainda
 * (conta como do motorista, sem aviso de limite, até responder ou o aviso sumir).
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

/**
 * Uma taxa lida numa tela da Uber: [percent] (0–100) e, na **página de detalhes** do indicador, as
 * contagens das últimas 100 — [hits] de [size] ("Aceitas 56" de "Solicitações de viagem exclusivas
 * 100"; "Viagens canceladas 6" de "Viagens aceitas 100") — e das últimas 10 ([recentHits] de
 * [recentSize]: "7/10 últimas 10 solicitações exclusivas").
 */
data class RateReading(
    val percent: Double,
    val hits: Int? = null,
    val size: Int? = null,
    val recentHits: Int? = null,
    val recentSize: Int? = null,
) {
    fun base(at: Long) = RateBase(percent, at, hits, size, recentHits, recentSize)
}

/** Taxa lida na Uber e quando ([RateReading] + horário): a base para o MApp ficar igual ao app. */
data class RateBase(
    val percent: Double,
    val at: Long,
    val hits: Int? = null,
    val size: Int? = null,
    val recentHits: Int? = null,
    val recentSize: Int? = null,
) {
    /** Leitura com a contagem (página de detalhes), não só a %. */
    val counted: Boolean get() = hits != null && size != null

    /** Mesma leitura, sem olhar o horário. */
    fun sameReading(other: RateBase?): Boolean = other != null && copy(at = 0) == other.copy(at = 0)

    fun describe(): String = "${percent.roundToInt()}%" +
        (if (counted) " ($hits de $size" + (recentHits?.let { "; últimas $recentSize: $it" } ?: "") + ")" else "")
}

/**
 * Taxas lidas numa tela da Uber (null = não estava na tela). [seen] = textos da tela em volta dos
 * rótulos, só para o Registro (calibrar a leitura sem print); fica fora da comparação.
 */
data class UberRates(val acceptance: RateReading?, val cancellation: RateReading?, val seen: List<String> = emptyList()) {
    /** Só as % (tela do perfil, sem contagem). */
    constructor(acceptance: Double?, cancellation: Double?) :
        this(acceptance?.let { RateReading(it) }, cancellation?.let { RateReading(it) })

    override fun equals(other: Any?): Boolean =
        other is UberRates && other.acceptance == acceptance && other.cancellation == cancellation

    override fun hashCode(): Int = 31 * acceptance.hashCode() + cancellation.hashCode()
}

/** Últimas leituras da Uber guardadas no aparelho (`overlay/RideRatesStore`). */
data class RateBases(val acceptance: RateBase? = null, val cancellation: RateBase? = null) {

    /**
     * Leitura nova: cada taxa lida vira a base, com o horário da leitura. Só a % (tela do perfil) igual à
     * da base com contagem (página de detalhes) não troca a base — a contagem diz mais.
     */
    fun with(read: UberRates, now: Long): RateBases = RateBases(
        acceptance = pick(acceptance, read.acceptance, now),
        cancellation = pick(cancellation, read.cancellation, now),
    )

    private fun pick(old: RateBase?, read: RateReading?, now: Long): RateBase? = when {
        read == null -> old
        read.hits == null && old != null && old.counted && old.percent.roundToInt() == read.percent.roundToInt() -> old
        else -> read.base(now)
    }

    /** Texto do Registro: "aceitação 56% (56 de 100; últimas 10: 7)". */
    fun describe(): String = listOfNotNull(
        acceptance?.let { "aceitação " + it.describe() },
        cancellation?.let { "cancelamento " + it.describe() },
    ).joinToString(" · ")

    fun encode(): String = listOf(
        "v3",
        "a=" + (acceptance?.let(::encodeBase) ?: ""),
        "c=" + (cancellation?.let(::encodeBase) ?: ""),
    ).joinToString(";")

    companion object {
        fun decode(text: String?): RateBases {
            val parts = text?.split(';') ?: return RateBases()
            val version = parts.firstOrNull()
            if (version != "v1" && version != "v2" && version != "v3") return RateBases()
            val map = parts.drop(1).mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
            }.toMap()
            fun base(s: String?): RateBase? {
                val (p, rest) = s?.split('@')?.takeIf { it.size == 2 } ?: return null
                val percent = p.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return null
                // v3: "56.0@1700000000000#56/100~7/10" (contagem e últimas 10 são opcionais).
                val at = rest.substringBefore('#').substringBefore('~').toLongOrNull() ?: return null
                fun pair(tag: Char): Pair<Int, Int>? {
                    val i = rest.indexOf(tag).takeIf { it >= 0 } ?: return null
                    val (h, n) = rest.substring(i + 1).takeWhile { it.isDigit() || it == '/' }.split('/')
                        .takeIf { it.size == 2 } ?: return null
                    val hits = h.toIntOrNull() ?: return null
                    val size = n.toIntOrNull()?.takeIf { it > 0 && hits in 0..it } ?: return null
                    return hits to size
                }
                val counts = pair('#')
                val recent = pair('~')
                return RateBase(percent, at, counts?.first, counts?.second, recent?.first, recent?.second)
            }
            // v1 (até a 0.3 de 01/12/2026): o cancelamento podia vir com o número da aceitação (rótulo sem
            // número próprio pegava o da linha de cima). Sai; a próxima leitura do perfil grava de novo.
            return RateBases(base(map["a"]), if (version == "v1") null else base(map["c"]))
        }

        private fun encodeBase(b: RateBase): String =
            "${b.percent}@${b.at}" +
                (if (b.hits != null && b.size != null) "#${b.hits}/${b.size}" else "") +
                (if (b.recentHits != null && b.recentSize != null) "~${b.recentHits}/${b.recentSize}" else "")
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
    /** Aceitação: 1ª leitura da recusa (ou expirada) mais nova já decidida — o aviso de recusa nova. */
    val lastMissAt: Long? = null,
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
 * - **aceitação** = % das últimas [WINDOW] solicitações **exclusivas** recebidas que foram aceitas
 *   (cartão com o selo "Exclusivo" — [isExclusive]; sem o selo não entra); recusar ou **deixar
 *   expirar** conta como não aceita; o Radar de viagens não entra;
 * - **cancelamento** = % das últimas [WINDOW] solicitações **aceitas** que o motorista cancelou depois
 *   do aceite (cancelamento do passageiro, passageiro que não apareceu e motivo de segurança não contam).
 *
 * No MApp: cada oferta da Uber lida na tela ([counts]) é uma solicitação. Ela é **aceita** quando vira
 * corrida (marca do histórico), **não aceita** quando já não pode mais virar corrida (o
 * acompanhamento do aceite — `TripMatcher.canStillCount` — desistiu dela: recusada ou expirada) e
 * fica **pendente** enquanto ainda pode (ex.: aceita durante outra viagem, contada só quando a atual
 * acaba). **Cancelada** = aceita que acabou sem embarque: do motorista conta; a do passageiro
 * ("cancelamento protegido" na Uber) fica entre as aceitas sem contar como cancelada.
 *
 * **Igual ao app da Uber:** com a taxa lida na Uber ([RateBase]), a conta parte dela. A janela é uma
 * fila de 100: cada decisão nova entra e empurra para fora a mais antiga (a "101ª"). Lida na página de
 * detalhes, a base traz a contagem exata e as últimas 10; quando as últimas decisões vistas pelo MApp
 * batem com elas, essas o MApp sabe quais são ([knownTail]) e as mais antigas, que ele não viu, saem
 * na média delas. Com 100 decisões ou mais depois da leitura, só as vistas.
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

    /**
     * Oferta que entra nas taxas: da Uber, lida na tela (não inserida à mão) e fora do Radar de viagens.
     * Na **aceitação** vale só a exclusiva ([isExclusive], filtrada em [acceptance]); no cancelamento,
     * toda aceita.
     */
    fun counts(raw: RawOffer): Boolean =
        raw.platform == Platform.UBER &&
            !raw.rawText.contains(ManualTrip.TAG) &&
            !raw.rawText.contains("radar", ignoreCase = true)

    /**
     * O cartão mostra o selo "Exclusivo"/"Exclusiva" (texto lido da tela)? A Uber só conta na aceitação
     * as solicitações exclusivas. Tolera os erros comuns do OCR ("Exc1usivo", "Exciusivo", "Exclusiv0").
     */
    fun isExclusive(rawText: String): Boolean {
        if (rawText.isEmpty()) return false
        val t = Normalizer.normalize(rawText.lowercase(), Normalizer.Form.NFD)
            .replace(ACCENTS, "")
            .replace('1', 'l').replace('|', 'l').replace('0', 'o')
        return EXCLUSIVE.containsMatchIn(t)
    }

    private val EXCLUSIVE = Regex("exc[li]us[il]v[eoa]")
    private val ACCENTS = Regex("\\p{M}+")

    /**
     * Taxa de aceitação. [pending] diz se a oferta de horário `at` (sem marca) ainda pode virar corrida;
     * [base] = última taxa lida na Uber. O mesmo cartão lido duas vezes conta uma vez só ([requests]).
     */
    fun acceptance(offers: List<RateOffer>, pending: (Long) -> Boolean, base: RateBase?): RideRate {
        // Só as exclusivas, como a Uber. O mesmo cartão relido é juntado antes: um quadro sem o selo não tira a oferta.
        val list = requests(offers).filter { it.exclusive }
        val open = list.filter { !it.took && it.accepted == null && pending(it.at) }
        val decided = list - open.toSet()
        val lastMiss = decided.lastOrNull { !it.took }?.at
        return windowed(decided, base, open.size) { it.took }.copy(lastMissAt = lastMiss)
    }

    /** Leituras do mesmo cartão a até isto uma da outra são uma solicitação só (o cartão fica ~15–30 s na tela). */
    const val SAME_CARD_MS = 60_000L

    /**
     * Solicitações da Uber, da mais antiga para a mais nova: o **mesmo cartão relido** (lido de novo
     * com outro horário — [RateCard.sameAs], até [SAME_CARD_MS] da leitura anterior) vira uma só. Antes,
     * aceitando o cartão relido, a leitura anterior dele contava como recusa: +1 aceita e +1 recusa a
     * cada aceite, e a aceitação **caía ao aceitar**. Fica a leitura aceita; senão a recusada à mão;
     * senão a mais nova (é ela que o acompanhamento do aceite ainda pode contar).
     */
    fun requests(offers: List<RateOffer>): List<RateOffer> {
        val out = ArrayList<RateOffer>()
        val lastAt = ArrayList<Long>()
        val lastCard = ArrayList<RateCard?>()
        for (o in offers.sortedBy { it.at }.distinctBy { it.at }) {
            val card = o.card
            val i = if (card == null) -1 else out.indices.lastOrNull { j ->
                o.at - lastAt[j] <= SAME_CARD_MS && lastCard[j]?.sameAs(card) == true
            } ?: -1
            if (i < 0) {
                out += o
                lastAt += o.at
                lastCard += card
                continue
            }
            val kept = out[i]
            val pick = when {
                kept.took && !o.took -> kept
                o.took -> o
                kept.accepted == false -> kept
                else -> o
            }
            // Selo lido em qualquer uma das leituras vale para o cartão.
            out[i] = if (pick.exclusive || !(kept.exclusive || o.exclusive)) pick else pick.copy(exclusive = true)
            lastAt[i] = o.at
            lastCard[i] = card
        }
        return out.sortedBy { it.at }
    }

    /**
     * Cartão que saiu da tela há isto sem virar corrida: recusado ou expirado. O aceite ("Encontro
     * com …") aparece em segundos; a folga cobre a transição da Uber e o Waze por cima.
     */
    const val DECIDE_MS = 30_000L

    /**
     * Oferta sem marca ainda pode virar corrida (fica fora da taxa)? [tracking] = o acompanhamento do
     * aceite ainda pode contá-la (`TripMatcher.canStillCount`); [queued] = vista com corrida aberta (a
     * aceita na fila só aparece quando a viagem atual acaba — espera o acompanhamento); [goneForMs] =
     * há quanto tempo o cartão saiu da tela (null = ainda na tela ou não se sabe).
     *
     * Fora de viagem, cartão que sumiu há [DECIDE_MS] sem aceite é recusa **na hora**. Antes ela ficava
     * pendente até 20 min (o acompanhamento guarda a oferta para achar aceite não lido) e só entrava
     * quando a corrida seguinte era aceita — a taxa caía justamente ao aceitar. Aceite lido depois
     * (embarque) ainda marca a oferta como aceita e a taxa volta.
     */
    fun stillOpen(tracking: Boolean, queued: Boolean, goneForMs: Long?): Boolean =
        tracking && (queued || goneForMs == null || goneForMs < DECIDE_MS)

    /**
     * Taxa de cancelamento: das aceitas (mesmo canceladas depois), as canceladas pelo motorista. A
     * cancelada pelo passageiro continua entre as aceitas e não conta como cancelada — na Uber, "Viagens
     * aceitas 100" = concluídas + canceladas + cancelamentos protegidos.
     */
    fun cancellation(offers: List<RateOffer>, base: RateBase?): RideRate {
        val took = offers.sortedBy { it.at }.distinctBy { it.at }.filter { it.took }
        return windowed(took, base, 0) { it.cancelled }
    }

    private fun windowed(decided: List<RateOffer>, base: RateBase?, pending: Int, hit: (RateOffer) -> Boolean): RideRate {
        if (base != null) {
            val size = base.size?.takeIf { it > 0 } ?: WINDOW
            val after = decided.filter { it.at > base.at }
            if (after.size < size) {
                val baseHits = base.hits?.toDouble() ?: (base.percent / 100.0 * size)
                val tail = knownTail(decided.filter { it.at <= base.at }, base, size, baseHits, hit)
                val tailHits = tail.count(hit)
                val unknown = size - tail.size
                val hits = if (after.size <= unknown) {
                    // As que o MApp não viu saem primeiro, na média delas.
                    val unknownLeft = if (unknown > 0) (baseHits - tailHits) * (unknown - after.size) / unknown else 0.0
                    unknownLeft + tailHits + after.count(hit)
                } else {
                    // Já saíram todas as não vistas: a janela é toda conhecida.
                    (tail + after).takeLast(size).count(hit).toDouble()
                }
                return RideRate(hits / size * 100.0, after.count(hit), after.size, base, pending)
            }
        }
        val last = decided.takeLast(WINDOW)
        val h = last.count(hit)
        return RideRate(if (last.isEmpty()) null else h * 100.0 / last.size, h, last.size, null, pending)
    }

    /**
     * Decisões vistas pelo MApp antes da leitura que dá para afirmar que são as últimas da janela da
     * Uber, da mais antiga para a mais nova: todas as [size] últimas quando a contagem bate exatamente
     * com a da Uber (e as últimas 10 também); senão só as últimas 10, se baterem com o "7/10" da página;
     * senão nenhuma (todas saem pela média).
     */
    fun knownTail(before: List<RateOffer>, base: RateBase, size: Int, baseHits: Double, hit: (RateOffer) -> Boolean): List<RateOffer> {
        val recentSize = base.recentSize ?: return emptyList()
        val recentHits = base.recentHits ?: return emptyList()
        if (before.size < recentSize || before.takeLast(recentSize).count(hit) != recentHits) return emptyList()
        val full = before.takeLast(size)
        if (base.counted && full.size == size && full.count(hit) == base.hits) return full
        val tail = before.takeLast(recentSize)
        val unknownHits = baseHits - recentHits
        return if (unknownHits >= 0 && unknownHits <= size - recentSize) tail else emptyList()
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

    /** Textos em volta do título da página de detalhes que vão para o Registro. */
    private const val DETAIL_SPAN = 12

    /** Contagens da página de detalhes (a janela da Uber é de 100). */
    private const val MAX_COUNT = 1000
    private val COUNT = Regex("""^\d{1,4}$""")
    private val FRACTION = Regex("""^(\d{1,3}) ?/ ?(\d{1,3})""")

    fun read(platform: Platform, texts: List<String>): UberRates? {
        if (platform != Platform.UBER) return null
        val norm = texts.map(::normalize)
        // Página de detalhes do indicador (contagem das últimas 100): vale mais que a % solta.
        val details = Kind.entries.mapNotNull { kind -> detail(norm, kind)?.let { kind to it } }.toMap()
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
        fun reading(kind: Kind) = details[kind] ?: values[kind]?.let { RateReading(it) }
        val acceptance = reading(Kind.ACCEPT)
        val cancellation = reading(Kind.CANCEL)
        if (acceptance == null && cancellation == null) return null
        val span = if (details.isEmpty()) WINDOW + 1 else DETAIL_SPAN
        val from = (labels.values.minOrNull()!! - span).coerceAtLeast(0)
        val to = (labels.values.maxOrNull()!! + span).coerceAtMost(texts.size - 1)
        return UberRates(acceptance, cancellation, texts.subList(from, to + 1).map { it.trim() })
    }

    // ------------------------------------------------------------------ página de detalhes

    /**
     * Página de detalhes do indicador (print de 01/12/2026): título "Taxa de aceitação" / "Taxa de
     * cancelamento", "7/10 últimas 10 solicitações exclusivas" (ou "1/10 últimas 10 viagens aceitas") e
     * as linhas com número — aceitação: "Solicitações de viagem exclusivas 100", "Aceitas 56",
     * "Recusadas 44"; cancelamento: "Viagens aceitas 100", "Viagens concluídas 87", "Viagens canceladas
     * 6", "Cancelamentos protegidos 7". A % vem da contagem (exata), não do número grande.
     */
    private fun detail(norm: List<String>, kind: Kind): RateReading? {
        val title = if (kind == Kind.ACCEPT) "taxa de aceitacao" else "taxa de cancelamento"
        if (norm.none { it == title }) return null
        val hits: Int
        val size: Int
        if (kind == Kind.ACCEPT) {
            val yes = row(norm) { it == "aceitas" }
            val no = row(norm) { it == "recusadas" }
            val total = row(norm) { it.startsWith("solicitacoes de viagem") || it == "solicitacoes exclusivas" }
            size = total ?: if (yes != null && no != null) yes + no else return null
            hits = yes ?: no?.let { size - it } ?: return null
        } else {
            val cancelled = row(norm) { it == "viagens canceladas" } ?: return null
            val done = row(norm) { it == "viagens concluidas" }
            val shielded = row(norm) { it.startsWith("cancelamentos protegidos") }
            size = row(norm) { it == "viagens aceitas" }
                ?: if (done != null) done + cancelled + (shielded ?: 0) else return null
            hits = cancelled
        }
        if (size !in 1..MAX_COUNT || hits !in 0..size) return null
        val recent = recent(norm, if (kind == Kind.ACCEPT) "solicitacoes" else "viagens aceitas")
        return RateReading(hits * 100.0 / size, hits, size, recent?.first, recent?.second)
    }

    /** Número da linha [label]: o texto inteiro logo depois do rótulo (até 2 adiante — ícone no meio). */
    private fun row(norm: List<String>, label: (String) -> Boolean): Int? {
        val i = norm.indexOfFirst(label).takeIf { it >= 0 } ?: return null
        return (i + 1..i + 2).firstNotNullOfOrNull { j -> norm.getOrNull(j)?.let { COUNT.matchEntire(it) }?.value?.toIntOrNull() }
    }

    /** "7/10 últimas 10 solicitações exclusivas" (num texto só ou "7/10" + "últimas 10 …"). */
    private fun recent(norm: List<String>, about: String): Pair<Int, Int>? {
        norm.forEachIndexed { i, t ->
            val m = FRACTION.find(t) ?: return@forEachIndexed
            val rest = t.substring(m.range.last + 1).trim().ifEmpty { norm.getOrNull(i + 1).orEmpty() }
            if (!rest.startsWith("ultimas") || !rest.contains(about)) return@forEachIndexed
            val h = m.groupValues[1].toInt()
            val n = m.groupValues[2].toInt()
            if (n in 1..MAX_COUNT && h in 0..n) return h to n
        }
        return null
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
