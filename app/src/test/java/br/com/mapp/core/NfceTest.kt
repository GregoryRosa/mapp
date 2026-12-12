package br.com.mapp.core

import br.com.mapp.core.receipt.NfcePages
import br.com.mapp.core.receipt.NfceProblem
import br.com.mapp.core.receipt.NfceQrs
import br.com.mapp.core.receipt.ReceiptCategory
import br.com.mapp.core.receipt.ReceiptReader
import br.com.mapp.core.receipt.SefazFailure
import br.com.mapp.core.receipt.SefazFallback
import br.com.mapp.core.receipt.TotalSource
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NfceTest {

    // Chave da nota real do dono (06/12/2026): RS, CNPJ 91.156.471/0067-75, série 215, nº 3511, contingência (9).
    private val key = "43261291156471006775652150000035119077557333"
    // Nota real de posto do RS (consulta da SVRS impressa).
    private val postoKey = "43240410759400000139650010019031411019086749"

    @Test
    fun `QR da nota em contingencia traz o dia e o valor total`() {
        val qr = NfceQrs.parse("https://www.sefaz.rs.gov.br/NFCE/NFCE-COM.aspx?p=$key|2|1|06|71.87|4a6f3c2e|1|9F8E7D6C5B")!!
        assertEquals(key, qr.key)
        assertEquals("2", qr.version)
        assertTrue(qr.offline)
        assertEquals(6, qr.day)
        assertEquals(71.87, qr.value!!, 0.001)
        assertEquals("RS", qr.state)
        assertEquals("91156471006775", qr.cnpj)
        assertEquals(3511L, qr.number)
    }

    @Test
    fun `QR online so tem a chave e outros formatos`() {
        val online = NfceQrs.parse("https://dfe-portal.svrs.rs.gov.br/Dfe/QrCodeNFce?p=$postoKey|2|1|1|0E609F05DCD87A994E53CBF")!!
        assertFalse(online.offline)
        assertNull(online.value)
        assertNull(online.day)
        // Barras codificadas no link.
        assertEquals(postoKey, NfceQrs.parse("https://x.gov.br/qrcode?p=$postoKey%7C2%7C1%7C1%7CABC")!!.key)
        // Versão 1 (antiga).
        val v1 = NfceQrs.parse("http://www.nfce.fazenda.sp.gov.br/qrcode?chNFe=$postoKey&nVersao=100&tpAmb=1&vNF=12.50&digVal=abc")!!
        assertEquals(12.5, v1.value!!, 0.001)
        assertEquals("100", v1.version)
        assertEquals("https://www.nfce.fazenda.sp.gov.br/qrcode", NfceQrs.httpsUrl("http://www.nfce.fazenda.sp.gov.br/qrcode"))
    }

    @Test
    fun `QR que nao e de nota fiscal ou com chave errada`() {
        assertNull(NfceQrs.parse("https://www.google.com/?q=1"))
        assertNull(NfceQrs.parse("PIX 00020126580014br.gov.bcb.pix"))
        val wrongDigit = key.dropLast(1) + "4"
        assertNull(NfceQrs.parse("https://www.sefaz.rs.gov.br/NFCE/NFCE-COM.aspx?p=$wrongDigit|2|1|1|ABC"))
        assertTrue(NfceQrs.validKey(key))
        assertTrue(NfceQrs.validKey(postoKey))
    }

    private fun item(n: Int, name: String, code: String, qty: String, unit: String, price: String, total: String) =
        """<tr id="Item + $n"><td valign="top"><span class="txtTit2">$name</span><span class="RCod">(C&oacute;digo: $code )</span><br />""" +
            """<span class="Rqtd"><strong>Qtde.:</strong>$qty</span><span class="RUN"><strong>UN: </strong>$unit</span>""" +
            """<span class="RvlUnit"><strong>Vl. Unit.:</strong>&nbsp;&nbsp;$price</span></td>""" +
            """<td align="right" valign="top" class="txtTit noWrap">Vl. Total<br /><span class="valor">$total</span></td></tr>"""

    // Página da consulta no leiaute nacional, com a compra da nota do dono.
    private val page = """
        <html><head><title>NFC-e</title><script>var x = "<div>nao encontrada</div>";</script></head><body>
        <div id="conteudo"><div class="txtCenter">
        <div id="u20" class="txtTopo">IMPORTADORA E EXPORTADORA DE CEREAIS SA</div>
        <div class="text">CNPJ:
        91.156.471/0067-75</div>
        <div class="text">AVENIDA ASSIS BRASIL, 4822, SALA 8, SAO SEBASTIAO, PORTO ALEGRE, RS</div></div>
        <table border="0" id="tabResult" data-filter="true">
        ${item(1, "ENERGETICO MONSTER 473ML PIPELIN PU LT", "7898938890045", "1", "UN", "8,79", "8,79")}
        ${item(2, "CHOCOLATE BIS XTRA LACTA 45G BRANCO", "7622210534576", "1", "UN", "5,45", "5,45")}
        ${item(3, "BISC BIS LACTA 100,8 G AO L", "7622210575975", "1", "UN", "7,69", "7,69")}
        ${item(4, "ENERGETICO MONSTER 473 ML TRADICIONAL", "70847022015", "6", "UN", "8,79", "52,74")}
        </table>
        <div id="totalNota" class="txtRight">
        <div id="linhaTotal"><label>Qtd. total de itens:</label><span class="totalNumb">4</span></div>
        <div id="linhaTotal"><label>Valor total R$:</label><span class="totalNumb">74,67</span></div>
        <div id="linhaTotal"><label>Descontos R$:</label><span class="totalNumb">2,80</span></div>
        <div id="linhaTotal" class="linhaShade"><label>Valor a pagar R$:</label><span class="totalNumb txtMax">71,87</span></div>
        <div id="linhaForma"><label>Forma de pagamento:</label><span class="totalNumb txtTitR">Valor pago R$:</span></div>
        <div id="linhaTotal"><label class="tx">Carteira Digital</label><span class="totalNumb">71,87</span></div>
        </div>
        <div data-role="collapsible"><h4>Informa&ccedil;&otilde;es gerais da Nota</h4><ul><li><strong>Modelo: </strong>65
        <strong>S&eacute;rie: </strong>215 <strong>N&uacute;mero: </strong>3511 <strong>Emiss&atilde;o: </strong>06/12/2026 17:25:10 - Via Consumidor</li></ul>
        <h4>Chave de acesso</h4><ul><li><strong>Chave de acesso:</strong><br><span class="chave">4326 1291 1564 7100 6775 6521 5000 0035 1190 7755 7333</span></li></ul></div>
        </div></body></html>
    """.trimIndent()

    @Test
    fun `pagina da SEFAZ da os produtos e os totais exatos`() {
        val p = NfcePages.parse(page)
        assertNull(p.problem)
        assertEquals("IMPORTADORA E EXPORTADORA DE CEREAIS SA", p.store)
        assertEquals("91.156.471/0067-75", p.cnpj)
        assertEquals(4, p.items.size)
        assertEquals("ENERGETICO MONSTER 473ML PIPELIN PU LT", p.items[0].name)
        assertEquals("7898938890045", p.items[0].code)
        assertEquals("BISC BIS LACTA 100,8 G AO L", p.items[2].name)
        assertEquals(6.0, p.items[3].quantity!!, 0.0)
        assertEquals("UN", p.items[3].unit)
        assertEquals(8.79, p.items[3].unitPrice!!, 0.001)
        assertEquals(52.74, p.items[3].total!!, 0.001)
        assertEquals(4, p.itemCount)
        assertEquals(74.67, p.gross!!, 0.001)
        assertEquals(2.80, p.discount!!, 0.001)
        assertEquals(71.87, p.toPay!!, 0.001)
        assertEquals(LocalDateTime.of(2026, 12, 6, 17, 25, 10), p.emitted)
        assertEquals(key, p.key)
    }

    @Test
    fun `nota da SEFAZ com os descontos de cada produto lidos na foto`() {
        val photo = ReceiptReader.readRows(
            listOf(
                "CODIGO DESCRICAO QTDE UN VL UNIT VL TOTAL",
                "001 7898938890045 ENERGETICO NONSTER 473ML PIPELIN PU LT", "1UN 8,79 8,79",
                "DESCONTO -4,55% R$ -0,40 8,39",
                "002 7622210534576 CHOCOLATE BIS XTRA LACTA 45G BRANCO", "1UN 5,45 5,45",
                "003 7622210575975 BISC BIS LACTA 100,8 G AO L 1UN 7,69 7,69",
                "004 70847022015 ENERGETICO MONSTER 473 ML TRADICIONAL", "6UN 8,79 52,74",
                "DESCONTO -4,55% R$ -2,40 50,34",
                "Qtde. Total de Itens 4", "Valor a Pagar R$ 71,87",
            ),
        )
        val r = ReceiptReader.fromSefaz(NfcePages.parse(page), photo)
        assertEquals(TotalSource.SEFAZ, r.totalSource)
        assertEquals(71.87, r.total!!, 0.001)
        assertEquals(listOf(8.39, 5.45, 7.69, 50.34), r.items.map { it.paid })
        assertEquals(6, r.items[3].quantity)
        assertTrue(r.itemsMatch)
        assertEquals(0.0, r.spreadDiscount, 0.0)
        assertEquals(ReceiptCategory.FOOD, r.category)
        assertEquals(
            "Importadora e Exportadora de Cereais\n" +
                "Energético Monster 473ml Pipelin Pu Lt: R$ 8,39\n" +
                "Chocolate Bis Xtra Lacta 45g Branco: R$ 5,45\n" +
                "Biscoito Bis Lacta 100,8 g ao L: R$ 7,69\n" +
                "6× Energético Monster 473 ml Tradicional: R$ 50,34",
            r.description,
        )
    }

    @Test
    fun `sem a foto o desconto da nota e dividido pelo valor de cada produto`() {
        val r = ReceiptReader.fromSefaz(NfcePages.parse(page))
        assertEquals(2.80, r.spreadDiscount, 0.001)
        assertEquals(listOf(8.46, 5.25, 7.40, 50.76), r.items.map { it.paid })
        assertTrue(r.itemsMatch)
    }

    @Test
    fun `nota de posto da SEFAZ com litros`() {
        val html = """
            <div class="txtTopo">AUTOMOTIVO MOINHOS DE VENTO LTDA</div><div class="text">CNPJ: 10.759.400/0001-39</div>
            <table id="tabResult">${item(1, "GASOLINA COMUM Bico 32", "2", "39,041", "L", "5,89", "229,95")}</table>
            <div id="linhaTotal"><label>Qtd. total de itens:</label><span class="totalNumb">1</span></div>
            <div id="linhaTotal" class="linhaShade"><label>Valor a pagar R$:</label><span class="totalNumb txtMax">229,95</span></div>
        """.trimIndent()
        val r = ReceiptReader.fromSefaz(NfcePages.parse(html))
        assertEquals("Gasolina Comum", r.fuel)
        assertEquals(39.041, r.liters!!, 0.0001)
        assertEquals(ReceiptCategory.FUEL, r.category)
        assertNull(r.items.single().quantity)
        assertEquals("Automotivo Moinhos de Vento\nGasolina Comum 39,04 L: R$ 229,95", r.description)
    }

    @Test
    fun `pagina que so redireciona para a consulta`() {
        val rs = """<html><body><iframe width="0" src="https://ads.exemplo.com/banner"></iframe>
            <iframe id="frm" src="https://dfe-portal.svrs.rs.gov.br/Dfe/QrCodeNFce?p=$key|2|1|06|71.87|ab|1|CD"></iframe></body></html>"""
        assertEquals("https://dfe-portal.svrs.rs.gov.br/Dfe/QrCodeNFce?p=$key|2|1|06|71.87|ab|1|CD", NfcePages.nextUrl(rs, "https://www.sefaz.rs.gov.br/NFCE/NFCE-COM.aspx?p=x"))
        val relative = """<script>window.location.href = '/Dfe/QrCodeNFce?p=$key&amp;x=1';</script>"""
        assertEquals("https://dfe-portal.svrs.rs.gov.br/Dfe/QrCodeNFce?p=$key&x=1", NfcePages.nextUrl(relative, "https://dfe-portal.svrs.rs.gov.br/NFCE/inicio"))
        assertNull(NfcePages.nextUrl("<html><body>nada</body></html>", "https://x.gov.br"))
    }

    @Test
    fun `pagina sem a nota diz o motivo`() {
        val pending = NfcePages.parse("<html><body><h2>NFC-e n&atilde;o encontrada na base de dados da SEFAZ.</h2></body></html>")
        assertTrue(pending.items.isEmpty())
        assertEquals(NfceProblem.NOT_FOUND, pending.problem)
        assertEquals(NfceProblem.CAPTCHA, NfcePages.parse("<form><div class='g-recaptcha'></div>Digite o captcha</form>").problem)
        assertEquals(NfceProblem.UNKNOWN, NfcePages.parse("<html><body>Bem-vindo</body></html>").problem)
    }

    @Test
    fun `valor do QR Code vale mais que o lido na foto`() {
        val rows = listOf("MERCADO X", "001 789123 AGUA MINERAL 1UN 3,50 3,50", "TOTAL R$ 3,30")
        val r = ReceiptReader.readRows(rows, knownTotal = 3.50)
        assertEquals(3.50, r.total!!, 0.001)
        assertEquals(TotalSource.QR_CODE, r.totalSource)
        assertTrue(r.itemsMatch)
    }

    @Test
    fun `texto da pagina com acentos codificados`() {
        assertEquals("ÁGUA ç ã", NfcePages.decodeEntities("&Aacute;GUA &#231; &#xe3;"))
        assertEquals(listOf("a", "b c"), NfcePages.pieces("<p>a</p><!-- x --><style>.y{}</style><b>b&nbsp; c</b>"))
        assertNotNull(NfcePages.number("1.234,56"))
        assertEquals(1234.56, NfcePages.number("1.234,56")!!, 0.001)
        assertEquals(39.041, NfcePages.number("39,041")!!, 0.0001)
    }

    // Plano B da consulta (12/12/2026): "o site da SEFAZ não abriu (Connection reset)".
    @Test
    fun `queda da conexao tenta de novo e pelo navegador`() {
        assertTrue(SefazFallback.retry(SefazFailure.CONNECTION))
        assertTrue(SefazFallback.browser(SefazFailure.CONNECTION))
        assertTrue(SefazFallback.retry(SefazFailure.TIMEOUT))
        assertTrue(SefazFallback.browser(SefazFailure.TIMEOUT))
        // Página que o MApp não lê pode ser a verificação do firewall: só o navegador ajuda.
        assertFalse(SefazFallback.retry(SefazFailure.UNKNOWN_PAGE))
        assertTrue(SefazFallback.browser(SefazFailure.UNKNOWN_PAGE))
        // Sem internet, captcha, nota não encontrada ou em contingência: nada muda tentando de novo.
        for (f in listOf(SefazFailure.NO_INTERNET, SefazFailure.CAPTCHA, SefazFailure.NOT_FOUND, SefazFailure.OFFLINE_PENDING)) {
            assertFalse(SefazFallback.retry(f))
            assertFalse(SefazFallback.browser(f))
        }
    }

    @Test
    fun `pagina sem produtos vira o motivo certo`() {
        assertEquals(SefazFailure.CAPTCHA, SefazFallback.of(NfceProblem.CAPTCHA, offline = true))
        assertEquals(SefazFailure.OFFLINE_PENDING, SefazFallback.of(NfceProblem.NOT_FOUND, offline = true))
        assertEquals(SefazFailure.NOT_FOUND, SefazFallback.of(NfceProblem.NOT_FOUND, offline = false))
        assertEquals(SefazFailure.UNKNOWN_PAGE, SefazFallback.of(null, offline = false))
        assertEquals(SefazFailure.UNKNOWN_PAGE, SefazFallback.of(NfceProblem.UNKNOWN, offline = false))
    }

    @Test
    fun `motivos da consulta em portugues`() {
        assertEquals(
            "o site da SEFAZ não abriu (Connection reset)",
            SefazFallback.message(SefazFailure.CONNECTION, "RS", "Connection reset"),
        )
        assertEquals(
            "o site da SEFAZ não abriu nem pelo navegador (net::ERR_CONNECTION_RESET)",
            SefazFallback.message(SefazFailure.CONNECTION, "RS", "net::ERR_CONNECTION_RESET", browser = true),
        )
        assertEquals("a SEFAZ RS pediu a verificação de \"não sou um robô\"", SefazFallback.message(SefazFailure.CAPTCHA, "RS"))
        assertEquals(
            "a página da SEFAZ veio num formato que o MApp ainda não lê",
            SefazFallback.message(SefazFailure.UNKNOWN_PAGE, null),
        )
        assertEquals(
            "a SEFAZ demorou demais para responder, nem pelo navegador",
            SefazFallback.message(SefazFailure.TIMEOUT, "SP", browser = true),
        )
    }

    @Test
    fun `html devolvido pela WebView volta a ser texto`() {
        val raw = "\"<html lang=\\\"pt-BR\\\">\\u003Cb>Valor a pagar R$:\\n25,35</b>\\t\\\\ \\/</html>\""
        assertEquals("<html lang=\"pt-BR\"><b>Valor a pagar R$:\n25,35</b>\t\\ /</html>", SefazFallback.jsString(raw))
        assertEquals("", SefazFallback.jsString("\"\""))
        assertNull(SefazFallback.jsString("null"))
        assertNull(SefazFallback.jsString(null))
        assertNull(SefazFallback.jsString("42"))
        // Escape de unicode quebrado fica como veio, sem travar.
        assertEquals("u12", SefazFallback.jsString("\"\\u12\""))
    }
}
