package br.com.mapp.finance

import android.content.Context
import br.com.mapp.core.receipt.NfcePage
import br.com.mapp.core.receipt.NfcePages
import br.com.mapp.core.receipt.NfceQr
import br.com.mapp.core.receipt.NfceQrs
import br.com.mapp.core.receipt.SefazFailure
import br.com.mapp.core.receipt.SefazFallback
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.Charset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Abre o **link do QR Code da NFC-e** na consulta da SEFAZ do estado e lê a nota (`core/receipt/NfcePages`).
 * Só vai o link do próprio QR (chave de acesso da nota, da loja) — nenhum dado do motorista nem das corridas
 * (CLAUDE.md, regra 4). Segue redirecionamentos e a página interna (a do RS leva ao portal da SVRS).
 *
 * **Plano B** (`core/receipt/SefazFallback`, correção de 12/12/2026): queda ou demora da conexão direta → mais
 * uma tentativa; se a SEFAZ continuar cortando a conexão ("Connection reset" do firewall) ou mostrar uma página
 * que o MApp não lê, a consulta vai pelo **navegador invisível** ([SefazWebView]).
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
        class Failed(val reason: String, val failure: SefazFailure) : Outcome()
    }

    /**
     * Consulta a nota do [qr]: conexão direta (com mais uma tentativa se cair ou demorar) e, se não der, pelo
     * navegador invisível. [onStage] = o que está fazendo, para a tela (chamado na thread principal).
     */
    suspend fun fetch(context: Context, qr: NfceQr, onStage: (String) -> Unit = {}): Outcome {
        var outcome = direct(qr)
        if (outcome is Outcome.Failed && SefazFallback.retry(outcome.failure)) {
            delay(SefazFallback.RETRY_DELAY_MS)
            outcome = direct(qr)
        }
        if (outcome !is Outcome.Failed || !SefazFallback.browser(outcome.failure)) return outcome
        withContext(Dispatchers.Main) { onStage("Consultando a SEFAZ pelo navegador…") }
        val browser = SefazWebView.fetch(context, qr) ?: return outcome
        // Página desconhecida na conexão direta e queda no navegador: o motivo da página explica melhor.
        if (browser is Outcome.Failed && outcome.failure == SefazFailure.UNKNOWN_PAGE && SefazFallback.retry(browser.failure)) {
            return outcome
        }
        return browser
    }

    /** Link do QR com "|" e espaço codificados como o navegador faz. */
    internal fun encoded(url: String): String = url.replace("|", "%7C").replace(" ", "%20")

    /** Uma consulta pela conexão direta do app. */
    private suspend fun direct(qr: NfceQr): Outcome = withContext(Dispatchers.IO) {
        var url = NfceQrs.httpsUrl(qr.url)
        val cookies = LinkedHashMap<String, String>()
        var last: NfcePage? = null
        repeat(MAX_HOPS) {
            val html = try {
                get(url, cookies)
            } catch (e: SocketTimeoutException) {
                return@withContext failed(SefazFailure.TIMEOUT, qr)
            } catch (e: UnknownHostException) {
                return@withContext failed(SefazFailure.NO_INTERNET, qr)
            } catch (e: IOException) {
                return@withContext failed(SefazFailure.CONNECTION, qr, e.message ?: "erro de conexão")
            }
            val page = NfcePages.parse(html)
            if (page.items.isNotEmpty()) return@withContext Outcome.Found(page)
            last = page
            url = NfcePages.nextUrl(html, url) ?: return@withContext failed(SefazFallback.of(page.problem, qr.offline), qr)
        }
        failed(SefazFallback.of(last?.problem, qr.offline), qr)
    }

    private fun failed(f: SefazFailure, qr: NfceQr, detail: String? = null) =
        Outcome.Failed(SefazFallback.message(f, qr.state, detail), f)

    /** GET com redirecionamentos feitos à mão (o Android não segue de http para https) e cookies da sessão. */
    private fun get(start: String, cookies: MutableMap<String, String>): String {
        var url = start
        repeat(MAX_REDIRECTS) {
            val conn = (URL(encoded(url)).openConnection() as HttpURLConnection).apply {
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
