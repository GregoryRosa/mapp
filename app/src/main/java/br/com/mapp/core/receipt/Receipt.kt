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

/**
 * De onde saiu o total: linha com rótulo ("Valor a pagar", "Total"…), sem rótulo o maior valor da foto, o valor
 * do QR Code (nota em contingência) ou a nota inteira da SEFAZ (valores exatos).
 */
enum class TotalSource { LABELED, LARGEST, QR_CODE, SEFAZ }

/**
 * Produto da nota. [gross] = total da linha (quantidade × unitário), [discount] = desconto do próprio item
 * (linha "DESCONTO … R$ -0,40" logo abaixo dele) e [paid] = o que ele custou de verdade: total da linha −
 * desconto do item − a parte dele no desconto da nota inteira (se houver). null = preço não lido.
 */
data class ReceiptItem(
    val name: String,
    /** Unidades compradas (só com 2 ou mais e unidade de contagem: UN, PC, CX…). */
    val quantity: Int? = null,
    val gross: Double? = null,
    val discount: Double = 0.0,
    val paid: Double? = null,
)

/** O que a foto da nota deu. Campo não lido = null. */
data class Receipt(
    val total: Double? = null,
    val totalSource: TotalSource? = null,
    /** Nome da loja (1ª linha do cabeçalho, sem LTDA/ME…). */
    val store: String? = null,
    /** Produtos da nota, na ordem (máx. [ReceiptReader.MAX_ITEMS]). */
    val items: List<ReceiptItem> = emptyList(),
    /** Combustível abastecido ("Gasolina Comum", "Etanol", "Diesel S10"). */
    val fuel: String? = null,
    val liters: Double? = null,
    val category: ReceiptCategory? = null,
    /** Data e hora de emissão. */
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    /** A foto tinha algum texto (sem texto: foto escura, tremida ou sem nota). */
    val hasText: Boolean = false,
    /** Desconto da nota inteira ("Desconto sobre subtotal") dividido entre os produtos pelo valor de cada um. */
    val spreadDiscount: Double = 0.0,
) {
    /** Soma do que cada produto custou; null sem produtos ou com algum preço não lido. */
    val itemsSum: Double?
        get() = if (items.isNotEmpty() && items.all { it.paid != null }) ReceiptReader.round2(items.sumOf { it.paid!! }) else null

    /** A soma dos produtos bate com o total da nota (os preços foram lidos certo). */
    val itemsMatch: Boolean
        get() {
            val sum = itemsSum ?: return false
            val t = total ?: return false
            return abs(sum - t) < 0.015
        }

    /** Texto da Observação: a loja e, em cada linha, um produto com o preço pago. */
    val description: String? get() = ReceiptReader.describe(this)
}

/**
 * Lê a **nota fiscal fotografada** (NFC-e, cupom do SAT, comprovante da maquininha, nota de oficina…) a
 * partir das linhas do OCR: valor total, loja, produtos, combustível e litros, categoria do gasto e data.
 * Kotlin puro, sem Android: a foto é lida no aparelho (ML Kit) em `finance/ReceiptScanner`.
 */
object ReceiptReader {

    const val MAX_ITEMS = 40
    const val MAX_DESCRIPTION = 1500
    private const val MAX_STORE = 40
    private const val MAX_ITEM = 40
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
    fun read(lines: List<ReceiptLine>, knownTotal: Double? = null): Receipt = readRows(rows(lines), knownTotal)

    /**
     * Lê a nota a partir do texto de cada linha, de cima para baixo. [knownTotal] = valor que veio do QR Code
     * (nota em contingência): vale mais que o lido na foto e os produtos fecham com ele.
     */
    fun readRows(rows: List<String>, knownTotal: Double? = null): Receipt {
        val text = rows.map { it.trim().replace(SPACES, " ") }.filter { it.isNotEmpty() }
        if (text.isEmpty()) return Receipt()
        val norm = text.map(::normalize)
        val (total, source) = if (knownTotal != null) knownTotal to TotalSource.QR_CODE else findTotal(text, norm)
        val store = findStore(text, norm)
        val (fuel, liters) = findFuel(text, norm)
        val found = findItems(text, norm)
        val (items, spread) = settleItems(found.items, total, outsideDiscounts(text, norm, found.end))
        val (date, time) = findDate(text, norm)
        return Receipt(
            total = total,
            totalSource = source,
            store = store,
            items = items,
            fuel = fuel,
            liters = liters,
            category = guessCategory(norm, store, items.map { it.name }, fuel != null),
            date = date,
            time = time,
            hasText = true,
            spreadDiscount = spread,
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
    private val CNPJ_PART = Regex("""(?i)\bcnpj\b(?:\s+do\s+emitente)?\s*[:.]?\s*[\d./\-\s]{14,20}""")
    private val COMPANY_SUFFIX = Regex("""(?i)[\s,.\-]+(?:ltda|me|epp|eireli|mei|s/?a|s\.a)\.?\s*$""")

    private fun findStore(text: List<String>, norm: List<String>): String? {
        // O nome vem antes do CNPJ ou, nas NFC-e que abrem com "CNPJ do Emitente", logo depois dele.
        val cnpj = norm.indexOfFirst { "cnpj" in it }
        val order = if (cnpj in 0..7) (0..cnpj) + (cnpj + 1..minOf(cnpj + 3, text.lastIndex)) else 0..minOf(text.lastIndex, 7)
        for (i in order) {
            val raw = text[i].replace(CNPJ_PART, " ").trim()
            val n = normalize(raw)
            if (letters(raw) < 4 || letterRatio(raw) < 0.6) continue
            if (STORE_SKIP.containsMatchIn(n) || ADDRESS.containsMatchIn(n)) continue
            return cleanStore(raw, exact = false) ?: continue
        }
        return null
    }

    /** "INPORTADORA E EXPORTADORA DE CEREAIS SA" → "Importadora e Exportadora de Cereais". */
    private fun cleanStore(raw: String, exact: Boolean): String? {
        var name = raw.trim()
        while (COMPANY_SUFFIX.containsMatchIn(name)) name = name.replace(COMPANY_SUFFIX, "")
        name = name.trim(' ', '-', ',', '.', '*', ':')
        if (letters(name) < 3) return null
        return shorten(prettyName(name, exact), MAX_STORE)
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
            val name = fuelIn(n) ?: continue
            val liters = (i..minOf(i + 1, norm.lastIndex)).firstNotNullOfOrNull { j -> litersIn(norm[j]) }
            return name to liters
        }
        return null to null
    }

    /** "gasolina c comum 10,523 l" → "Gasolina Comum"; "oleo diesel s10" → "Diesel S10"; sem combustível = null. */
    private fun fuelIn(n: String): String? {
        val match = FUEL.find(n) ?: return null
        return buildString {
            append(FUEL_NAMES[match.groupValues[1]] ?: match.groupValues[1])
            var added = 0
            for (t in n.substring(match.range.last + 1).trim().split(' ')) {
                if (added == 2) break
                when {
                    DIESEL_GRADE.matches(t) -> { append(' ').append(t.uppercase()); added++ }
                    t.any(Char::isDigit) || t in UNITS || t in FUEL_STOP -> break
                    t.length < 3 || t.any { !it.isLetter() } -> continue
                    else -> { append(' ').append(t.replaceFirstChar(Char::uppercase)); added++ }
                }
            }
        }
    }

    /** "GASOLINA COMUM Bico 32": o bico da bomba não é parte do nome do combustível. */
    private val FUEL_STOP = setOf("bico", "bomba", "bc")

    private fun litersIn(n: String): Double? = LITERS.firstNotNullOfOrNull { r ->
        r.find(n)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it in 0.5..200.0 }
    }

    // ------------------------------------------------------------------ produtos

    /** Cabeçalho das colunas de produtos: a descrição e mais uma coluna (qtd, un, valor, código…). */
    private val ITEM_HEADER = Regex("""\b(?:descricao|descr|desc|produtos?)\b""")
    private val ITEM_COLUMNS = Regex("""\b(?:qtde?|qtd|quant\w*|un|und|vl|valor|cod|codigo|item|preco)\b""")
    /** Nº do item + código + descrição, quando a nota não tem cabeçalho de colunas. */
    private val ITEM_ROW = Regex("""^#?\d{1,3}\s+\d{3,14}\s+\D""")
    /** Linha que abre um produto: nº do item, código opcional e a descrição. */
    private val ITEM_START = Regex("""^#?\d{1,4}\s+(?:\d{3,14}\s+)?[^\d\s]""")
    /** Desconto ou acréscimo do produto de cima ("DESCONTO -4,55% R$ -0,40 8,39"). */
    private val DISCOUNT_ROW = Regex("""\b(?:desconto|desc)\b|\bdesc\.""")
    private val ADDITION_ROW = Regex("""\b(?:acrescimo|acresc)\b""")
    private val UNITS = setOf("un", "und", "unid", "kg", "g", "l", "lt", "ml", "pc", "pct", "cx", "x", "*", "m", "=")
    /** Unidades de contagem: só com elas a quantidade aparece na descrição ("6× Energético…"). */
    private val COUNT_UNIT = Regex("""(?:^|\s|\d)(?:un|und|unid|pc|pct|cx)\b""")
    private val MONEY_TOKEN = Regex("""^-?(?:r\$)?-?\d{1,6}(?:\.\d{3})*[.,]\d{2}$""")
    private val NUMBER_TOKEN = Regex("""^-?\d+(?:[.,]\d+)?$""")
    private val QTY_UNIT_TOKEN = Regex("""^\d+(?:[.,]\d+)?(?:un|und|unid|kg|g|l|lt|ml|pc|pct|cx|m)$""")

    private class Draft(var name: String) {
        var gross: Double? = null
        var unit: Double? = null
        var countUnit = false
        var discount = 0.0
    }

    private class Found(val items: List<Draft>, val end: Int)

    /** Partes de uma linha de produto: descrição (antes da quantidade) e os valores do fim. */
    private class ItemParts(val name: String?, val gross: Double?, val unit: Double?, val countUnit: Boolean)

    private fun findItems(text: List<String>, norm: List<String>): Found {
        val header = norm.indexOfFirst { ITEM_HEADER.containsMatchIn(it) && ITEM_COLUMNS.containsMatchIn(it) }
        val start = if (header >= 0) header + 1 else norm.indexOfFirst { ITEM_ROW.containsMatchIn(it) }
        if (start < 0) return Found(emptyList(), norm.size)
        val end = (start until norm.size).firstOrNull { isTotalRow(norm[it]) } ?: norm.size
        val drafts = ArrayList<Draft>()
        for (i in start until end) {
            val n = norm[i]
            val last = drafts.lastOrNull()
            val discount = DISCOUNT_ROW.containsMatchIn(n)
            if (discount || ADDITION_ROW.containsMatchIn(n)) {
                if (last == null) continue
                val gross = last.gross ?: continue
                val v = adjustmentOf(text[i], gross)
                last.discount += if (discount) v else -v
                continue
            }
            val p = splitItem(text[i])
            val coded = ITEM_START.containsMatchIn(n)
            when {
                // Descrição que continua na linha de baixo (sem nº de item), antes do preço do produto.
                p.name != null && !coded && last != null && last.gross == null -> {
                    last.name = last.name + " " + p.name
                    fill(last, p)
                }
                p.name != null -> drafts += Draft(p.name).also { fill(it, p) }
                // "1UN 8,79 8,79" na linha de baixo da descrição.
                p.gross != null && last != null && last.gross == null -> fill(last, p)
            }
        }
        return Found(drafts.take(MAX_ITEMS), end)
    }

    private fun fill(d: Draft, p: ItemParts) {
        if (p.gross == null) return
        d.gross = p.gross
        d.unit = p.unit
        d.countUnit = p.countUnit
    }

    /**
     * "003 7622210575975 BISC BIS LACTA 100,8 G AO L 1UN 7,69 7,69" → descrição "BISC BIS LACTA 100,8 G AO L",
     * unitário 7,69, total 7,69. O fim da linha (quantidade, unidade, "x", valores) é lido de trás para a frente
     * e começa no 1º número dele — "100,8 G" no meio da descrição continua na descrição.
     */
    private fun splitItem(row: String): ItemParts {
        val tokens = row.replace('|', ' ').trim().split(' ').filter { it.isNotEmpty() }.toMutableList()
        while (tokens.size > 1 && tokens.first().trimStart('#').all(Char::isDigit)) tokens.removeAt(0)
        var tail = tokens.size
        while (tail > 0 && isTailToken(tokens[tail - 1])) tail--
        while (tail < tokens.size && tokens[tail].none(Char::isDigit)) tail++
        val tailText = tokens.subList(tail, tokens.size).joinToString(" ")
        val values = money(tailText)
        val name = tokens.subList(0, tail).joinToString(" ").trim(' ', '-', '.', ',', '*', ':')
            .takeIf { letters(it) >= 3 && !STORE_SKIP.containsMatchIn(normalize(it)) }
        return ItemParts(
            name = name?.let { shorten(prettyName(it), MAX_ITEM) },
            gross = values.lastOrNull(),
            unit = if (values.size >= 2) values[values.size - 2] else null,
            countUnit = COUNT_UNIT.containsMatchIn(normalize(tailText)),
        )
    }

    private fun isTailToken(t: String): Boolean {
        val n = normalize(t).trimEnd('%')
        return MONEY_TOKEN.matches(n) || NUMBER_TOKEN.matches(n) || QTY_UNIT_TOKEN.matches(n) || n in UNITS || n == "r$"
    }

    /**
     * Valor do desconto (ou acréscimo) da linha abaixo do produto. "DESCONTO -4,55% R$ -0,40 8,39": o par que
     * soma o total do produto (0,40 + 8,39 = 8,79) diz qual é o desconto; sem par, o 1º valor menor que o produto.
     */
    private fun adjustmentOf(row: String, gross: Double): Double {
        val values = money(row)
        for (i in values.indices) for (j in i + 1 until values.size) {
            if (abs(values[i] + values[j] - gross) < 0.015) return values[i]
        }
        return values.firstOrNull { it < gross } ?: 0.0
    }

    /** Descontos lidos depois dos produtos ("Desconto sobre subtotal -2,00", "Total de descontos: 2,80"). */
    private fun outsideDiscounts(text: List<String>, norm: List<String>, end: Int): List<Double> =
        (end until norm.size).filter { DISCOUNT_ROW.containsMatchIn(norm[it]) }.flatMap { money(text[it]) }

    /**
     * Preço pago de cada produto: total da linha − desconto do item. Se a soma passar do total da nota por um
     * desconto da nota inteira (lido depois dos produtos), ele é dividido entre os produtos pelo valor de cada um.
     */
    private fun settleItems(drafts: List<Draft>, total: Double?, outside: List<Double>): Pair<List<ReceiptItem>, Double> {
        val items = drafts.map { d ->
            val gross = d.gross
            val unit = d.unit
            val quantity = if (d.countUnit && gross != null && unit != null && unit > 0) {
                Math.round(gross / unit).toInt().takeIf { q -> q in 2..99 && abs(q * unit - gross) < 0.025 }
            } else {
                null
            }
            ReceiptItem(d.name, quantity, gross, round2(d.discount), gross?.let { round2(it - d.discount) })
        }
        if (total == null || items.isEmpty() || items.any { it.paid == null }) return items to 0.0
        val extra = round2(items.sumOf { it.paid!! } - total)
        val itemDiscounts = items.sumOf { it.discount }
        val explained = outside.any { abs(it - extra) < 0.025 || abs(it - extra - itemDiscounts) < 0.025 }
        if (extra < 0.015 || !explained) return items to 0.0
        return spreadTo(items, total)
    }

    /**
     * Divide a diferença entre a soma dos produtos e o [total] (desconto ou acréscimo da nota inteira) pelo valor
     * de cada um — o último leva o resto dos centavos — e devolve quanto foi dividido (positivo = desconto).
     * Diferença maior que metade da compra não é desconto: fica como está.
     */
    private fun spreadTo(items: List<ReceiptItem>, total: Double?): Pair<List<ReceiptItem>, Double> {
        if (total == null || items.isEmpty() || items.any { it.paid == null }) return items to 0.0
        val sum = items.sumOf { it.paid!! }
        val extra = round2(sum - total)
        if (abs(extra) < 0.015 || sum <= 0 || abs(extra) > sum / 2) return items to 0.0
        var left = extra
        val spread = items.mapIndexed { i, item ->
            val share = if (i == items.lastIndex) left else round2(extra * item.paid!! / sum)
            left = round2(left - share)
            item.copy(paid = round2(item.paid!! - share))
        }
        return spread to extra
    }

    // ------------------------------------------------------------------ nota da SEFAZ (QR Code)

    private val COUNT_UNITS = setOf("un", "und", "unid", "pc", "pct", "cx")

    /**
     * A nota da **página da SEFAZ** aberta pelo QR Code: nomes, quantidades e valores exatos (sem erro de leitura).
     * Desconto de cada produto: o da página, se o estado mostra; senão o da linha "DESCONTO" da foto, quando os
     * produtos da foto batem um a um (mesmo total da linha); o resto do desconto da nota é dividido pelo valor de
     * cada produto — a soma sempre fecha com o "Valor a pagar".
     */
    fun fromSefaz(page: NfcePage, photo: Receipt? = null): Receipt {
        val total = page.toPay ?: page.gross?.let { round2(it - (page.discount ?: 0.0)) }
        val photoItems = photo?.items.orEmpty()
        val aligned = photoItems.size == page.items.size && page.items.indices.all { i ->
            val a = photoItems[i].gross
            val b = page.items[i].total
            a != null && b != null && abs(a - b) < 0.015
        }
        val items = page.items.mapIndexed { i, it ->
            val discount = it.discount ?: if (aligned) photoItems[i].discount else 0.0
            val counted = it.unit?.let { u -> normalize(u) in COUNT_UNITS } == true
            val quantity = it.quantity?.takeIf { q -> counted && q >= 2 && q <= 99 && q == Math.floor(q) }?.toInt()
            ReceiptItem(shorten(prettyName(it.name, exact = true), MAX_ITEM), quantity, it.total, round2(discount), it.total?.let { g -> round2(g - discount) })
        }.take(MAX_ITEMS)
        val (settled, spread) = spreadTo(items, total)
        val fuelItem = page.items.firstOrNull { FUEL.containsMatchIn(normalize(it.name)) }
        val fuel = fuelItem?.let { fuelIn(normalize(it.name)) }
        val liters = fuelItem?.takeIf { normalize(it.unit.orEmpty()) in setOf("l", "lt", "lts") }?.quantity
        val store = page.store?.let { cleanStore(it, exact = true) } ?: photo?.store
        val names = settled.map { it.name }
        return Receipt(
            total = total ?: photo?.total,
            totalSource = if (total != null) TotalSource.SEFAZ else photo?.totalSource,
            store = store,
            items = settled,
            fuel = fuel,
            liters = liters,
            category = guessCategory(names.map(::normalize), store, names, fuel != null),
            date = page.emitted?.toLocalDate() ?: photo?.date,
            time = page.emitted?.toLocalTime() ?: photo?.time,
            hasText = true,
            spreadDiscount = maxOf(spread, 0.0),
        )
    }

    private fun isTotalRow(n: String): Boolean {
        val label = labelText(n)
        return LABELS.take(7).any { it.first.containsMatchIn(label) }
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

    /**
     * Observação do lançamento: a loja na 1ª linha e um produto por linha com o preço pago (com desconto):
     * "Energético Monster 473ml: R$ 8,39", "6× Energético Monster 473 ml Tradicional: R$ 50,34". Combustível
     * sai com os litros ("Gasolina Comum 10,52 L: R$ 61,98").
     */
    fun describe(r: Receipt): String? {
        val lines = ArrayList<String>()
        r.store?.let { lines += it }
        if (r.items.isNotEmpty()) {
            r.items.forEach { lines += itemLine(it, r) }
        } else if (r.fuel != null) {
            lines += fuelName(r) + (r.total?.let { ": R$ " + brl(it) } ?: "")
        }
        if (lines.isEmpty()) return null
        val out = StringBuilder()
        for (line in lines) {
            if (out.length + line.length + 1 > MAX_DESCRIPTION) {
                out.append("\n…")
                break
            }
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
        return out.toString()
    }

    private fun itemLine(item: ReceiptItem, r: Receipt): String {
        val name = if (r.fuel != null && FUEL.containsMatchIn(normalize(item.name))) fuelName(r) else item.name
        val qty = item.quantity?.let { "$it× " } ?: ""
        return qty + name + (item.paid?.let { ": R$ " + brl(it) } ?: "")
    }

    private fun fuelName(r: Receipt): String = r.fuel + (r.liters?.let { " " + litersText(it) } ?: "")

    /** 1234.5 → "1.234,50". */
    fun brl(value: Double): String {
        val cents = Math.round(abs(value) * 100)
        val reais = (cents / 100).toString().reversed().chunked(3).joinToString(".").reversed()
        return (if (value < 0) "-" else "") + reais + "," + (cents % 100).toString().padStart(2, '0')
    }

    fun round2(v: Double): Double = Math.round(v * 100) / 100.0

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

    // ------------------------------------------------------------------ letras trocadas pelo OCR

    /**
     * Palavras comuns em nota de quem dirige (bebida, lanche, posto, oficina) e marcas, com acento. Na fonte em
     * negrito das impressoras térmicas o "M" sai parecido com "N" ("NONSTER", "INPORTADORA"): a palavra lida
     * que fica a **uma letra parecida** de uma destas vira ela ([fixWord]).
     */
    private val VOCABULARY: Map<String, String> = listOf(
        // bebidas e lanches
        "Energético", "Água", "Mineral", "Refrigerante", "Cerveja", "Suco", "Néctar", "Isotônico", "Bebida", "Leite",
        "Café", "Expresso", "Cappuccino", "Chá", "Mate", "Achocolatado", "Chocolate", "Biscoito", "Bolacha", "Wafer",
        "Recheado", "Salgadinho", "Salgado", "Amendoim", "Chiclete", "Bala", "Pastilha", "Sanduíche", "Lanche",
        "Hambúrguer", "Pão", "Queijo", "Presunto", "Pizza", "Pastel", "Coxinha", "Esfiha", "Batata", "Sorvete",
        "Picolé", "Açaí", "Açúcar", "Integral", "Natural", "Tradicional", "Original", "Zero", "Diet", "Light",
        "Lata", "Garrafa", "Garrafão", "Copo", "Pacote", "Caixa", "Unidade", "Sabor", "Branco", "Preto", "Morango",
        "Laranja", "Limão", "Maracujá", "Abacaxi", "Manga", "Pêssego", "Melancia", "Uva", "Coco", "Baunilha",
        "Menta", "Hortelã", "Tônica", "Mista", "Frutas", "Vermelhas", "Guaraná", "Gás", "Gelo", "Limonada",
        // marcas
        "Monster", "Pipeline", "Punch", "Mango", "Ultra", "Juice", "Reign", "Burn", "Fusion", "Baly", "Redbull",
        "Lacta", "Nestlé", "Garoto", "Xtra", "Coca", "Cola", "Pepsi", "Fanta", "Sprite", "Schweppes", "Antarctica",
        "Heineken", "Brahma", "Skol", "Budweiser", "Stella", "Amstel", "Gatorade", "Powerade", "Doritos", "Ruffles",
        "Cheetos", "Elma", "Chips", "Trident", "Halls", "Mentos", "Oreo", "Trakinas", "Passatempo", "Negresco",
        "Toddy", "Toddynho", "Nescau", "Kitkat", "Snickers", "Twix", "Prestígio", "Serenata", "Talento", "Baton",
        "Sonho", "Valsa", "Ouro", "Charge",
        // posto, carro, lojas
        "Gasolina", "Etanol", "Álcool", "Diesel", "Comum", "Aditivada", "Podium", "Óleo", "Filtro", "Lubrificante",
        "Pneu", "Lavagem", "Ducha", "Aspiração", "Higienização", "Importadora", "Exportadora", "Cereais",
        "Comércio", "Combustíveis", "Posto", "Mercado", "Supermercado", "Atacado", "Padaria", "Lanchonete",
        "Conveniência", "Farmácia", "Drogaria", "Restaurante", "Distribuidora", "Alimentos", "Bebidas",
    ).associateBy { normalize(it) }

    /** Abreviações de produto nas notas. */
    private val ABBREVIATIONS = mapOf(
        "bisc" to "Biscoito", "refrig" to "Refrigerante", "refri" to "Refrigerante", "energ" to "Energético",
        "choc" to "Chocolate", "achoc" to "Achocolatado", "cerv" to "Cerveja", "salg" to "Salgadinho",
        "trad" to "Tradicional", "c/" to "com", "s/" to "sem",
    )

    /** Pares de letras que o OCR troca na nota térmica (lida → certa). */
    private val CONFUSABLE = setOf("nm", "mn", "il", "li", "ce", "ec", "uv", "vu", "hn", "nh", "oa", "ao", "ft", "tf")

    /** Português não tem "n" antes de "p" ou "b": é "m" lido errado ("INPORTADORA" → "IMPORTADORA"). */
    private val N_BEFORE_PB = Regex("""(?<=[aeiou])n(?=[pb])""")
    private val NUMBER_UNIT = Regex("""^(\d+(?:[.,]\d+)?)([a-z]+)$""")
    private val SMALL_IN_NAME = setOf("de", "da", "do", "das", "dos", "e", "com", "sem", "ao", "a", "o")

    /**
     * Descrição da nota como gente escreve: "ENERGETICO NONSTER 473ML PIPELIN PU LT" →
     * "Energético Monster 473ml Pipelin Pu Lt", "BISC BIS LACTA 100,8 G" → "Biscoito Bis Lacta 100,8 g".
     */
    fun prettyName(raw: String, exact: Boolean = false): String {
        val tokens = raw.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var afterNumber = false
        tokens.forEachIndexed { i, t ->
            val word = when {
                t.any(Char::isDigit) -> {
                    val n = normalize(t)
                    NUMBER_UNIT.matchEntire(n)?.takeIf { it.groupValues[2] in UNITS }
                        ?.let { it.groupValues[1] + it.groupValues[2] } ?: t.uppercase(Locale.ROOT)
                }
                afterNumber && normalize(t) in UNITS -> normalize(t)
                else -> t.split('-').joinToString("-") { part -> fixWord(part, first = i == 0, exact = exact) }
            }
            afterNumber = t.any(Char::isDigit) && NUMBER_TOKEN.matches(normalize(t))
            out += word
        }
        return out.joinToString(" ")
    }

    /**
     * Uma palavra: abreviação, palavra conhecida (com acento) ou a correção de uma letra trocada. [exact] = texto
     * que veio da SEFAZ (sem erro de leitura): só abreviação, acento e maiúsculas, sem trocar letra.
     */
    fun fixWord(word: String, first: Boolean = false, exact: Boolean = false): String {
        if (word.isEmpty()) return word
        val n = normalize(word)
        if (!first && n in SMALL_IN_NAME) return n
        ABBREVIATIONS[n]?.let { return it }
        VOCABULARY[n]?.let { return it }
        if (exact) return word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
        val fixed = n.replace(N_BEFORE_PB, "m")
        VOCABULARY[fixed]?.let { return it }
        similar(fixed)?.let { return it }
        val base = if (fixed != n) fixed else word.lowercase(Locale.ROOT)
        return base.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    /** Palavra conhecida a uma letra parecida (ou "rn" lido no lugar de "m"); só se for uma só. */
    private fun similar(n: String): String? {
        if (n.length < 5 || n.any { !it.isLetter() }) return null
        val hits = VOCABULARY.keys.filter { k ->
            (k.length == n.length && oneConfusable(n, k)) || (k.length == n.length - 1 && n.replace("rn", "m") == k)
        }
        return hits.singleOrNull()?.let { VOCABULARY[it] }
    }

    private fun oneConfusable(read: String, known: String): Boolean {
        var diff = -1
        for (i in read.indices) {
            if (read[i] == known[i]) continue
            if (diff >= 0) return false
            diff = i
        }
        return diff >= 0 && "${read[diff]}${known[diff]}" in CONFUSABLE
    }

    /** Corta em [max] caracteres sem quebrar palavra. */
    private fun shorten(s: String, max: Int): String {
        if (s.length <= max) return s
        val cut = s.take(max)
        val space = cut.lastIndexOf(' ')
        return (if (space > max / 2) cut.substring(0, space) else cut).trimEnd(' ', '·', ',', '-')
    }
}
