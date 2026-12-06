package br.com.mapp.core.receipt

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Linha que o OCR achou na **foto da nota** (Financeiro → Lançar → Gasto → 📷 Foto da nota), nas
 * coordenadas da imagem. [angle] = inclinação da linha em graus (positivo = desce para a direita), vinda
 * dos cantos da linha no ML Kit: com a foto torta, o rótulo "Valor total" e o valor da outra coluna não
 * ficam na mesma altura da caixa.
 */
data class ReceiptLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val angle: Float = 0f,
)

/** Categoria de gasto sugerida pela nota ([label] = o nome do chip em Lançar). */
enum class ReceiptCategory(val label: String) {
    FUEL("Combustível"),
    MAINTENANCE("Manutenção"),
    FOOD("Alimentação"),
    WASH("Lavagem"),
}

/** De onde saiu o total: linha com rótulo ("Valor a pagar", "Total"…) ou, sem rótulo, o maior valor da nota. */
enum class TotalSource { LABELED, LARGEST }

/** O que a foto da nota deu. Campo não lido = null. */
data class Receipt(
    val total: Double? = null,
    val totalSource: TotalSource? = null,
    /** Nome da loja (1ª linha do cabeçalho, sem LTDA/ME…). */
    val store: String? = null,
    /** Produtos da nota, na ordem (máx. [ReceiptReader.MAX_ITEMS]). */
    val items: List<String> = emptyList(),
    /** Combustível abastecido ("Gasolina Comum", "Etanol", "Diesel S10"). */
    val fuel: String? = null,
    val liters: Double? = null,
    val category: ReceiptCategory? = null,
    /** Data e hora de emissão. */
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    /** A foto tinha algum texto (sem texto: foto escura, tremida ou sem nota). */
    val hasText: Boolean = false,
) {
    /** Texto da Observação: "Gasolina Comum 10,52 L · Auto Posto Primavera". */
    val description: String? get() = ReceiptReader.describe(this)
}

/**
 * Lê a **nota fiscal fotografada** (NFC-e, cupom do SAT, comprovante da maquininha, nota de oficina…) a
 * partir das linhas do OCR: valor total, loja, produtos, combustível e litros, categoria do gasto e data.
 * Kotlin puro, sem Android: a foto é lida no aparelho (ML Kit) em `finance/ReceiptScanner`.
 */
object ReceiptReader {

    const val MAX_ITEMS = 10
    const val MAX_DESCRIPTION = 80
    private const val MAX_STORE = 40
    private const val MAX_ITEM = 28
    /** Mesma linha da nota: centros a menos de metade da altura da letra. */
    private const val SAME_ROW = 0.5
    /** Inclinação considerada (foto mais torta que isso já não dá leitura boa). */
    private const val MAX_TILT = 25.0
    /** Linhas curtas ("R$") dão ângulo ruim: só as de 4+ letras entram na mediana. */
    private const val MIN_ANGLE_CHARS = 4
    private const val MAX_VALUE = 100_000.0
    /** Data da nota que vale para o lançamento: até 62 dias atrás e nunca no futuro (com 10 min de folga). */
    const val MAX_AGE_DAYS = 62L
    private const val FUTURE_TOLERANCE_MS = 10 * 60_000L

    // ------------------------------------------------------------------ dinheiro e datas

    /** "61,98", "1.234,56", "R$52,80", "52.80". Fora: litros "10,523", CNPJ, CPF, datas, "3,50%". */
    private val MONEY = Regex("""(?<![\d.,/])(\d{1,3}(?:\.\d{3})+,\d{2}|\d{1,6}[.,]\d{2})(?![.,]?\d)(?!\s*%)""")
    private val DATE =
        Regex("""\b(\d{2})[/.-](\d{2})[/.-](\d{4}|\d{2})\b(?:\D{0,4}?(\d{2}):(\d{2})(?::(\d{2}))?)?""")

    /** Valores em dinheiro da linha, na ordem. */
    fun money(text: String): List<Double> =
        MONEY.findAll(text).mapNotNull { parseMoney(it.groupValues[1]) }.filter { it in 0.0..MAX_VALUE }.toList()

    private fun parseMoney(s: String): Double? =
        if (',' in s) s.replace(".", "").replace(',', '.').toDoubleOrNull() else s.toDoubleOrNull()

    // ------------------------------------------------------------------ linhas da foto

    /**
     * Junta os pedaços do OCR em linhas da nota (rótulo à esquerda + valor à direita), corrigindo a
     * inclinação da foto pela mediana do ângulo das linhas. Devolve o texto de cada linha, de cima para baixo.
     */
    fun rows(lines: List<ReceiptLine>): List<String> {
        val usable = lines.filter { it.text.isNotBlank() && it.bottom > it.top && it.right > it.left }
        if (usable.isEmpty()) return emptyList()
        val angles = usable.filter { it.text.trim().length >= MIN_ANGLE_CHARS }.map { it.angle.toDouble() }.sorted()
        val angle = (if (angles.isEmpty()) 0.0 else angles[angles.size / 2]).coerceIn(-MAX_TILT, MAX_TILT)
        val rad = Math.toRadians(angle)
        val c = cos(rad)
        val s = sin(rad)

        class P(val text: String, val x: Double, val y: Double, val h: Double)

        val points = usable.map {
            val cx = (it.left + it.right) / 2.0
            val cy = (it.top + it.bottom) / 2.0
            val w = (it.right - it.left).toDouble()
            val box = (it.bottom - it.top).toDouble()
            // A caixa de uma linha torta é mais alta que a letra: tira a parte que vem da inclinação.
            val h = ((box - w * abs(s)) / c).coerceAtLeast(box * 0.3)
            P(it.text.trim(), cx * c + cy * s, -cx * s + cy * c, h)
        }.sortedBy { it.y }

        val rows = ArrayList<MutableList<P>>()
        var rowY = 0.0
        var rowH = 0.0
        for (p in points) {
            val last = rows.lastOrNull()
            if (last != null && abs(p.y - rowY) <= SAME_ROW * maxOf(p.h, rowH)) {
                last += p
                rowY = last.sumOf { it.y } / last.size
                rowH = last.sumOf { it.h } / last.size
            } else {
                rows += mutableListOf(p)
                rowY = p.y
                rowH = p.h
            }
        }
        return rows.map { r -> r.sortedBy { it.x }.joinToString(" ") { it.text } }
    }

    /** Lê a nota a partir das linhas do OCR. */
    fun read(lines: List<ReceiptLine>): Receipt = readRows(rows(lines))

    /** Lê a nota a partir do texto de cada linha, de cima para baixo. */
    fun readRows(rows: List<String>): Receipt {
        val text = rows.map { it.trim().replace(SPACES, " ") }.filter { it.isNotEmpty() }
        if (text.isEmpty()) return Receipt()
        val norm = text.map(::normalize)
        val (total, source) = findTotal(text, norm)
        val store = findStore(text, norm)
        val (fuel, liters) = findFuel(text, norm)
        val items = findItems(text, norm)
        val (date, time) = findDate(text, norm)
        return Receipt(
            total = total,
            totalSource = source,
            store = store,
            items = items,
            fuel = fuel,
            liters = liters,
            category = guessCategory(norm, store, items, fuel != null),
            date = date,
            time = time,
            hasText = true,
        )
    }

    // ------------------------------------------------------------------ total

    /**
     * Rótulos do total, do mais forte ao mais fraco. **O primeiro que casa decide** a força da linha:
     * "Total bruto de itens" é o 5, não o "total" genérico.
     */
    private val LABELS: List<Pair<Regex, Int>> = listOf(
        Regex("""\bvalor a pagar\b""") to 10,
        Regex("""\btotal a pagar\b""") to 10,
        Regex("""\bvalor total da nota\b""") to 10,
        Regex("""\btotal geral\b""") to 9,
        Regex("""\b(?:total (?:bruto|dos? (?:produtos|itens|servicos)|de itens)|sub ?total)\b""") to 5,
        Regex("""\bvalor total\b""") to 9,
        Regex("""\btotal\b""") to 7,
        Regex("""\bvalor pago\b""") to 6,
        Regex("""\bvalor\b""") to 4,
        Regex("""\b(?:credito|debito|pix|cartao)\b""") to 3,
    )

    /** Linha que tem valor mas não é o total da compra. */
    private val NOT_TOTAL = Regex(
        """\b(?:troco|descontos?|acrescimos?|tribut\w*|impostos?|aprox\w*|ibpt|unit\w*|economi\w*|icms|pis|""" +
            """cofins|base|saldo|limite|juros|cashback|pontos?|fonte|federal|estadual|municipal|recebido)\b|12\.?741""",
    )

    private class Candidate(val value: Double, val score: Int, val row: Int)

    private fun findTotal(text: List<String>, norm: List<String>): Pair<Double?, TotalSource?> {
        val candidates = ArrayList<Candidate>()
        for (i in text.indices) {
            val label = labelText(norm[i])
            if (NOT_TOTAL.containsMatchIn(label)) continue
            val (regex, score) = LABELS.firstOrNull { it.first.containsMatchIn(label) } ?: continue
            val start = regex.find(label)?.range?.first ?: 0
            // Valor depois do rótulo, na mesma linha; senão, numa das 2 linhas seguintes só com o valor.
            val value = money(text[i].substring(start.coerceAtMost(text[i].length))).lastOrNull()
                ?: (i + 1..minOf(i + 2, text.lastIndex)).firstNotNullOfOrNull { j ->
                    money(text[j]).lastOrNull()?.takeIf { letters(text[j]) <= 3 }
                }
                ?: continue
            if (value > 0) candidates += Candidate(value, score, i)
        }
        candidates.maxWithOrNull(compareBy<Candidate> { it.score }.thenBy { it.row })?.let {
            return it.value to TotalSource.LABELED
        }
        // Sem rótulo: o maior valor da nota (fora troco, tributos, descontos), avisando que é palpite.
        val largest = text.indices
            .filterNot { NOT_TOTAL.containsMatchIn(labelText(norm[it])) }
            .flatMap { money(text[it]) }
            .filter { it > 0 }
            .maxOrNull()
            ?: return null to null
        return largest to TotalSource.LARGEST
    }

    /** OCR troca "l" por "1" e "o" por "0" nas palavras ("TOTA1", "T0TAL"): só para achar o rótulo. */
    private fun labelText(norm: String): String = norm.replace(OCR_L, "l").replace(OCR_O, "o")

    private val OCR_L = Regex("""(?<=[a-z])[1|](?![\d,.])""")
    private val OCR_O = Regex("""(?<=[a-z])0(?=[a-z])""")

    // ------------------------------------------------------------------ loja

    private val STORE_SKIP = Regex(
        """\b(?:documento|auxiliar|nota|fiscal|nfc|nfce|nf|danfe|cupom|consumidor|extrato|sat|comprovante|via|""" +
            """cliente|estabelecimento|cnpj|cpf|ie|im|inscri\w*|cep|fone|tel|telefone|endereco|www|http|emissao|""" +
            """serie|protocolo|chave|pagina|data|hora|bem vindo|obrigado)\b""",
    )
    private val ADDRESS = Regex(
        """^(?:(?:r|av|al|tv|rod|estr|pc)\.\s?|(?:rua|avenida|alameda|travessa|rodovia|estrada|praca|largo|quadra|qd|setor|bairro)\b)""",
    )
    private val CNPJ_PART = Regex("""(?i)\bcnpj\b\s*[:.]?\s*[\d./\-\s]{14,20}""")
    private val COMPANY_SUFFIX = Regex("""(?i)[\s,.\-]+(?:ltda|me|epp|eireli|mei|s/?a|s\.a)\.?\s*$""")
    private val SMALL_WORDS = setOf("de", "da", "do", "das", "dos", "e")

    private fun findStore(text: List<String>, norm: List<String>): String? {
        val cnpj = norm.indexOfFirst { "cnpj" in it }
        val until = if (cnpj in 0..7) cnpj else minOf(text.lastIndex, 7)
        for (i in 0..until) {
            val raw = text[i].replace(CNPJ_PART, " ").trim()
            val n = normalize(raw)
            if (letters(raw) < 4 || letterRatio(raw) < 0.6) continue
            if (STORE_SKIP.containsMatchIn(n) || ADDRESS.containsMatchIn(n)) continue
            var name = raw
            while (COMPANY_SUFFIX.containsMatchIn(name)) name = name.replace(COMPANY_SUFFIX, "")
            name = name.trim(' ', '-', ',', '.', '*', ':')
            if (letters(name) < 3) continue
            return shorten(titleCase(name), MAX_STORE)
        }
        return null
    }

    // ------------------------------------------------------------------ combustível

    private val FUEL = Regex("""\b(gasolina|etanol|alcool|diesel|gnv)\b""")
    /** Diesel S10 / S500. */
    private val DIESEL_GRADE = Regex("""s\d{2,3}""")
    private val FUEL_NAMES = mapOf(
        "gasolina" to "Gasolina", "etanol" to "Etanol", "alcool" to "Álcool", "diesel" to "Diesel", "gnv" to "GNV",
    )
    private val LITERS = listOf(
        Regex("""(?<![\d.,])(\d{1,3}[.,]\d{1,3})\s*(?:l|lt|lts|litros?)\b"""),
        Regex("""\blitros?\s*:?\s*(\d{1,3}[.,]\d{1,3})"""),
        Regex("""(?<![\d.,])(\d{1,3}[.,]\d{3})\s*[x*]"""),
    )

    private fun findFuel(text: List<String>, norm: List<String>): Pair<String?, Double?> {
        for (i in norm.indices) {
            val n = norm[i]
            if (NOT_TOTAL.containsMatchIn(n)) continue
            val match = FUEL.find(n) ?: continue
            val name = buildString {
                append(FUEL_NAMES[match.groupValues[1]] ?: match.groupValues[1])
                var added = 0
                for (t in n.substring(match.range.last + 1).trim().split(' ')) {
                    if (added == 2) break
                    when {
                        DIESEL_GRADE.matches(t) -> { append(' ').append(t.uppercase()); added++ }
                        t.any(Char::isDigit) || t in UNITS -> break
                        t.length < 3 || t.any { !it.isLetter() } -> continue
                        else -> { append(' ').append(t.replaceFirstChar(Char::uppercase)); added++ }
                    }
                }
            }
            val liters = (i..minOf(i + 1, norm.lastIndex)).firstNotNullOfOrNull { j -> litersIn(norm[j]) }
            return name to liters
        }
        return null to null
    }

    private fun litersIn(n: String): Double? = LITERS.firstNotNullOfOrNull { r ->
        r.find(n)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it in 0.5..200.0 }
    }

    // ------------------------------------------------------------------ produtos

    /** Cabeçalho das colunas de produtos: a descrição e mais uma coluna (qtd, un, valor, código…). */
    private val ITEM_HEADER = Regex("""\b(?:descricao|descr|desc|produtos?)\b""")
    private val ITEM_COLUMNS = Regex("""\b(?:qtde?|qtd|quant\w*|un|und|vl|valor|cod|codigo|item|preco)\b""")
    /** Nº do item + código + descrição, quando a nota não tem cabeçalho de colunas. */
    private val ITEM_ROW = Regex("""^#?\d{1,3}\s+\d{3,14}\s+\D""")
    private val UNITS = setOf("un", "und", "unid", "kg", "g", "l", "lt", "lts", "ml", "pc", "pct", "cx", "x", "*", "m")

    private fun findItems(text: List<String>, norm: List<String>): List<String> {
        val header = norm.indexOfFirst { ITEM_HEADER.containsMatchIn(it) && ITEM_COLUMNS.containsMatchIn(it) }
        val rows: List<Int> = if (header >= 0) {
            val end = (header + 1..norm.lastIndex).firstOrNull { isTotalRow(norm[it]) } ?: (norm.lastIndex + 1)
            (header + 1 until end).filter { money(text[it]).isNotEmpty() || text[it].first().isDigit() }
        } else {
            norm.indices.filter { ITEM_ROW.containsMatchIn(norm[it]) }
        }
        return rows.mapNotNull { itemName(text[it]) }.distinct().take(MAX_ITEMS)
    }

    private fun isTotalRow(n: String): Boolean {
        val label = labelText(n)
        return LABELS.take(7).any { it.first.containsMatchIn(label) }
    }

    /** "001 7891000 CAFE EXPRESSO 1 UN 6,50 6,50" → "Cafe Expresso". */
    private fun itemName(row: String): String? {
        val tokens = row.replace('|', ' ').trim().split(' ').filter { it.isNotEmpty() }.toMutableList()
        while (tokens.isNotEmpty() && tokens.first().trimStart('#').all(Char::isDigit)) tokens.removeAt(0)
        val name = ArrayList<String>()
        for (t in tokens) {
            if (t.any(Char::isDigit) || normalize(t) in UNITS) break
            name += t
        }
        val joined = name.joinToString(" ").trim(' ', '-', '.', ',', '*')
        if (letters(joined) < 3) return null
        if (STORE_SKIP.containsMatchIn(normalize(joined))) return null
        return shorten(titleCase(joined), MAX_ITEM)
    }

    // ------------------------------------------------------------------ categoria

    private val WASH = Regex("""\b(?:lava[ -]?(?:jato|rapido|car)|lavagem|lavacar|estetica automotiva|higieniza\w*|polimento)""")
    private val MAINTENANCE = Regex(
        """\b(?:oficina|mecanic\w*|auto ?pecas|autopecas|auto ?center|pneu\w*|borracharia|oleo(?! de (?:soja|girassol|milho|canola|coco))|""" +
            """lubrifica\w*|filtros?\b|alinhamento|balanceamento|pastilha\w*|freios?\b|amortecedor\w*|revisao|""" +
            """auto ?eletrica|funilaria|embreagem|correia|arrefecimento|radiador)""",
    )
    private val FOOD = Regex(
        """\b(?:restaurante|lanchonete|lanche\w*|lancheria|padaria|panificadora|pizzaria|pizza|pastelaria|pastel|""" +
            """cafe|cafeteria|refeic\w*|sanduiche|salgad\w*|refrigerante|refri|agua|suco|burger|hamburg\w*|""" +
            """churrascaria|acai|sorvet\w*|doceria|marmit\w*|self ?service|buffet|food|bar|mercado|supermercado|""" +
            """mercearia|atacad\w*|conveniencia|bomboniere|cerveja|coca|guarana|chocolate|biscoito|bolacha|pao)\b""",
    )
    private val FUEL_STORE = Regex("""\b(?:posto|combustive\w*|petro\w*|auto posto)\b""")

    private fun guessCategory(norm: List<String>, store: String?, items: List<String>, fuel: Boolean): ReceiptCategory? {
        if (fuel) return ReceiptCategory.FUEL
        val main = normalize((listOfNotNull(store) + items).joinToString(" "))
        when {
            WASH.containsMatchIn(main) -> return ReceiptCategory.WASH
            MAINTENANCE.containsMatchIn(main) -> return ReceiptCategory.MAINTENANCE
            FOOD.containsMatchIn(main) -> return ReceiptCategory.FOOD
            FUEL_STORE.containsMatchIn(main) -> return ReceiptCategory.FUEL
        }
        val all = norm.joinToString(" ")
        return when {
            WASH.containsMatchIn(all) -> ReceiptCategory.WASH
            MAINTENANCE.containsMatchIn(all) -> ReceiptCategory.MAINTENANCE
            else -> null
        }
    }

    // ------------------------------------------------------------------ data

    private fun findDate(text: List<String>, norm: List<String>): Pair<LocalDate?, LocalTime?> {
        val order = norm.indices.sortedBy { if ("emissao" in norm[it] || "data" in norm[it]) 0 else 1 }
        for (i in order) {
            for (m in DATE.findAll(text[i])) {
                val g = m.groupValues
                val year = g[3].toInt().let { if (g[3].length == 2) 2000 + it else it }
                val date = try {
                    LocalDate.of(year, g[2].toInt(), g[1].toInt())
                } catch (e: Exception) {
                    continue
                }
                val time = if (g[4].isNotEmpty()) {
                    try {
                        LocalTime.of(g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())
                    } catch (e: Exception) {
                        null
                    }
                } else {
                    null
                }
                return date to time
            }
        }
        return null to null
    }

    /**
     * Horário para lançar o gasto na data da nota, ou null (usa o de agora): nota sem data, mais de
     * [MAX_AGE_DAYS] dias atrás ou no futuro (data mal lida), ou de hoje sem hora.
     */
    fun whenOf(receipt: Receipt, now: Long, zone: ZoneId): Long? {
        val date = receipt.date ?: return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (receipt.time == null && date == today) return null
        val at = LocalDateTime.of(date, receipt.time ?: LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
        if (at > now + FUTURE_TOLERANCE_MS) return null
        if (date.isBefore(today.minusDays(MAX_AGE_DAYS))) return null
        return at
    }

    // ------------------------------------------------------------------ descrição

    /** "Gasolina Comum 10,52 L · Auto Posto Primavera", "Cafe Expresso +2 itens · Padaria Pão Dourado". */
    fun describe(r: Receipt): String? {
        val what = when {
            r.fuel != null -> r.fuel + (r.liters?.let { " " + litersText(it) } ?: "")
            r.items.isNotEmpty() -> r.items.first() + when (val more = r.items.size - 1) {
                0 -> ""
                1 -> " +1 item"
                else -> " +$more itens"
            }
            else -> null
        }
        val store = r.store?.takeIf { s -> what == null || !normalize(what).contains(normalize(s)) }
        val parts = listOfNotNull(what, store)
        if (parts.isEmpty()) return null
        return shorten(parts.joinToString(" · "), MAX_DESCRIPTION)
    }

    /** 10.523 → "10,52 L". */
    fun litersText(liters: Double): String = String.format(Locale.ROOT, "%.2f", liters).replace('.', ',') + " L"

    // ------------------------------------------------------------------ texto

    private val SPACES = Regex("""\s+""")
    private val MARKS = Regex("""\p{Mn}+""")

    /** Minúsculas, sem acento e com um espaço só. */
    fun normalize(s: String): String =
        MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase(Locale.ROOT).replace(SPACES, " ").trim()

    private fun letters(s: String): Int = s.count { it.isLetter() }

    private fun letterRatio(s: String): Double {
        val chars = s.count { !it.isWhitespace() }
        return if (chars == 0) 0.0 else letters(s).toDouble() / chars
    }

    private fun titleCase(s: String): String =
        s.lowercase(Locale.ROOT).split(' ').filter { it.isNotEmpty() }.mapIndexed { i, w ->
            if (i > 0 && w in SMALL_WORDS) w else w.replaceFirstChar { it.titlecase(Locale.ROOT) }
        }.joinToString(" ")

    /** Corta em [max] caracteres sem quebrar palavra. */
    private fun shorten(s: String, max: Int): String {
        if (s.length <= max) return s
        val cut = s.take(max)
        val space = cut.lastIndexOf(' ')
        return (if (space > max / 2) cut.substring(0, space) else cut).trimEnd(' ', '·', ',', '-')
    }
}
