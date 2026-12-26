package br.com.mapp.reader.parser

import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.PointRole
import br.com.mapp.core.model.RawOffer

/** Converte os textos visíveis da tela em uma oferta. Função pura: sem Android, testável na JVM. */
interface OfferParser {
    val platform: Platform

    /**
     * Devolve null se os textos não formam uma oferta (sem valor em R$, ou sem distância/tempo/endereço).
     *
     * [fromOcr] = os textos vieram da imagem da tela (OCR), não da árvore de Acessibilidade: endereços
     * chegam quebrados em 2–3 linhas, há ruído de ícones e a regra é mais rígida (botão de aceitar
     * ou os dois trechos completos).
     */
    fun parse(texts: List<String>, fromOcr: Boolean = false): RawOffer?

    /**
     * A tela ainda mostra [offer]? (algum trecho tempo+km igual ao dela). Serve para não "perder" a
     * oferta quando parte do cartão está coberta e o preço não pôde ser lido.
     */
    fun stillShows(texts: List<String>, offer: RawOffer): Boolean

    /** Tipo da corrida (UberX, Comfort...) no texto bruto gravado no histórico, ou null. */
    fun categoryIn(rawText: String): String? = null
}

object OfferParsers {
    fun forPlatform(platform: Platform): OfferParser = when (platform) {
        Platform.UBER -> UberParser
        Platform.NINETY_NINE -> NinetyNineParser
        Platform.INDRIVE -> InDriveParser
    }
}

/**
 * Uber Driver. Formato esperado (CALIBRAR com capturas reais):
 *   "UberX" · "R$ 18,40" · "★ 4,92" · "4 min (1,2 km) de distância" · "Rua A, 123 - Bairro"
 *   · "Viagem: 22 min (12,5 km)" · "Av. B, 456 - Bairro"
 * Busca = par com "de distância"/1º par; viagem = par com "Viagem"/2º par.
 */
object UberParser : BaseOfferParser(Platform.UBER) {
    // Na Uber o cartão da oferta aparece por cima da tela inicial (ganhos "R$ 0,00", "1-3 min", "+R$ 4"):
    // lê só o bloco do cartão.
    override val scopeToOfferBlock = true
    // A aba Ganhos lista as viagens com valor, tempo, km e endereço e virava Card (relato do dono,
    // 12/12/2026): só o cartão da oferta conta.
    override val requiresCardMarker = true
    override val nonAddressTexts = listOf(
        "UberX", "Comfort", "Black", "Uber Black", "Uber Flash", "Flash", "Moto", "Uber Moto", "Juntos",
        "Electric", "Uber Electric", "Elétrico", "Priority", "Prioridade", "Bag", "Exclusivo", "Viagem", "Aceitar", "Corresponder",
    )
    override val categoryAliases = mapOf(
        "uberx" to "UberX",
        "comfort" to "Comfort", "ubercomfort" to "Comfort",
        "black" to "Black", "uberblack" to "Black", "blackbag" to "Black", "uberblackbag" to "Black",
        "eletrico" to "Electric", "ubereletrico" to "Electric", "comforteletrico" to "Electric",
        // A Uber mostra a modalidade em inglês ("Electric") e o MApp usa o mesmo nome; o OCR às vezes perde/troca uma letra.
        "electric" to "Electric", "uberelectric" to "Electric", "comfortelectric" to "Electric",
        "uberxelectric" to "Electric", "eletric" to "Electric", "electrc" to "Electric", "elecric" to "Electric",
        "green" to "Electric", "ubergreen" to "Electric", "planet" to "Electric", "uberplanet" to "Electric",
        "flash" to "Flash", "uberflash" to "Flash", "flashmoto" to "Flash",
        "moto" to "Moto", "ubermoto" to "Moto",
        "priority" to "Prioridade", "prioridade" to "Prioridade", "uberpriority" to "Prioridade",
        "juntos" to "Juntos", "uberjuntos" to "Juntos",
        "bag" to "Bag", "uberxbag" to "Bag",
    )
}

/**
 * 99 Motorista. Formato real (print de 26/12/2026), sem botão — a oferta inteira é tocável:
 *   "Plus • Pgto. no app" · "R$14,30" · "1,3x" · "R$1,90/km" · "R$2,42 Tarifa base dinâmica incl."
 *   · "4,89 • 891 corridas" · "Perfil Premium" · "8 min (3 km)" · "Avenida X, 329, Bairro"
 *   · "9 min (4,5 km)" · "Hospital Y - HNSC, Avenida Z…"
 */
object NinetyNineParser : BaseOfferParser(Platform.NINETY_NINE) {
    override val nonAddressTexts = listOf(
        "99Pop", "Pop", "99Comfort", "Comfort", "99Taxi", "Táxi", "Taxi", "99Moto", "Moto", "Pop Expresso",
        "99Entrega", "Entrega", "Negocia", "99 Negocia", "Aceitar", "Aceitar corrida",
    )
    override val categoryAliases = mapOf(
        "99pop" to "Pop", "pop" to "Pop",
        "popexpresso" to "Pop Expresso", "99popexpresso" to "Pop Expresso",
        "99comfort" to "Comfort", "comfort" to "Comfort",
        "99taxi" to "Táxi", "taxi" to "Táxi",
        "99moto" to "Moto", "moto" to "Moto",
        "plus" to "Plus", "99plus" to "Plus",
        "99entrega" to "Entrega", "entrega" to "Entrega",
        "99negocia" to "Negocia", "negocia" to "Negocia",
    )

    /**
     * Tela inicial da 99 (print de 25/12/2026): o anúncio "99 Abastece" tem valor ("R$5,54"), endereço do
     * posto e distância ("6.5km") e virava Card de corrida. Sai da leitura antes de procurar a oferta — se
     * uma oferta de verdade aparecer por cima, ela é lida sem se misturar com o posto.
     */
    override fun prepare(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            val end = if (isFuelTitle(lines[i])) fuelAdEnd(lines, i) else null
            if (end != null) i = end + 1 else out += lines[i++]
        }
        return out
    }

    /**
     * Valor + endereço não basta na 99: precisa do botão Aceitar ou de um trecho com tempo E km. Com o
     * "99 Abastece" na tela (lista de postos também tem tempo e km), do botão ou dos dois trechos.
     */
    override fun isOffer(texts: List<String>, fullLegs: Int, hasButton: Boolean): Boolean =
        hasButton || fullLegs >= (if (texts.any(::isFuelTitle)) 2 else 1)

    private fun isFuelTitle(line: String): Boolean =
        line.length <= 30 && ParseUtils.fold(line).filter { it.isLetterOrDigit() }.contains("99abastece")

    /** Última linha do anúncio (a distância do posto), ou null se ele não termina como um anúncio. */
    private fun fuelAdEnd(lines: List<String>, title: Int): Int? {
        for (i in title + 1..minOf(title + FUEL_AD_LINES, lines.lastIndex)) {
            if (ParseUtils.isAcceptLine(lines[i], acceptKeywords) || ParseUtils.findDurations(lines[i]).isNotEmpty()) return null
            if (ParseUtils.findDistances(lines[i]).isNotEmpty()) {
                // "1,2 km" seguido de "4 min" é trecho de corrida, não a distância do posto.
                val next = lines.getOrNull(i + 1)
                return i.takeIf { next == null || ParseUtils.findDurations(next).isEmpty() }
            }
        }
        return null
    }

    private const val FUEL_AD_LINES = 9
}

/**
 * inDrive. Formato esperado (CALIBRAR com capturas reais): o cartão costuma listar origem e destino
 * ANTES das distâncias, e o motorista pode ver botões com contrapropostas ("R$ 24", "R$ 26") DEPOIS
 * do preço do passageiro — por isso o 1º preço "puro" é o escolhido.
 *   "Carlos" · "★ 4,87 (152)" · "R$ 22" · "Rua E, 1500 - Bairro" · "Av. F, 900 - Bairro"
 *   · "1,4 km · 4 min" · "Viagem: 8,7 km · 21 min"
 */
object InDriveParser : BaseOfferParser(Platform.INDRIVE) {
    override val nonAddressTexts = listOf(
        "Cidade", "Moto", "Entrega", "Frete", "Intermunicipal", "Aceitar", "Oferecer seu preço",
    )
    override val categoryAliases = mapOf(
        "cidade" to "Cidade", "moto" to "Moto", "entrega" to "Entrega", "frete" to "Frete",
        "intermunicipal" to "Intermunicipal",
    )
}

/** Implementação comum: as plataformas só trocam palavras-chave/listas. */
abstract class BaseOfferParser(final override val platform: Platform) : OfferParser {

    enum class LegKind { PICKUP, TRIP }

    /** Um par tempo/distância (ou só um deles) e as linhas onde apareceu. */
    data class Leg(
        val minutes: Int?,
        val km: Double?,
        val line: Int,
        val lineEnd: Int = line,
        val kind: LegKind? = null,
    ) {
        val partial: Boolean get() = minutes == null || km == null
        fun complements(o: Leg) = (minutes == null) != (o.minutes == null) && (km == null) != (o.km == null)
    }

    // Palavras (minúsculas, sem acento) perto de um par que indicam BUSCA. CALIBRAR.
    protected open val pickupKeywords: List<String> = listOf(
        "de distancia", "ate o passageiro", "ate passageiro", "ate o cliente", "ate voce", "de voce",
        "embarque", "buscar", "busca", "away", "pickup", "para chegar",
    )

    // Palavras perto de um par que indicam VIAGEM. CALIBRAR.
    protected open val tripKeywords: List<String> = listOf(
        "viagem", "corrida", "trajeto", "percurso", "destino", "trip", "duracao",
    )

    // Preços em linhas com estas palavras têm prioridade menor (dinâmico, promoções, ganhos do dia...).
    protected open val secondaryPriceKeywords: List<String> = listOf(
        "inclu", "dinamic", "promo", "bonus", "taxa", "gorjeta", "pedagio", "desconto", "ganhos", "saldo", "meta",
    )

    /** Textos exatos que nunca são endereço (categorias, botões). */
    protected open val nonAddressTexts: List<String> = emptyList()

    /**
     * Tipos de corrida: linha inteira (minúscula, sem acento, só letras e números) → nome mostrado.
     * Ex.: "UberX", "Uberx" (OCR) e "Uber X" viram "uberx" → "UberX".
     */
    protected open val categoryAliases: Map<String, String> = emptyMap()

    /** Botões que só existem no cartão de oferta (minúsculas, sem acento). Delimitam o fim do bloco. */
    protected open val acceptKeywords: List<String> = ParseUtils.ACCEPT_KEYWORDS

    /**
     * true = antes de ler, recorta só o bloco do cartão: do preço mais próximo ANTES do 1º par
     * completo (tempo + km) até o botão Aceitar. Evita misturar textos da tela de fundo.
     */
    protected open val scopeToOfferBlock: Boolean = false

    /**
     * true = só é oferta com uma marca que existe apenas no cartão da oferta ([hasCardMarker]): botão
     * Aceitar/Selecionar, "Est. de R$/km", nota do passageiro com o nº de viagens ou "de distância".
     * Valor + tempo/km + endereço sozinhos também aparecem em listas de viagens (aba Ganhos da Uber).
     */
    protected open val requiresCardMarker: Boolean = false

    /** Se só existe UM par sem rótulo, ele é a viagem (true) ou a busca (false)? CALIBRAR. */
    protected open val singleUnlabeledLegIsTrip: Boolean = true

    /** Tira da tela o que não é da oferta (anúncios do app) antes de ler. */
    protected open fun prepare(lines: List<String>): List<String> = lines

    /** Regra extra do app para ser oferta: [texts] = tela inteira, [fullLegs] = trechos com tempo e km. */
    protected open fun isOffer(texts: List<String>, fullLegs: Int, hasButton: Boolean): Boolean = true

    // Entre tempo e distância de um mesmo par só pode haver sinais (nunca letras ou números):
    // "4 min (1,2 km)", "3 min · 0,9 km", e o que o OCR fizer do "•" ("6 min « 1.6 km", "29 minutos * 14.8 km").
    private val pairGap = Regex("""^[^\p{L}\d]{0,6}$""")

    override fun parse(texts: List<String>, fromOcr: Boolean): RawOffer? {
        val split = ParseUtils.splitLines(texts)
        // Árvore: textos repetidos (contentDescription do pai que repete os filhos) entram uma vez só.
        // OCR: não há repetição, e linhas iguais ("Porto Alegre" nos dois endereços) precisam ficar.
        val screen = if (fromOcr) split.map(ParseUtils::cleanOcrLine) else split.distinct()
        val all = prepare(screen)
        val lines = if (scopeToOfferBlock) offerBlock(all, dedupe = !fromOcr) ?: return null else all
        if (requiresCardMarker && !hasCardMarker(lines)) return null
        val price = pickPrice(lines) ?: return null

        val legs = extractLegs(lines, dedupe = !fromOcr)
        val (pickup, trip) = classify(legs)

        // Paradas no caminho: aviso no cartão ("Várias paradas", "2 paradas") e/ou "Parada: Rua X". CALIBRAR.
        val labeledStops = lines.mapNotNull { ParseUtils.labeledStop(it, nonAddressTexts) }
        val marker = lines.firstNotNullOfOrNull(ParseUtils::stopMarker) ?: markerAbove(all, dedupe = !fromOcr)
        val multiStop = marker != null || labeledStops.isNotEmpty()

        val addresses = (if (fromOcr) wrappedAddresses(lines, pickup, trip, multiStop) else null)
            ?: pickAddresses(lines, legs, pickup, trip, multiStop)
        val pickupAddress = addresses.pickup
        val dropoffAddress = addresses.dropoff
        val stopAddresses = (addresses.stops + labeledStops).distinct()

        // Só preço não basta (ex.: "Ganhos de hoje R$ 120,00" ou "R$ 0,00" + "1-3 min" na tela inicial):
        // precisa de um par completo (tempo + km) ou de um endereço.
        val fullLegs = legs.count { !it.partial }
        if (fullLegs == 0 && pickupAddress == null && dropoffAddress == null) return null
        if (!isOffer(screen, fullLegs, lines.any(::isAcceptButton))) return null
        // Imagem tem mais ruído (mapa, outras telas): só é oferta com o botão de aceitar ou com os
        // dois trechos completos (busca + viagem).
        if (fromOcr && fullLegs < 2 && lines.none(::isAcceptButton)) return null

        return RawOffer(
            platform = platform,
            price = price,
            tripKm = trip?.km,
            tripMin = trip?.minutes,
            pickupKm = pickup?.km ?: pickupKmFromRate(lines, price, trip?.km),
            pickupMin = pickup?.minutes,
            pickupAddress = pickupAddress,
            dropoffAddress = dropoffAddress,
            passengerRating = lines.firstNotNullOfOrNull { ParseUtils.parseRating(it) },
            category = detectCategory(all, extractLegs(all, dedupe = !fromOcr).filter { !it.partial }.minOfOrNull { it.line }),
            rawText = all.joinToString("\n"), // texto completo da tela: útil para calibrar
            stopAddresses = stopAddresses,
            stopCount = maxOf(marker ?: 0, stopAddresses.size),
        )
    }

    /**
     * Km da busca ilegível (ex.: OCR leu "l6 km"): a Uber mostra "Est. de R$1,96/km" = preço ÷ (busca +
     * viagem), então busca = preço ÷ taxa − viagem. A taxa vem arredondada: resultado com 1 casa.
     */
    private fun pickupKmFromRate(lines: List<String>, price: Double, tripKm: Double?): Double? {
        if (tripKm == null) return null
        val rate = ParseUtils.findPerKmRate(lines) ?: return null
        val pickup = Math.round((price / rate - tripKm) * 10) / 10.0
        return pickup.takeIf { it in 0.1..MAX_DERIVED_PICKUP_KM }
    }

    // ------------------------------------------------------------------ tipo da corrida

    /**
     * Tipo da linha, ou null. Linhas longas (frases, endereços) nunca são tipo. O OCR às vezes junta o
     * selo ao tipo na mesma linha ("Uberx Exclusivo"): o selo é ignorado.
     */
    fun categoryOf(text: String): String? {
        // 99: "Plus • Pgto. no app" — a forma de pagamento vem na mesma linha do tipo.
        val line = PAYMENT_SUFFIX.replace(ParseUtils.fold(text), "")
        val key = ParseUtils.fold(line).filter { it.isLetterOrDigit() }
        if (key.isEmpty() || key.length > MAX_CATEGORY_CHARS) return null
        categoryAliases[key]?.let { return it }
        val words = ParseUtils.fold(line).split(NON_WORD).filter { it.isNotEmpty() }
        val rest = words.filterNot { it in BADGE_WORDS }
        if (rest.isEmpty() || rest.size == words.size) return null
        return categoryAliases[rest.joinToString("")]
    }

    /** Tipo no texto bruto gravado: mesma regra da leitura ao vivo (o último tipo antes do 1º par). */
    override fun categoryIn(rawText: String): String? {
        if (rawText.isBlank()) return null
        val lines = rawText.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        return detectCategory(lines, extractLegs(lines, dedupe = false).filter { !it.partial }.minOfOrNull { it.line })
    }

    /**
     * O tipo fica no topo do cartão, antes do preço: vale o último encontrado até [anchor] (1º par
     * tempo + km da oferta). Sem nenhum antes, o primeiro da tela.
     */
    fun detectCategory(lines: List<String>, anchor: Int?): String? {
        val hits = lines.mapIndexedNotNull { i, line -> categoryOf(line)?.let { i to it } }
        if (hits.isEmpty()) return null
        return (anchor?.let { a -> hits.lastOrNull { it.first <= a } } ?: hits.first()).second
    }

    // ------------------------------------------------------------------ bloco do cartão

    override fun stillShows(texts: List<String>, offer: RawOffer): Boolean {
        val lines = ParseUtils.splitLines(texts).map(ParseUtils::cleanOcrLine)
        return extractLegs(lines, dedupe = false).any { leg ->
            !leg.partial && (
                (leg.km == offer.tripKm && leg.minutes == offer.tripMin) ||
                    (leg.km == offer.pickupKm && leg.minutes == offer.pickupMin)
                )
        }
    }

    private fun isAcceptButton(line: String): Boolean = ParseUtils.isAcceptLine(line, acceptKeywords)

    /** Alguma linha que só o cartão da oferta tem (ver [requiresCardMarker]). */
    fun hasCardMarker(lines: List<String>): Boolean = lines.any { line ->
        ParseUtils.isOfferButton(line, acceptKeywords) || ParseUtils.isPerKmEstimate(line) ||
            ParseUtils.hasRatingWithTrips(line) || ParseUtils.hasPickupLabel(line)
    }

    /**
     * Valor da corrida numa linha: maior que zero ("R$ 0,00" = ganhos do dia), sem ser acréscimo
     * ("+R$ 4") nem taxa ("R$1,50/km").
     */
    private fun realPrice(line: String): Double? = ParseUtils.findMoney(line).firstOrNull {
        it.value > 0.0 && !line.substring(0, it.start).trimEnd().endsWith('+') && !ParseUtils.isRate(line, it.end)
    }?.value

    /** Recorte do cartão da oferta, ou null se não há par completo (tela sem oferta). */
    fun offerBlock(lines: List<String>, dedupe: Boolean = true): List<String>? {
        val firstFull = extractLegs(lines, dedupe).filter { !it.partial }.minOfOrNull { it.line } ?: return null
        val candidates = (firstFull downTo 0)
        val start = candidates.firstOrNull { ParseUtils.isMoneyOnly(lines[it]) && realPrice(lines[it]) != null }
            ?: candidates.firstOrNull { realPrice(lines[it]) != null }
            ?: return null
        val accept = (firstFull until lines.size).firstOrNull { isAcceptButton(lines[it]) }
        return lines.subList(start, (accept ?: lines.lastIndex) + 1)
    }

    // ------------------------------------------------------------------ preço

    private fun pickPrice(lines: List<String>): Double? {
        var best: Double? = null
        var bestPriority = Int.MAX_VALUE
        lines.forEach { line ->
            val folded = ParseUtils.fold(line)
            val priority = when {
                ParseUtils.isMoneyOnly(line) -> 0
                secondaryPriceKeywords.any { folded.contains(it) } -> 2
                else -> 1
            }
            if (priority >= bestPriority) return@forEach
            best = realPrice(line) ?: return@forEach
            bestPriority = priority
        }
        return best
    }

    // ------------------------------------------------------------------ pares tempo/distância

    private enum class Dim { MIN, KM }
    private class Item(val dim: Dim, val m: Measure)
    private class Group(val minutes: Int?, val km: Double?, val start: Int, val end: Int)

    /** [dedupe]: junta pares iguais repetidos (só faz sentido na árvore, onde pai e filho repetem o texto). */
    fun extractLegs(lines: List<String>, dedupe: Boolean = true): List<Leg> {
        val perLine = lines.mapIndexed { i, line -> legsInLine(line, i) }

        // Junta "3 min" e "1,2 km" quando vêm em linhas vizinhas, cada uma sozinha.
        val merged = mutableListOf<Leg>()
        var i = 0
        while (i < lines.size) {
            val cur = perLine[i]
            val next = perLine.getOrNull(i + 1)
            if (cur.size == 1 && next != null && next.size == 1 && cur[0].partial && next[0].partial &&
                cur[0].complements(next[0])
            ) {
                val a = cur[0]
                val b = next[0]
                merged += Leg(a.minutes ?: b.minutes, a.km ?: b.km, i, i + 1, a.kind ?: b.kind)
                i += 2
            } else {
                merged += cur
                i++
            }
        }

        // Rótulo em linha separada: "de distância" logo depois, ou "Viagem"/"Embarque" logo antes.
        val labeled = merged.map { leg ->
            if (leg.kind != null) return@map leg
            val after = lines.getOrNull(leg.lineEnd + 1)?.takeIf { isLabel(it) && isSuffixLabel(it) }
            val before = lines.getOrNull(leg.line - 1)?.takeIf { isLabel(it) && !isSuffixLabel(it) }
            val kind = after?.let { hintFor("", it) } ?: before?.let { hintFor(it, "") }
            leg.copy(kind = kind)
        }

        if (!dedupe) return labeled
        // Mesmo par repetido (texto do pai + do filho): fica o primeiro, herdando o rótulo se faltar.
        val out = mutableListOf<Leg>()
        for (leg in labeled) {
            val idx = out.indexOfFirst { it.minutes == leg.minutes && it.km == leg.km }
            if (idx < 0) out += leg
            else if (out[idx].kind == null && leg.kind != null) out[idx] = out[idx].copy(kind = leg.kind)
        }
        return out
    }

    private fun legsInLine(line: String, index: Int): List<Leg> {
        if (ParseUtils.hasStreetPrefix(line)) return emptyList() // "Rodovia SP-280, km 25" não é distância
        // Número que faz parte de um valor em R$ não é distância ("Est. de R$1,50 km" = taxa por km).
        val money = ParseUtils.findMoney(line)
        val items = (ParseUtils.findDurations(line).map { Item(Dim.MIN, it) } +
            ParseUtils.findDistances(line).map { Item(Dim.KM, it) })
            .filter { item -> money.none { it.start < item.m.end && item.m.start < it.end } }
            .sortedBy { it.m.start }
        if (items.isEmpty()) return emptyList()

        val groups = mutableListOf<Group>()
        var i = 0
        while (i < items.size) {
            val a = items[i]
            val b = items.getOrNull(i + 1)
            if (b != null && a.dim != b.dim && pairGap.matches(line.substring(a.m.end, b.m.start))) {
                groups += group(a, b)
                i += 2
            } else {
                groups += group(a, null)
                i++
            }
        }

        return groups.mapIndexed { k, g ->
            val prevEnd = groups.getOrNull(k - 1)?.end ?: 0
            val nextStart = groups.getOrNull(k + 1)?.start ?: line.length
            val before = line.substring(prevEnd, g.start)
            val after = line.substring(g.end, nextStart)
            Leg(g.minutes, g.km, index, index, hintFor(before, after))
        }
    }

    private fun group(a: Item, b: Item?): Group {
        val all = listOfNotNull(a, b)
        return Group(
            minutes = all.firstOrNull { it.dim == Dim.MIN }?.m?.value?.toInt(),
            km = all.firstOrNull { it.dim == Dim.KM }?.m?.value,
            start = all.minOf { it.m.start },
            end = all.maxOf { it.m.end },
        )
    }

    /** Palavra-chave mais próxima do par (depois dele ou antes dele) decide se é busca ou viagem. */
    private fun hintFor(before: String, after: String): LegKind? {
        val b = ParseUtils.fold(before)
        val a = ParseUtils.fold(after)
        var best: LegKind? = null
        var bestDistance = Int.MAX_VALUE
        fun consider(keywords: List<String>, kind: LegKind) {
            for (kw in keywords) {
                val ia = a.indexOf(kw)
                if (ia in 0 until bestDistance) { bestDistance = ia; best = kind }
                val ib = b.lastIndexOf(kw)
                if (ib >= 0) {
                    val d = b.length - (ib + kw.length)
                    if (d < bestDistance) { bestDistance = d; best = kind }
                }
            }
        }
        consider(pickupKeywords, LegKind.PICKUP)
        consider(tripKeywords, LegKind.TRIP)
        return best
    }

    private fun isLabel(line: String): Boolean {
        if (line.length > 40 || ParseUtils.hasMoney(line)) return false
        if (ParseUtils.findDurations(line).isNotEmpty() || ParseUtils.findDistances(line).isNotEmpty()) return false
        val f = ParseUtils.fold(line)
        if (RIDE_COUNT.containsMatchIn(f)) return false
        return (pickupKeywords + tripKeywords).any { f.contains(it) }
    }

    /** "de distância", "de viagem" completam o par anterior; "Viagem", "Embarque" rotulam o próximo. */
    private fun isSuffixLabel(line: String): Boolean {
        val f = ParseUtils.fold(line).trim()
        return listOf("de ", "da ", "do ", "away", "trip").any { f.startsWith(it) }
    }

    fun classify(all: List<Leg>): Pair<Leg?, Leg?> {
        // Com dois pares completos (tempo + km), pedaços soltos ("1-3 min" do mapa) não entram na conta.
        val legs = if (all.count { !it.partial } >= 2) all.filter { !it.partial } else all
        var pickup = legs.firstOrNull { it.kind == LegKind.PICKUP }
        var trip = legs.firstOrNull { it.kind == LegKind.TRIP }
        val free = legs.filter { it.kind == null }.toMutableList()
        when {
            pickup == null && trip == null -> when {
                free.size >= 2 -> { pickup = free[0]; trip = free[1] } // ordem usual: busca, depois viagem
                free.size == 1 -> if (singleUnlabeledLegIsTrip) trip = free[0] else pickup = free[0]
            }
            pickup == null -> pickup = free.firstOrNull()
            trip == null -> trip = free.firstOrNull()
        }
        return pickup to trip
    }

    // ------------------------------------------------------------------ endereços

    /** Endereços lidos: coleta, destino final e paradas no caminho (em ordem). */
    private data class Addresses(val pickup: String?, val dropoff: String?, val stops: List<String> = emptyList())

    /**
     * Aviso de paradas logo acima do bloco da oferta (até 6 linhas antes do 1º trecho completo): o
     * recorte do bloco começa no preço e um selo no topo do cartão ficaria de fora.
     */
    private fun markerAbove(all: List<String>, dedupe: Boolean): Int? {
        val first = extractLegs(all, dedupe).filter { !it.partial }.minOfOrNull { it.line } ?: return null
        return all.subList((first - MARKER_LOOKBACK).coerceAtLeast(0), first).firstNotNullOfOrNull(ParseUtils::stopMarker)
    }

    /**
     * OCR: no layout "trecho → endereço → trecho → endereço" (cartão da Uber) cada endereço são as
     * linhas de texto logo abaixo do seu trecho, juntas. Com paradas ([multiStop]) o que vem depois da
     * viagem é separado em blocos (ver [addressBlocks]): o último é o destino, os outros são paradas.
     * Devolve null se o layout não for esse.
     */
    private fun wrappedAddresses(lines: List<String>, pickup: Leg?, trip: Leg?, multiStop: Boolean): Addresses? {
        if (pickup == null || trip == null || pickup.lineEnd >= trip.line) return null
        val first = joinAddressLines(lines, pickup.lineEnd + 1, trip.line) ?: return null
        if (!multiStop) return Addresses(first, joinAddressLines(lines, trip.lineEnd + 1, lines.size))
        val blocks = addressBlocks(lines, trip.lineEnd + 1, lines.size)
        return Addresses(first, blocks.lastOrNull(), blocks.dropLast(1))
    }

    private fun joinAddressLines(lines: List<String>, from: Int, until: Int): String? {
        val parts = ArrayList<String>(MAX_ADDRESS_LINES)
        var i = from
        while (i < until && parts.size < MAX_ADDRESS_LINES && !isAcceptButton(lines[i]) &&
            ParseUtils.isAddressPart(lines[i], nonAddressTexts)
        ) {
            parts += lines[i]
            i++
        }
        if (parts.isEmpty()) return null
        val joined = parts.joinToString(" ")
        return ParseUtils.extractAddress(joined, nonAddressTexts)?.address ?: joined
    }

    /**
     * OCR com paradas: linha que começa com tipo de logradouro ("Rua", "Av.") ou que vem depois de um
     * rótulo/aviso de parada abre um endereço novo; as linhas seguintes que são pedaço de endereço
     * (bairro, cidade) completam o mesmo. Parada rotulada na própria linha fica de fora (já lida).
     */
    private fun addressBlocks(lines: List<String>, from: Int, until: Int): List<String> {
        val blocks = ArrayList<MutableList<String>>()
        var open = false // o bloco atual ainda aceita continuação
        var i = from
        while (i < until && !isAcceptButton(lines[i])) {
            val line = lines[i]
            when {
                ParseUtils.stopMarker(line) != null || ParseUtils.isStopLabelOnly(line) ||
                    ParseUtils.labeledStop(line, nonAddressTexts) != null -> open = false
                ParseUtils.hasStreetPrefix(line) && ParseUtils.isAddressPart(line, nonAddressTexts) -> {
                    blocks += mutableListOf(line)
                    open = true
                }
                ParseUtils.isAddressPart(line, nonAddressTexts) -> {
                    if (open && blocks.last().size < MAX_ADDRESS_LINES) {
                        blocks.last() += line
                    } else {
                        blocks += mutableListOf(line)
                        open = true
                    }
                }
                else -> open = false
            }
            i++
        }
        return blocks.map { parts ->
            val joined = parts.joinToString(" ")
            ParseUtils.extractAddress(joined, nonAddressTexts)?.address ?: joined
        }
    }

    private fun pickAddresses(lines: List<String>, legs: List<Leg>, pickup: Leg?, trip: Leg?, multiStop: Boolean): Addresses {
        val found = lines.mapIndexedNotNull { i, line ->
            // "Parada: Rua X" é parada, não coleta/destino.
            if (ParseUtils.labeledStop(line, nonAddressTexts) != null) return@mapIndexedNotNull null
            ParseUtils.extractAddress(line, nonAddressTexts)?.let { i to it }
        }
        var pickupAddress = found.firstOrNull { it.second.role == PointRole.PICKUP }?.second?.address
        var dropoffAddress = found.firstOrNull { it.second.role == PointRole.DROPOFF }?.second?.address
        val unlabeled = found.filter { it.second.role == null }

        // Preferência: endereços DEPOIS do 1º par (Uber/99). Sem nenhum depois: os de antes (inDrive).
        val firstLegLine = legs.minOfOrNull { it.line }
        val after = if (firstLegLine == null) unlabeled else unlabeled.filter { it.first > firstLegLine }
        val pool = (after.ifEmpty { unlabeled }).map { it.first to it.second.address }.toMutableList()

        // Com paradas e 3+ endereços sem rótulo: 1º = coleta, último = destino, os do meio = paradas.
        if (multiStop && pickupAddress == null && dropoffAddress == null && pool.size >= 3) {
            return Addresses(pool.first().second, pool.last().second, pool.subList(1, pool.size - 1).map { it.second })
        }
        // Um único endereço logo após o par da viagem (e a busca antes dela) = destino.
        if (pickupAddress == null && dropoffAddress == null && pool.size == 1 &&
            pickup != null && trip != null && pickup.line < trip.line && pool[0].first > trip.lineEnd
        ) {
            return Addresses(null, pool[0].second)
        }
        if (pickupAddress == null) pickupAddress = pool.removeFirstOrNull()?.second
        if (dropoffAddress == null) dropoffAddress = pool.removeFirstOrNull()?.second
        return Addresses(pickupAddress, dropoffAddress)
    }

    private companion object {
        const val MAX_ADDRESS_LINES = 3
        const val MARKER_LOOKBACK = 6
        const val MAX_DERIVED_PICKUP_KM = 30.0
        const val MAX_CATEGORY_CHARS = 24
        /** Selos que a Uber mostra ao lado do tipo da corrida. */
        val BADGE_WORDS = setOf("exclusivo", "exclusive", "novo", "nova")
        val PAYMENT_SUFFIX = Regex("""(?<=[\p{L}\d])[^\p{L}\d]+(?:pgto|pagamento|pago|dinheiro)\b.*$""")
        /** "4,89 • 891 corridas": quantas corridas o passageiro fez, não é rótulo da viagem. */
        val RIDE_COUNT = Regex("""\d\s*(?:corridas?|viagens|viagem)\b""")
        val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    }
}
