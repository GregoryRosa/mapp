package br.com.mapp.core.receipt

/** Por que a consulta da SEFAZ não deu a nota — decide se vale tentar de novo e pelo navegador. */
enum class SefazFailure {
    /** Celular sem internet (o nome do site não resolveu). */
    NO_INTERNET,
    /** A SEFAZ não respondeu no tempo. */
    TIMEOUT,
    /** A conexão caiu ou foi recusada no meio ("Connection reset", HTTP 403/5xx…) — típico de firewall. */
    CONNECTION,
    /** A página pediu "não sou um robô". */
    CAPTCHA,
    /** A SEFAZ disse que a nota não existe. */
    NOT_FOUND,
    /** Nota emitida em contingência que a loja ainda não enviou. */
    OFFLINE_PENDING,
    /** Página num formato que o MApp não lê — pode ser a página de verificação de um firewall. */
    UNKNOWN_PAGE,
}

/**
 * **Plano B da consulta da SEFAZ pelo QR Code** (correção de 12/12/2026: "o site da SEFAZ não abriu (Connection
 * reset)" — o firewall de algumas SEFAZ corta a conexão direta do app). Conexão direta → **uma nova tentativa**
 * depois de [RETRY_DELAY_MS] se a falha for passageira ([retry]) → **navegador invisível** ([browser]: WebView,
 * o motor do Chrome do celular), que passa pelo firewall e pelas páginas de verificação feitas em script.
 */
object SefazFallback {

    const val RETRY_DELAY_MS = 1_500L

    /** Vale repetir a conexão direta? Só queda ou demora — página lida não muda na 2ª vez. */
    fun retry(f: SefazFailure): Boolean = f == SefazFailure.TIMEOUT || f == SefazFailure.CONNECTION

    /** Vale tentar pelo navegador? Queda, demora ou página desconhecida (verificação do firewall). */
    fun browser(f: SefazFailure): Boolean = retry(f) || f == SefazFailure.UNKNOWN_PAGE

    /** Página aberta sem produtos → a falha (captcha, contingência, nota não encontrada ou formato desconhecido). */
    fun of(problem: NfceProblem?, offline: Boolean): SefazFailure = when {
        problem == NfceProblem.CAPTCHA -> SefazFailure.CAPTCHA
        offline -> SefazFailure.OFFLINE_PENDING
        problem == NfceProblem.NOT_FOUND -> SefazFailure.NOT_FOUND
        else -> SefazFailure.UNKNOWN_PAGE
    }

    /** Motivo em pt-BR para "QR Code lido, mas …". [browser] = já tentou também pelo navegador. */
    fun message(f: SefazFailure, state: String?, detail: String? = null, browser: Boolean = false): String {
        val sefaz = listOfNotNull("SEFAZ", state?.trim()?.takeIf { it.isNotEmpty() }).joinToString(" ")
        val extra = detail?.trim()?.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
        return when (f) {
            SefazFailure.NO_INTERNET -> "sem internet para consultar a SEFAZ"
            SefazFailure.TIMEOUT -> "a SEFAZ demorou demais para responder" + (if (browser) ", nem pelo navegador" else "")
            SefazFailure.CONNECTION -> "o site da SEFAZ não abriu" + (if (browser) " nem pelo navegador" else "") + extra
            SefazFailure.CAPTCHA -> "a $sefaz pediu a verificação de \"não sou um robô\""
            SefazFailure.OFFLINE_PENDING -> "a SEFAZ ainda não tem esta nota (foi emitida em contingência; a loja envia em até 24 h)"
            SefazFailure.NOT_FOUND -> "a SEFAZ não encontrou a nota"
            SefazFailure.UNKNOWN_PAGE -> "a página da $sefaz veio num formato que o MApp ainda não lê"
        }
    }

    /**
     * Texto devolvido pelo `evaluateJavascript` da WebView — uma string em JSON, com aspas e escapes
     * (`"<html lang=\"pt\"><b>…"`) — de volta ao texto. null = não era texto (`null`, número, vazio).
     */
    fun jsString(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.length < 2 || s.first() != '"' || s.last() != '"') return null
        val end = s.length - 1
        val out = StringBuilder(end)
        var i = 1
        while (i < end) {
            val c = s[i]
            if (c != '\\' || i + 1 >= end) {
                out.append(c)
                i++
                continue
            }
            when (val e = s[i + 1]) {
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'u' -> {
                    val code = if (i + 6 <= end) s.substring(i + 2, i + 6).toIntOrNull(16) else null
                    if (code != null) {
                        out.append(code.toChar())
                        i += 6
                        continue
                    }
                    out.append(e)
                }
                else -> out.append(e) // \" \\ \/
            }
            i += 2
        }
        return out.toString()
    }
}
