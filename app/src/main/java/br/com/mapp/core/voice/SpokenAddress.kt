package br.com.mapp.core.voice

/**
 * Endereço lido no Card → o que a voz fala dele: só o **bairro** ("Vila Ipiranga") ou só a **rua** (ou o
 * nome do lugar), sem número, cidade repetida, UF e CEP. O bairro sai do próprio texto da oferta — nada é
 * consultado, para a voz não esperar.
 */
object SpokenAddress {
    private val SEPARATOR = Regex("""\s*,\s*|\s+[-–]\s+""")
    private val IN_PARENTHESES = Regex("""\s*\([^)]*\)""")

    /** Número, "s/n", CEP, país, UF e complemento: nunca são bairro. */
    private val NOT_AREA = Regex(
        """^(?:(?:n[º°.]?\s*)?\d+\s*[a-z]?|s/?n[º°.]?|\d{5}-?\d{3}|brasil|brazil|km\s*\d+.*|""" +
            """(?:apto?|apartamento|bloco|bl|loja|sala|casa|torre|lote|quadra|qd|lt)\b.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val STATE = Regex("""^[A-Z]{2}$""")
    private val STREET = Regex(
        """^(?:(?:r|av|al|tv|trav|estr|rod|pç|pc|pça|lgo)\.|(?:rua|avenida|av|alameda|travessa|estrada|rodovia|""" +
            """praça|largo|beco|viela|servidão|acesso)(?=\s)|[a-z]{2}-\d{2,3}\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** Abreviações que a voz leria pela metade ("Av." vira "Avenida"). */
    private val WORDS = mapOf(
        "r." to "Rua", "av." to "Avenida", "av" to "Avenida", "al." to "Alameda", "tv." to "Travessa", "trav." to "Travessa",
        "estr." to "Estrada", "rod." to "Rodovia", "pç." to "Praça", "pc." to "Praça", "pça." to "Praça", "lgo." to "Largo",
        "jd." to "Jardim", "vl." to "Vila", "pq." to "Parque", "prq." to "Parque", "cj." to "Conjunto", "res." to "Residencial",
        "dr." to "Doutor", "dra." to "Doutora", "prof." to "Professor", "profa." to "Professora", "sen." to "Senador",
        "dep." to "Deputado", "ver." to "Vereador", "pres." to "Presidente", "gov." to "Governador", "gen." to "General",
        "cel." to "Coronel", "cap." to "Capitão", "mal." to "Marechal", "eng." to "Engenheiro", "bpo." to "Bispo",
        "pe." to "Padre", "sta." to "Santa", "sto." to "Santo", "des." to "Desembargador",
    )

    /** Bairro (ou a cidade, quando o endereço só tem a rua e a cidade); null = o texto não mostra. */
    fun area(address: String?): String? {
        val parts = parts(address)
        // Depois da rua; sem rua no texto ("Estação X, São João, Porto Alegre"), depois do nome do lugar.
        val from = parts.indexOfLast { STREET.containsMatchIn(it) }.coerceAtLeast(0) + 1
        return parts.drop(from).firstOrNull { !NOT_AREA.matches(it) && !STATE.matches(it) }?.let(::readable)
    }

    /** Rua sem o número, ou o nome do lugar ("Estação Salgado Filho") quando o endereço começa por ele. */
    fun street(address: String?): String? = parts(address).firstOrNull()?.let(::readable)

    private fun parts(address: String?): List<String> = address.orEmpty()
        .replace(IN_PARENTHESES, "")
        .replace("…", "").replace("...", "")
        .split(SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }

    private fun readable(text: String): String =
        text.split(' ').filter { it.isNotEmpty() }.joinToString(" ") { WORDS[it.lowercase()] ?: it }
}
