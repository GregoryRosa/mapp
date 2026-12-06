package br.com.mapp.core.receipt

import java.net.URLDecoder
import java.time.LocalDateTime

/**
 * **QR Code da NFC-e** (pedido do dono, 06/12/2026): o link da consulta da SEFAZ do estado com a chave de
 * acesso (44 dígitos). Versão 2/3: `?p=chave|versão|ambiente|…`; na emissão em **contingência offline** o QR
 * também traz o dia e o **valor total** da nota (`chave|2|1|06|71.87|…`), que valem mesmo sem internet.
 * Versão 1 (antiga): `?chNFe=…&vNF=…`.
 */
data class NfceQr(
    /** Link inteiro, como veio no QR. */
    val url: String,
    val key: String,
    val version: String?,
    /** Emitida em contingência offline (tipo de emissão 9 na chave): a SEFAZ pode ainda não ter a nota. */
    val offline: Boolean,
    val day: Int? = null,
    val value: Double? = null,
) {
    /** Código do estado na chave (43 = RS). */
    val uf: Int get() = key.take(2).toInt()
    val state: String? get() = NfceQrs.UF[uf]
    val cnpj: String get() = key.substring(6, 20)
    val number: Long get() = key.substring(25, 34).toLong()
}

object NfceQrs {

    /** Código IBGE do estado (2 primeiros dígitos da chave) → sigla. */
    val UF: Map<Int, String> = mapOf(
        11 to "RO", 12 to "AC", 13 to "AM", 14 to "RR", 15 to "PA", 16 to "AP", 17 to "TO", 21 to "MA", 22 to "PI",
        23 to "CE", 24 to "RN", 25 to "PB", 26 to "PE", 27 to "AL", 28 to "SE", 29 to "BA", 31 to "MG", 32 to "ES",
        33 to "RJ", 35 to "SP", 41 to "PR", 42 to "SC", 43 to "RS", 50 to "MS", 51 to "MT", 52 to "GO", 53 to "DF",
    )

    /** Modelo 65 = NFC-e; 55 = NF-e (DANFE simplificado também tem QR). */
    private val MODELS = setOf("65", "55")
    private val DECIMAL = Regex("""^\d{1,7}(?:[.,]\d{1,2})?$""")

    /** O texto do QR, se for de uma nota fiscal com chave válida; senão null. */
    fun parse(text: String): NfceQr? {
        val t = text.trim()
        if (!t.startsWith("http", ignoreCase = true) && !t.contains("?p=", ignoreCase = true)) return null
        val query = t.substringAfter('?', "")
        if (query.isEmpty()) return null
        val params = query.split('&').associate { kv ->
            kv.substringBefore('=').lowercase() to decode(kv.substringAfter('=', ""))
        }
        params["p"]?.let { p ->
            val parts = p.split('|')
            val key = parts[0].filter(Char::isDigit)
            if (!validKey(key)) return null
            // Contingência: chave|versão|ambiente|dia|valor|…; online: chave|versão|ambiente|token|hash (o token
            // "1" parece um dia — só vale com o valor logo depois).
            val dayRead = parts.getOrNull(3)?.takeIf { it.length in 1..2 && it.all(Char::isDigit) }?.toInt()?.takeIf { it in 1..31 }
            val value = if (dayRead != null) parts.getOrNull(4)?.let(::decimal) else null
            val day = dayRead.takeIf { value != null }
            return NfceQr(t, key, parts.getOrNull(1), key[34] == '9' || value != null, day, value)
        }
        val key = params["chnfe"]?.filter(Char::isDigit) ?: return null
        if (!validKey(key)) return null
        return NfceQr(t, key, params["nversao"], key[34] == '9', null, params["vnf"]?.let(::decimal))
    }

    /** Chave de acesso: 44 dígitos, modelo de nota fiscal e dígito verificador (módulo 11) certo. */
    fun validKey(key: String): Boolean =
        key.length == 44 && key.all(Char::isDigit) && key.substring(20, 22) in MODELS &&
            checkDigit(key.take(43)) == key[43].digitToInt()

    /** Dígito verificador da chave: pesos 2 a 9 da direita para a esquerda, módulo 11. */
    fun checkDigit(digits: String): Int {
        var sum = 0
        var weight = 2
        for (i in digits.indices.reversed()) {
            sum += digits[i].digitToInt() * weight
            weight = if (weight == 9) 2 else weight + 1
        }
        val r = sum % 11
        return if (r < 2) 0 else 11 - r
    }

    /** O link da consulta sempre por https (Android não abre http sem configuração especial). */
    fun httpsUrl(url: String): String = if (url.startsWith("http://", ignoreCase = true)) "https://" + url.substring(7) else url

    private fun decimal(s: String): Double? = s.trim().takeIf { DECIMAL.matches(it) }?.replace(',', '.')?.toDoubleOrNull()

    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: Exception) {
        s
    }
}

/** Produto como a SEFAZ mostra: nome exato, quantidade, unidade, unitário e total da linha. */
data class NfceItem(
    val name: String,
    val code: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val unitPrice: Double? = null,
    val total: Double? = null,
    /** Desconto do produto, quando a página do estado mostra (a maioria mostra só o desconto da nota). */
    val discount: Double? = null,
)

/** Por que a página não trouxe a nota. */
enum class NfceProblem {
    /** Nota não encontrada (contingência ainda não enviada pela loja, ou consulta fora do ar). */
    NOT_FOUND,
    /** O estado pediu verificação de "não sou um robô". */
    CAPTCHA,
    /** Página diferente da esperada. */
    UNKNOWN,
}

/** A nota lida da página de consulta da SEFAZ. */
data class NfcePage(
    val store: String? = null,
    val cnpj: String? = null,
    val items: List<NfceItem> = emptyList(),
    val itemCount: Int? = null,
    /** "Valor total R$" (soma dos produtos antes do desconto). */
    val gross: Double? = null,
    /** "Descontos R$" da nota. */
    val discount: Double? = null,
    /** "Valor a pagar R$". */
    val toPay: Double? = null,
    val emitted: LocalDateTime? = null,
    val key: String? = null,
    /** Só quando não veio nenhum produto. */
    val problem: NfceProblem? = null,
)

/**
 * Lê a **página da consulta da NFC-e** aberta pelo QR Code. As SEFAZ seguem o leiaute nacional (RS/SVRS, SP e
 * outros): cada produto vem como "NOME (Código: 123)", "Qtde.: 6", "UN: UN", "Vl. Unit.: 8,79", "Vl. Total 52,74"
 * e, depois da lista, "Qtd. total de itens", "Valor total R$", "Descontos R$" e "Valor a pagar R$". A leitura
 * é pelo **texto** da página (tags viram quebras de linha), não pelas classes do HTML — muda menos entre estados.
 */
object NfcePages {

    private val CODE = Regex("""^(.*?)\s*\(\s*C[óoÓO]d(?:igo)?\.?\s*:\s*([^)]*?)\s*\)\s*$""", RegexOption.IGNORE_CASE)
    private val QTY = Regex("""Qtde?\.?\s*:\s*([\d.,]+)""", RegexOption.IGNORE_CASE)
    private val UNIT = Regex("""\bUN\s*:\s*([A-Za-z]{1,6})""")
    private val UNIT_PRICE = Regex("""Vl\.?\s*Unit\.?\s*:\s*([\d.,]+)""", RegexOption.IGNORE_CASE)
    private val LINE_TOTAL = Regex("""Vl\.?\s*Total\s*:?\s*([\d.,]+)""", RegexOption.IGNORE_CASE)
    private val ITEM_DISCOUNT = Regex("""Desc(?:onto)?\.?\s*:?\s*(?:R\$)?\s*-?\s*([\d.,]+)""", RegexOption.IGNORE_CASE)
    private val TOTALS_START = Regex("""^(?:qtd\.? total de itens|valor total r\$|descontos? r\$|valor a pagar r\$)""")
    private val EMITTED = Regex("""Emiss[ãaÃA]o\s*:\s*(\d{2})/(\d{2})/(\d{4})\s+(\d{2}):(\d{2})(?::(\d{2}))?""", RegexOption.IGNORE_CASE)
    private val KEY = Regex("""Chave de acesso\s*:?\s*((?:\d\s*){44})""", RegexOption.IGNORE_CASE)
    private val CNPJ = Regex("""^CNPJ\s*:?\s*([\d./\-]{14,18})""", RegexOption.IGNORE_CASE)
    private val STORE_TAG = Regex("""(?is)class\s*=\s*["'][^"']*\btxtTopo\b[^"']*["'][^>]*>(.*?)</""")
    private val NUMBER = Regex("""-?\d{1,3}(?:\.\d{3})*(?:,\d+)?|-?\d+(?:[.,]\d+)?""")
    private val NOT_FOUND = Regex(
        """nao (?:foi )?(?:encontrad|localizad|autorizad)|inexistente|nao consta|nao existe|pendente|rejeic|invalid|indisponivel""",
    )
    private val CAPTCHA = Regex("""captcha|nao sou um robo|recaptcha""")

    /** Lê a página. Sem produtos, [NfcePage.problem] diz por quê. */
    fun parse(html: String): NfcePage {
        val pieces = pieces(html)
        val norm = pieces.map { ReceiptReader.normalize(it) }
        val joined = pieces.joinToString(" ")
        val items = items(pieces, norm)
        val emitted = EMITTED.find(joined)?.let { m ->
            val g = m.groupValues
            try {
                LocalDateTime.of(g[3].toInt(), g[2].toInt(), g[1].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())
            } catch (e: Exception) {
                null
            }
        }
        val cnpjAt = pieces.indexOfFirst { CNPJ.containsMatchIn(it) }
        val store = STORE_TAG.find(html)?.groupValues?.get(1)?.let { clean(it) }?.takeIf { it.isNotEmpty() }
            ?: pieces.getOrNull(cnpjAt - 1)?.takeIf { cnpjAt > 0 && it.count(Char::isLetter) >= 3 }
        val allText = norm.joinToString(" ")
        return NfcePage(
            store = store,
            cnpj = pieces.getOrNull(cnpjAt)?.let { CNPJ.find(it)?.groupValues?.get(1) },
            items = items,
            itemCount = total(pieces, norm, "qtd. total de itens")?.toInt(),
            gross = total(pieces, norm, "valor total r$"),
            discount = total(pieces, norm, "descontos r$") ?: total(pieces, norm, "desconto r$"),
            toPay = total(pieces, norm, "valor a pagar r$"),
            emitted = emitted,
            key = KEY.find(joined)?.groupValues?.get(1)?.filter(Char::isDigit),
            problem = when {
                items.isNotEmpty() -> null
                CAPTCHA.containsMatchIn(allText) -> NfceProblem.CAPTCHA
                NOT_FOUND.containsMatchIn(allText) -> NfceProblem.NOT_FOUND
                else -> NfceProblem.UNKNOWN
            },
        )
    }

    private fun items(pieces: List<String>, norm: List<String>): List<NfceItem> {
        val codes = pieces.indices.filter { CODE.matches(pieces[it]) }
        val totalsAt = (codes.lastOrNull() ?: 0).let { from ->
            (from until pieces.size).firstOrNull { TOTALS_START.containsMatchIn(norm[it]) } ?: pieces.size
        }
        return codes.mapIndexedNotNull { n, at ->
            val m = CODE.matchEntire(pieces[at]) ?: return@mapIndexedNotNull null
            val inline = m.groupValues[1].isNotBlank()
            val name = clean(if (inline) m.groupValues[1] else pieces.getOrNull(at - 1).orEmpty())
            if (name.count(Char::isLetter) < 2) return@mapIndexedNotNull null
            // O bloco do produto vai até o nome do próximo (ou até os totais).
            val next = codes.getOrNull(n + 1)
            val end = when {
                next == null -> totalsAt
                CODE.matchEntire(pieces[next])?.groupValues?.get(1)?.isNotBlank() == true -> next
                else -> next - 1
            }
            val block = pieces.subList(at + 1, maxOf(at + 1, end)).joinToString(" ")
            NfceItem(
                name = name,
                code = m.groupValues[2].trim().ifEmpty { null },
                quantity = QTY.find(block)?.groupValues?.get(1)?.let(::number),
                unit = UNIT.find(block)?.groupValues?.get(1),
                unitPrice = UNIT_PRICE.find(block)?.groupValues?.get(1)?.let(::number),
                total = LINE_TOTAL.find(block)?.groupValues?.get(1)?.let(::number),
                discount = ITEM_DISCOUNT.find(block)?.groupValues?.get(1)?.let(::number)?.takeIf { it > 0 },
            )
        }
    }

    /** Valor de um rótulo dos totais: no mesmo pedaço depois dos ":" ou no pedaço seguinte. */
    private fun total(pieces: List<String>, norm: List<String>, label: String): Double? {
        for (i in norm.indices) {
            if (!norm[i].startsWith(label)) continue
            val after = pieces[i].substringAfter(':', "").trim()
            NUMBER.find(after)?.let { return number(it.value) }
            for (j in i + 1..minOf(i + 2, pieces.lastIndex)) {
                if (TOTALS_START.containsMatchIn(norm[j])) break
                NUMBER.matchEntire(pieces[j].removePrefix("R$").trim())?.let { return number(it.value) }
            }
        }
        return null
    }

    /**
     * Endereço da página de verdade, quando a do QR só redireciona (quadro interno, "refresh" ou script —
     * a do RS leva ao portal da SVRS). Só links da consulta (com a chave ou "qrcode"), nunca anúncio.
     */
    fun nextUrl(html: String, base: String): String? {
        val patterns = listOf(
            Regex("""(?is)<i?frame\b[^>]*\bsrc\s*=\s*["']([^"']+)["']"""),
            Regex("""(?is)http-equiv\s*=\s*["']?refresh["']?[^>]*content\s*=\s*["'][^"']*?url\s*=\s*([^"'>\s]+)"""),
            Regex("""(?is)location(?:\.href)?\s*=\s*["']([^"']+)["']"""),
            Regex("""(?is)location\.replace\(\s*["']([^"']+)["']"""),
        )
        for (r in patterns) {
            for (m in r.findAll(html)) {
                val raw = decodeEntities(m.groupValues[1]).trim()
                val lower = raw.lowercase()
                if ("p=" !in lower && "chnfe" !in lower && "qrcode" !in lower) continue
                return NfceQrs.httpsUrl(resolve(raw, base))
            }
        }
        return null
    }

    private fun resolve(url: String, base: String): String {
        if (url.startsWith("http", ignoreCase = true)) return url
        val scheme = base.substringBefore("://", "https")
        val host = base.substringAfter("://").substringBefore('/')
        return when {
            url.startsWith("//") -> "$scheme:$url"
            url.startsWith("/") -> "$scheme://$host$url"
            else -> base.substringBefore('?').substringBeforeLast('/') + "/" + url
        }
    }

    /** Texto da página em pedaços: cada tag vira uma quebra; scripts, estilos e comentários saem. */
    fun pieces(html: String): List<String> {
        val noCode = html
            .replace(Regex("""(?is)<(script|style)\b.*?</\1\s*>"""), " ")
            .replace(Regex("""(?s)<!--.*?-->"""), " ")
        // Quebra de linha do próprio HTML não separa: só as tags ("CNPJ:\n91.156…" é um pedaço só).
        return decodeEntities(noCode.replace(Regex("""[\r\n\t]+"""), " ").replace(Regex("""<[^>]*>"""), "\n"))
            .split('\n')
            .map { it.replace(Regex("""[\s ]+"""), " ").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun clean(s: String): String =
        decodeEntities(s.replace(Regex("""<[^>]*>"""), " ")).replace(Regex("""[\s ]+"""), " ").trim()

    /** "39,041" → 39.041; "1.234,56" → 1234.56; "71.87" → 71.87. */
    fun number(s: String): Double? {
        val t = s.trim().removePrefix("R$").trim()
        return when {
            ',' in t -> t.replace(".", "").replace(',', '.').toDoubleOrNull()
            Regex("""^-?\d{1,3}(?:\.\d{3})+$""").matches(t) -> t.replace(".", "").toDoubleOrNull()
            else -> t.toDoubleOrNull()
        }
    }

    private val NAMED = mapOf(
        "nbsp" to ' ', "amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'',
        "aacute" to 'á', "eacute" to 'é', "iacute" to 'í', "oacute" to 'ó', "uacute" to 'ú',
        "agrave" to 'à', "acirc" to 'â', "ecirc" to 'ê', "ocirc" to 'ô', "atilde" to 'ã', "otilde" to 'õ',
        "ccedil" to 'ç', "uuml" to 'ü', "ordm" to 'º', "ordf" to 'ª', "deg" to '°',
    )
    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")

    fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
            else -> NAMED[e.lowercase()]?.let { c -> (if (e[0].isUpperCase() && c.isLetter()) c.uppercaseChar() else c).toString() }
        } ?: m.value
    }
}
