package br.com.mapp.finance

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.view.View
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import br.com.mapp.core.receipt.NfcePage
import br.com.mapp.core.receipt.NfcePages
import br.com.mapp.core.receipt.NfceProblem
import br.com.mapp.core.receipt.NfceQr
import br.com.mapp.core.receipt.NfceQrs
import br.com.mapp.core.receipt.SefazFailure
import br.com.mapp.core.receipt.SefazFallback
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * **Plano B da consulta da SEFAZ** (correção de 12/12/2026): abre o link do QR Code numa WebView invisível — o
 * motor do Chrome do próprio celular. O firewall de algumas SEFAZ corta a conexão direta do app ("Connection
 * reset") e deixa passar um navegador; páginas de verificação montadas por script também passam. Nada aparece
 * na tela; vai só o link do QR, como na conexão direta (CLAUDE.md, regra 4); a WebView é destruída no fim.
 * O HTML vem pelo `evaluateJavascript` e passa pela mesma leitura (`NfcePages.parse`) e pelos mesmos saltos
 * (`NfcePages.nextUrl`: o iframe da SVRS no RS) da conexão direta.
 */
internal object SefazWebView {

    private const val TOTAL_MS = 45_000L
    private const val PAGE_MS = 20_000L
    /** Espera depois de a página carregar (consulta montada por script) e entre as releituras. */
    private const val SETTLE_MS = 1_500L
    private const val READS = 5
    private const val MAX_HOPS = 4
    private const val WIDTH = 1080
    private const val HEIGHT = 1920
    private const val HTML_JS = "(function(){var d=document.documentElement;return d?d.outerHTML:'';})()"

    /** null = o celular está sem WebView (desativada ou atualizando): fica o resultado da conexão direta. */
    suspend fun fetch(context: Context, qr: NfceQr): SefazFetcher.Outcome? = withContext(Dispatchers.Main) {
        val client = Client()
        val web = try {
            create(context, client)
        } catch (e: Exception) {
            return@withContext null
        }
        try {
            withTimeoutOrNull(TOTAL_MS) { browse(web, client, qr) } ?: failed(SefazFailure.TIMEOUT, qr)
        } finally {
            web.stopLoading()
            web.destroy()
        }
    }

    private suspend fun browse(web: WebView, client: Client, qr: NfceQr): SefazFetcher.Outcome {
        var url = NfceQrs.httpsUrl(qr.url)
        var last: NfcePage? = null
        repeat(MAX_HOPS) {
            client.load(web, SefazFetcher.encoded(url))?.let { error -> return failed(SefazFailure.CONNECTION, qr, error) }
            var next: String? = null
            for (i in 0 until READS) {
                delay(SETTLE_MS)
                // Navegação feita pela própria página (verificação do firewall) que falhou.
                client.error?.let { error -> return failed(SefazFailure.CONNECTION, qr, error) }
                val html = read(web) ?: continue
                val page = NfcePages.parse(html)
                if (page.items.isNotEmpty()) return SefazFetcher.Outcome.Found(page)
                last = page
                if (page.problem == NfceProblem.CAPTCHA) break
                next = NfcePages.nextUrl(html, web.url ?: url)
                if (next != null) break
            }
            url = next ?: return failed(SefazFallback.of(last?.problem, qr.offline), qr)
        }
        return failed(SefazFallback.of(last?.problem, qr.offline), qr)
    }

    private fun failed(f: SefazFailure, qr: NfceQr, detail: String? = null) =
        SefazFetcher.Outcome.Failed(SefazFallback.message(f, qr.state, detail, browser = true), f)

    /** HTML da página aberta agora (null = ainda vazia). */
    private suspend fun read(web: WebView): String? = suspendCancellableCoroutine { cont ->
        web.evaluateJavascript(HTML_JS) { result ->
            if (cont.isActive) cont.resume(SefazFallback.jsString(result)?.takeIf { it.isNotBlank() })
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(context: Context, client: Client): WebView =
        WebView(context.applicationContext).apply {
            settings.javaScriptEnabled = true // a consulta e as verificações dos firewalls são montadas por script
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = false // só o texto interessa: menos dados móveis
            settings.blockNetworkImage = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setGeolocationEnabled(false)
            // Sem o "; wv" que alguns firewalls usam para barrar WebView: igual ao Chrome do celular.
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = client
            // Fora da tela, mas com tamanho de celular (página que mede a janela não monta com 0×0).
            measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, WIDTH, HEIGHT)
        }

    private class Client : WebViewClient() {
        private var pending: CompletableDeferred<String?>? = null

        /** Erro da página principal desde o último [load] (null = nenhum). */
        var error: String? = null
            private set

        /** Abre [url] e espera carregar: null = abriu (ou demorou: segue e tenta ler assim mesmo), texto = erro. */
        suspend fun load(web: WebView, url: String): String? {
            val done = CompletableDeferred<String?>()
            pending = done
            error = null
            web.loadUrl(url)
            return withTimeoutOrNull(PAGE_MS) { done.await() }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            pending?.complete(null)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            val text = error.description?.toString()?.takeIf { it.isNotBlank() } ?: "erro ${error.errorCode}"
            fail(text)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel() // nunca aceitar certificado inválido
            fail("certificado do site recusado")
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            when (request.url.scheme?.lowercase()) {
                "https" -> false
                "http" -> {
                    // O Android bloqueia http: vai pelo https, como na conexão direta.
                    if (request.isForMainFrame) view.loadUrl(NfceQrs.httpsUrl(request.url.toString()))
                    true
                }
                else -> true // nada de abrir outro app (intent:, market:…)
            }

        private fun fail(text: String) {
            error = text
            pending?.complete(text)
        }
    }
}
