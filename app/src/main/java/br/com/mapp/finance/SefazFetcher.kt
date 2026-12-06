package br.com.mapp.finance

import br.com.mapp.core.receipt.NfcePage
import br.com.mapp.core.receipt.NfcePages
import br.com.mapp.core.receipt.NfceProblem
import br.com.mapp.core.receipt.NfceQr
import br.com.mapp.core.receipt.NfceQrs
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.Charset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Abre o **link do QR Code da NFC-e** na consulta da SEFAZ do estado e lê a nota (`core/receipt/NfcePages`).
 * Só vai o link do próprio QR (chave de acesso da nota, da loja) — nenhum dado do motorista nem das corridas
 * (CLAUDE.md, regra 4). Segue redirecionamentos e a página interna (a do RS leva ao portal da SVRS).
 */
object SefazFetcher {

    private const val CONNECT_MS = 10_000
    private const val READ_MS = 15_000
    private const val MAX_HOPS = 4
    private const val MAX_REDIRECTS = 6
    private const val MAX_BYTES = 3 * 1024 * 1024
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val CHARSET = Regex("""charset\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE)

    sealed class Outcome {
        class Found(val page: NfcePage) : Outcome()
        class Failed(val reason: String) : Outcome()
    }

    suspend fun fetch(qr: NfceQr): Outcome = withContext(Dispatchers.IO) {
        var url = NfceQrs.httpsUrl(qr.url)
        val cookies = LinkedHashMap<String, String>()
        var last: NfcePage? = null
        repeat(MAX_HOPS) {
            val html = try {
                get(url, cookies)
            } catch (e: SocketTimeoutException) {
                return@withContext Outcome.Failed("a SEFAZ demorou demais para responder")
            } catch (e: UnknownHostException) {
                return@withContext Outcome.Failed("sem internet para consultar a SEFAZ")
            } catch (e: IOException) {
                return@withContext Outcome.Failed("o site da SEFAZ não abriu (${e.message ?: "erro de conexão"})")
            }
            val page = NfcePages.parse(html)
            if (page.items.isNotEmpty()) return@withContext Outcome.Found(page)
            last = page
            url = NfcePages.nextUrl(html, url) ?: return@withContext Outcome.Failed(reason(page, qr))
        }
        Outcome.Failed(last?.let { reason(it, qr) } ?: "a SEFAZ não mostrou a nota")
    }

    private fun reason(page: NfcePage, qr: NfceQr): String = when {
        page.problem == NfceProblem.CAPTCHA -> "a SEFAZ ${qr.state.orEmpty()} pediu a verificação de \"não sou um robô\"".replace("  ", " ")
        qr.offline -> "a SEFAZ ainda não tem esta nota (foi emitida em contingência; a loja envia em até 24 h)"
        page.problem == NfceProblem.NOT_FOUND -> "a SEFAZ não encontrou a nota"
        else -> "a página da SEFAZ ${qr.state.orEmpty()} veio num formato que o MApp ainda não lê".replace("  ", " ")
    }

    /** GET com redirecionamentos feitos à mão (o Android não segue de http para https) e cookies da sessão. */
    private fun get(start: String, cookies: MutableMap<String, String>): String {
        var url = start
        repeat(MAX_REDIRECTS) {
            // "|" e espaço do link do QR codificados como o navegador faz.
            val conn = (URL(url.replace("|", "%7C").replace(" ", "%20")).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_MS
                readTimeout = READ_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
                setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9")
                if (cookies.isNotEmpty()) setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            try {
                val code = conn.responseCode
                conn.headerFields["Set-Cookie"].orEmpty().forEach { c ->
                    val pair = c.substringBefore(';')
                    if ('=' in pair) cookies[pair.substringBefore('=').trim()] = pair.substringAfter('=').trim()
                }
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: throw IOException("redirecionamento sem destino")
                    url = NfceQrs.httpsUrl(URL(URL(url), location).toString())
                    return@repeat
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val bytes = conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_BYTES) break
                    }
                    out.toByteArray()
                }
                return decode(bytes, conn.contentType)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("redirecionamentos demais")
    }

    /** Texto da página no charset do cabeçalho ou da própria página (padrão UTF-8). */
    private fun decode(bytes: ByteArray, contentType: String?): String {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val name = contentType?.let { CHARSET.find(it)?.groupValues?.get(1) } ?: CHARSET.find(head)?.groupValues?.get(1)
        val charset = try {
            name?.let { Charset.forName(it) } ?: Charsets.UTF_8
        } catch (e: Exception) {
            Charsets.UTF_8
        }
        return String(bytes, charset)
    }
}
