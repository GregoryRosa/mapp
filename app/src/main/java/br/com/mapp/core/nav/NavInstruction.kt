package br.com.mapp.core.nav

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Lado da próxima manobra da navegação (Waze ou Google Maps). [degrees] = quanto a rua nova gira em relação
 * ao rumo atual do carro (positivo = direita); null = não se sabe (rotatória, ou a seta é só desenho — caso
 * da leitura pela imagem, em que o OCR não lê a seta).
 */
enum class TurnSide(val arrow: String, val label: String, val degrees: Double?) {
    RIGHT("↱", "à direita", 90.0),
    LEFT("↰", "à esquerda", -90.0),
    SLIGHT_RIGHT("↗", "levemente à direita", 45.0),
    SLIGHT_LEFT("↖", "levemente à esquerda", -45.0),
    SHARP_RIGHT("↘", "acentuadamente à direita", 135.0),
    SHARP_LEFT("↙", "acentuadamente à esquerda", -135.0),
    U_TURN("↶", "retorno", 180.0),
    STRAIGHT("↑", "em frente", 0.0),
    ROUNDABOUT("⟳", "rotatória", null),
    UNKNOWN("➜", "", null),
}

/**
 * Próxima manobra lida na tela da navegação: a rua em que vai entrar ([street], como o app escreve — "R. Leme"),
 * a distância até a manobra em metros ([meters]; null = não lida) e o lado ([turn]).
 */
data class NavInstruction(val street: String, val meters: Int?, val turn: TurnSide) {

    /** "↱ R. Leme · 450 m" — o que vai embaixo da foto. */
    val label: String
        get() = listOfNotNull("${turn.arrow} $street", meters?.let(NavInstructions::formatMeters)).joinToString(" · ")

    /** Para o Registro: "450 m · R. Leme (à direita)". */
    fun describe(): String = listOfNotNull(
        meters?.let(NavInstructions::formatMeters),
        street + turn.label.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty(),
    ).joinToString(" · ")
}

/**
 * Um texto da tela da navegação. Pela árvore de Acessibilidade só o texto (na ordem de leitura); pela imagem
 * (OCR) também a altura da linha e a posição — o banner da próxima manobra é o texto maior da parte de cima.
 */
data class NavText(val text: String, val height: Int = 0, val top: Int = 0, val left: Int = 0)

/**
 * Lê a próxima manobra da tela do Waze ou do Google Maps (Kotlin puro, testes em `NextStreetTest`).
 *
 * Dois jeitos, nesta ordem:
 * 1. **Frase**: "Vire à direita na R. Leme", "Em 450 metros, vire à esquerda em direção a Av. Brasil" — a
 *    descrição que os apps dão para leitor de tela. Lado e rua vêm da frase; a distância, da própria frase ou
 *    do texto de distância ao lado.
 * 2. **Banner**: distância sozinha ("450 m") + nome da rua ("R. Leme"). Na árvore, a rua é a que vem logo
 *    depois da distância; na imagem, o nome de rua com a letra maior perto da distância (os nomes no mapa são
 *    pequenos). O lado fica [TurnSide.UNKNOWN] se nenhum texto diz "direita"/"esquerda".
 *
 * Linhas "Depois, …" (a manobra seguinte) e a barra de baixo (tempo, distância total, hora de chegada) ficam
 * fora. O nome da rua não decide o lado ("Rua Direita" não é virar à direita).
 */
object NavInstructions {

    /** Maior distância aceita até a manobra (o resto é "siga por 40 km", que não é curva). */
    const val MAX_METERS = 30_000

    private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")

    /** Tipos de via no começo do nome, já sem acento e em minúsculas. Com ponto = abreviação do Google Maps. */
    private val ROAD_WORDS = setOf(
        "rua", "r.", "avenida", "av.", "av", "alameda", "al.", "travessa", "tv.", "trav.", "estrada", "estr.",
        "est.", "rodovia", "rod.", "praca", "pca.", "pca", "pc.", "largo", "lgo.", "viaduto", "vd.", "ponte",
        "marginal", "via", "viela", "beco", "acesso", "rotatoria", "rotula", "ladeira", "lad.", "passagem",
        "servidao", "caminho", "tunel", "elevado", "complexo", "parque", "pq.", "rodoanel", "contorno",
        "anel", "boulevard", "esplanada", "corredor", "calcadao",
    )

    /** Rodovia pelo código ("SP-280", "BR 116"). */
    private val HIGHWAY = Regex(
        """^(br|sp|rj|mg|pr|sc|rs|ba|go|df|es|pe|ce|pa|ms|mt|ro|to|am|al|se|rn|pb|pi|ma|ap|rr|ac)[\s-]?\d{3}\b""",
    )

    private val DISTANCE = Regex(
        """(\d{1,3}(?:[.,]\d{1,3})?|\d{1,5})\s*(km|quil[oô]metros?|m|metros?)(?![\p{L}])""",
        RegexOption.IGNORE_CASE,
    )

    private val CLOCK = Regex("""\b\d{1,2}:\d{2}\b""")

    /** Verbos das frases de manobra (sem acento). */
    private val MANEUVER = Regex(
        """\b(vire|virar|siga|continue|pegue|entre|mantenha|faca|saia|use|dirija|turn|keep|take|head|bear|merge|exit)\b""",
    )

    /** O que vem antes do nome da rua nas frases (sem acento), da mais longa para a mais curta. */
    private val BEFORE_STREET = listOf(
        "em direcao a ", "em direcao ao ", "em direcao as ", "sentido ", "rumo a ", "rumo ao ",
        "para a ", "para o ", "para ", "pela ", "pelo ", "na ", "no ", "em ", "onto ", "on ", "toward ", "towards ",
    )

    /** "à direita", "em frente", "em 300 m" depois de "na"/"em" não são rua. */
    private val NOT_STREET_START = Regex("""^(a |as |ao )?(direita|esquerda|frente|seguida|\d)""")

    /** Fim do nome da rua dentro de uma frase. */
    private val STREET_END = Regex(
        """\s*(?:,|;|\s[•·]\s|\(|\s-\s|\.\s+(?:depois|em seguida|then)\b|\s+e\s+(?:depois|em seguida|siga|vire|continue)\b|\s+(?:em|por|daqui a|in)\s+\d).*$""",
        RegexOption.IGNORE_CASE,
    )

    private val NEXT_STEP = Regex("""^(depois|em seguida|then|a seguir)\b""")
    private val SPACES = Regex("""\s+""")
    private val MARKS = Regex("""\p{M}+""")
    private val NUMBER_ONLY = Regex("""\d{1,3}(?:[.,]\d{1,3})?""")
    private val UNIT_ONLY = Regex("""(km|m|metros?|quilometros?)""")
    private val THOUSANDS = Regex("""\d[.,]\d{3}""")
    private val IN_WORDS = Regex("""\b(em|in|daqui a)\b""")
    private val KEY_JUNK = Regex("""[^a-z0-9 ]""")

    private val U_TURN = Regex("""\b(retorno|meia volta|meia-volta|u-turn|u turn)\b""")
    private val ROUND = Regex("""\b(rotatoria|rotula|roundabout)\b""")
    private val RIGHT = Regex("""\b(direita|right)\b""")
    private val LEFT = Regex("""\b(esquerda|left)\b""")
    private val SLIGHT = Regex("""\b(levemente|ligeiramente|suavemente|slight|slightly|mantenha|mantenha-se|keep|saida|exit)\b""")
    private val SHARP = Regex("""\b(acentuadamente|fechada|sharp|sharply)\b""")
    private val AHEAD = Regex("""\b(em frente|siga reto|straight|continue|siga por|siga pela|siga pelo)\b""")

    /** Texto → manobra (null = nenhuma lida). [fromImage] = textos do OCR, com altura e posição. */
    fun parse(texts: List<NavText>, fromImage: Boolean = false): NavInstruction? {
        val items = merged(texts.map { it.copy(text = it.text.replace(SPACES, " ").trim()) }.filter { it.text.isNotEmpty() })
        if (items.isEmpty()) return null
        fromPhrase(items)?.let { return it }
        return if (fromImage) fromImageLayout(items) else fromTreeLayout(items)
    }

    /** Atalho para os textos da árvore de Acessibilidade. */
    fun parseTexts(texts: List<String>): NavInstruction? = parse(texts.map { NavText(it) })

    // ------------------------------------------------------------------ 1. frase

    private fun fromPhrase(items: List<NavText>): NavInstruction? {
        for ((i, item) in items.withIndex()) {
            val plain = plain(item.text)
            if (isNextStep(item.text) || !MANEUVER.containsMatchIn(plain)) continue
            val street = streetInPhrase(item.text) ?: continue
            val meters = distanceIn(item.text) ?: nearbyDistance(items, i)
            if (meters != null && meters > MAX_METERS) continue
            return NavInstruction(street, meters, turnOf(item.text, street))
        }
        return null
    }

    /** Nome da rua dentro da frase: a partir do tipo de via ("R. Leme") ou depois de "na"/"em direção a". */
    fun streetInPhrase(text: String): String? {
        val src = text.replace(SPACES, " ").trim()
        val plain = plain(src)
        if (plain.length != src.length) return streetAfterPreposition(src, plain)
        // Tipo de via em qualquer ponto da frase, depois do verbo.
        val words = plain.split(' ')
        var offset = 0
        for ((index, word) in words.withIndex()) {
            if (index > 0 && isRoadWord(word, words.getOrNull(index + 1))) {
                return cleanStreet(src.substring(offset)).takeIf { it.length >= MIN_STREET_CHARS }
            }
            offset += word.length + 1
        }
        return streetAfterPreposition(src, plain)
    }

    private fun streetAfterPreposition(src: String, plain: String): String? {
        val sameLength = plain.length == src.length
        for (prep in BEFORE_STREET) {
            val at = plain.indexOf(" $prep")
            if (at < 0) continue
            val start = at + 1 + prep.length
            val restPlain = plain.substring(start)
            if (restPlain.isEmpty() || NOT_STREET_START.containsMatchIn(restPlain)) continue
            val rest = if (sameLength) src.substring(start) else restPlain
            return cleanStreet(rest).takeIf { it.length >= MIN_STREET_CHARS }
        }
        return null
    }

    // ------------------------------------------------------------------ 2. banner

    /** Árvore: a rua logo depois da distância sozinha (ou logo antes dela). */
    private fun fromTreeLayout(items: List<NavText>): NavInstruction? {
        for ((i, item) in items.withIndex()) {
            val meters = standaloneDistance(item.text) ?: continue
            if (meters > MAX_METERS) continue
            val street = (i + 1..minOf(i + 3, items.lastIndex)).asSequence()
                .takeWhile { !isNextStep(items[it].text) }
                .firstOrNull { looksLikeStreet(items[it].text) }
                ?: (i - 1 downTo maxOf(0, i - 2)).firstOrNull { looksLikeStreet(items[it].text) }
                ?: continue
            val name = cleanStreet(items[street].text)
            return NavInstruction(name, meters, turnAround(items, minOf(i, street), maxOf(i, street), name))
        }
        return null
    }

    /**
     * Imagem: a distância com a letra maior e o nome de rua com a letra maior perto dela (até [NEAR_LINES]
     * alturas de linha acima ou abaixo). Sem distância lida, o nome de rua maior — se ele for bem maior que os
     * nomes do mapa.
     */
    private fun fromImageLayout(items: List<NavText>): NavInstruction? {
        val distances = items.mapNotNull { item -> standaloneDistance(item.text)?.takeIf { it <= MAX_METERS }?.let { item to it } }
        val streets = items.filter { looksLikeStreet(it.text) && !isNextStep(it.text) }
        if (streets.isEmpty()) return null
        val distance = distances.maxByOrNull { it.first.height }
        val street = if (distance != null) {
            val d = distance.first
            streets.filter { abs(it.top - d.top) <= NEAR_LINES * maxOf(d.height, it.height, 1) }.maxByOrNull { it.height }
                ?: return null
        } else {
            val sorted = streets.sortedByDescending { it.height }
            val first = sorted.first()
            val second = sorted.getOrNull(1)
            // Só confia num nome sozinho se ele for o banner (bem maior que os nomes do mapa).
            if (second != null && first.height < second.height * BANNER_RATIO) return null
            first
        }
        val name = cleanStreet(street.text)
        val around = items
            .filter { it !== street && !isNextStep(it.text) && abs(it.top - street.top) <= NEAR_LINES * maxOf(street.height, 1) }
            .joinToString(" ") { it.text }
        return NavInstruction(name, distance?.second, turnOf(around))
    }

    /** Lado pelos textos de [from] a [to] e os vizinhos (a seta pode ser um texto à parte: "Vire à direita"). */
    private fun turnAround(items: List<NavText>, from: Int, to: Int, street: String): TurnSide {
        val window = (maxOf(0, from - 3)..minOf(items.lastIndex, to + 1))
            .map { items[it].text }
            .filter { !isNextStep(it) }
        return turnOf(window.joinToString(" "), street)
    }

    private const val NEAR_LINES = 4

    /** Nome de rua sem distância: precisa ser ao menos isto maior que o 2º maior (banner × nome no mapa). */
    private const val BANNER_RATIO = 1.5

    // ------------------------------------------------------------------ peças

    /** Lado da manobra pelo texto (sem acento). O nome da rua [street] sai antes ("Rua Direita" não é direita). */
    fun turnOf(text: String, street: String? = null): TurnSide {
        var t = plain(text)
        street?.let { s -> plain(s).takeIf { it.isNotEmpty() }?.let { t = t.replace(it, " ") } }
        return when {
            U_TURN.containsMatchIn(t) -> TurnSide.U_TURN
            ROUND.containsMatchIn(t) -> TurnSide.ROUNDABOUT
            RIGHT.containsMatchIn(t) -> when {
                SHARP.containsMatchIn(t) -> TurnSide.SHARP_RIGHT
                SLIGHT.containsMatchIn(t) -> TurnSide.SLIGHT_RIGHT
                else -> TurnSide.RIGHT
            }
            LEFT.containsMatchIn(t) -> when {
                SHARP.containsMatchIn(t) -> TurnSide.SHARP_LEFT
                SLIGHT.containsMatchIn(t) -> TurnSide.SLIGHT_LEFT
                else -> TurnSide.LEFT
            }
            AHEAD.containsMatchIn(t) -> TurnSide.STRAIGHT
            else -> TurnSide.UNKNOWN
        }
    }

    /** Distância em metros em qualquer ponto do texto ("em 450 metros", "1,2 km"); ignora textos com hora. */
    fun distanceIn(text: String): Int? {
        if (CLOCK.containsMatchIn(text)) return null
        val m = DISTANCE.find(text) ?: return null
        return toMeters(m.groupValues[1], m.groupValues[2])
    }

    /**
     * O texto é só uma distância ("450 m", "1,2 km", "Em 300 metros")? Devolve os metros; null se tem mais
     * coisa (tempo, hora, nome).
     */
    fun standaloneDistance(text: String): Int? {
        if (CLOCK.containsMatchIn(text)) return null
        val m = DISTANCE.find(text) ?: return null
        val rest = plain(text.removeRange(m.range)).replace(IN_WORDS, "").filter { it.isLetterOrDigit() }
        if (rest.isNotEmpty()) return null
        return toMeters(m.groupValues[1], m.groupValues[2])
    }

    /** Parece nome de via: começa com o tipo de via ou é código de rodovia; curto, sem hora nem distância. */
    fun looksLikeStreet(text: String): Boolean {
        val t = text.replace(SPACES, " ").trim()
        if (t.length < MIN_STREET_CHARS || t.length > MAX_STREET_CHARS || CLOCK.containsMatchIn(t) || DISTANCE.containsMatchIn(t)) {
            return false
        }
        val plain = plain(t)
        if (HIGHWAY.containsMatchIn(plain)) return true
        val words = plain.split(' ').filter { it.isNotEmpty() }
        if (words.size < 2 || words.size > MAX_STREET_WORDS) return false
        return isRoadWord(words[0], words[1])
    }

    /** "450 m" ou "1,2 km". */
    fun formatMeters(meters: Int): String = when {
        meters < 1_000 -> "$meters m"
        else -> String.format(PT_BR, "%.1f km", meters / 1_000.0).replace(",0 km", " km")
    }

    /** Mesma rua escrita de jeitos diferentes ("R. Leme", "R Leme", "r. leme") dá a mesma chave. */
    fun streetKey(street: String): String = plain(street).replace(KEY_JUNK, "").replace(SPACES, " ").trim()

    private const val MIN_STREET_CHARS = 4
    private const val MAX_STREET_CHARS = 60
    private const val MAX_STREET_WORDS = 9

    private fun isNextStep(text: String): Boolean = NEXT_STEP.containsMatchIn(plain(text))

    private fun isRoadWord(word: String, next: String?): Boolean =
        word in ROAD_WORDS && !next.isNullOrEmpty() && next.first().isLetterOrDigit()

    /** Corta o que vem depois do nome numa frase e o ponto final. */
    private fun cleanStreet(raw: String): String {
        val cut = raw.replace(STREET_END, "").trim().trimEnd('.', ',', ';', ':').trim()
        return cut.ifEmpty { raw.trim() }
    }

    /** Distância nos 2 textos antes ou depois (a frase e o "450 m" vêm em nós separados). */
    private fun nearbyDistance(items: List<NavText>, at: Int): Int? =
        (maxOf(0, at - 2)..minOf(items.lastIndex, at + 2))
            .filter { it != at }
            .firstNotNullOfOrNull { standaloneDistance(items[it].text) }

    /** Número e unidade em textos vizinhos ("450", "m" — o OCR e a árvore às vezes separam): junta. */
    private fun merged(items: List<NavText>): List<NavText> {
        val out = ArrayList<NavText>(items.size)
        var i = 0
        while (i < items.size) {
            val item = items[i]
            val next = items.getOrNull(i + 1)
            if (next != null && NUMBER_ONLY.matches(item.text) && UNIT_ONLY.matches(plain(next.text))) {
                out += item.copy(text = "${item.text} ${next.text}")
                i += 2
                continue
            }
            out += item
            i++
        }
        return out
    }

    private fun toMeters(number: String, unit: String): Int? {
        val u = plain(unit)
        val km = u == "km" || u.startsWith("quilometro")
        val clean = if (!km && THOUSANDS.matches(number.takeLast(5))) {
            // "1.200 m": separador de milhar.
            number.replace(".", "").replace(",", "")
        } else {
            number.replace(',', '.')
        }
        val value = clean.toDoubleOrNull() ?: return null
        return if (km) (value * 1_000).toInt() else value.toInt()
    }

    /** Minúsculas, sem acento, espaços simples. */
    fun plain(text: String): String =
        Normalizer.normalize(text.lowercase(PT_BR), Normalizer.Form.NFD)
            .replace(MARKS, "")
            .replace(SPACES, " ")
            .trim()
}
