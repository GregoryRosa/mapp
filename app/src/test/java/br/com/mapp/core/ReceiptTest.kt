package br.com.mapp.core

import br.com.mapp.core.receipt.Receipt
import br.com.mapp.core.receipt.ReceiptCategory
import br.com.mapp.core.receipt.ReceiptItem
import br.com.mapp.core.receipt.ReceiptLine
import br.com.mapp.core.receipt.ReceiptReader
import br.com.mapp.core.receipt.TotalSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptTest {

    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    // NFC-e de posto: desconto zero, forma de pagamento e tributos com valor (não são o total).
    private val posto = listOf(
        "AUTO POSTO PRIMAVERA LTDA",
        "CNPJ: 12.345.678/0001-90 IE: 123.456.789.110",
        "AV. BRASIL, 1500 - CENTRO - SÃO PAULO - SP",
        "Documento Auxiliar da Nota Fiscal de Consumidor Eletrônica",
        "Código Descrição Qtde UN Vl Unit Vl Total",
        "000001 GASOLINA C COMUM 10,523 L x 5,890 61,98",
        "Qtd. total de itens 1",
        "Valor total R$ 61,98",
        "Desconto R$ 0,00",
        "Valor a pagar R$ 61,98",
        "FORMA PAGAMENTO VALOR PAGO R$",
        "Cartão de Débito 61,98",
        "Tributos Totais Incidentes (Lei Federal 12.741/2012) R$ 18,20",
        "NFC-e nº 123456 Série 001 Emissão 05/12/2026 14:32:10",
    )

    // Cupom do SAT de padaria: desconto, troco e o "total bruto" antes do total de verdade.
    private val padaria = listOf(
        "PADARIA PÃO DOURADO ME",
        "CNPJ 98.765.432/0001-10",
        "RUA DAS FLORES, 45",
        "CUPOM FISCAL ELETRÔNICO - SAT",
        "#|COD|DESC|QTD|UN|VL UN R$|(VL TR R$)*|VL ITEM R$",
        "001 7891000 CAFE EXPRESSO 1 UN 6,50 6,50",
        "002 7892000 PAO DE QUEIJO 2 UN 4,00 8,00",
        "003 7893000 AGUA MINERAL 500ML 1 UN 3,50 3,50",
        "Total bruto de itens 18,00",
        "Desconto sobre subtotal -2,00",
        "TOTAL R$ 16,00",
        "Dinheiro 20,00",
        "Troco R$ 4,00",
        "06/12/2026 - 08:15:44",
    )

    // Comprovante da maquininha de cartão.
    private val maquininha = listOf(
        "VIA CLIENTE",
        "LAVA JATO BRILHO",
        "CNPJ: 11.222.333/0001-44",
        "CREDITO A VISTA",
        "VISA ************1234",
        "VALOR APROVADO R$ 40,00",
        "06/12/26 10:02",
    )

    @Test
    fun `nota de posto da o total a pagar, o combustivel e os litros`() {
        val r = ReceiptReader.readRows(posto)
        assertEquals(61.98, r.total!!, 0.001)
        assertEquals(TotalSource.LABELED, r.totalSource)
        assertEquals("Auto Posto Primavera", r.store)
        assertEquals("Gasolina Comum", r.fuel)
        assertEquals(10.523, r.liters!!, 0.0001)
        assertEquals(ReceiptCategory.FUEL, r.category)
        assertEquals(LocalDate.of(2026, 12, 5), r.date)
        assertEquals(LocalTime.of(14, 32, 10), r.time)
        assertEquals("Auto Posto Primavera\nGasolina Comum 10,52 L: R$ 61,98", r.description)
        assertTrue(r.itemsMatch)
    }

    @Test
    fun `cupom com desconto usa o total depois do desconto e lista os produtos`() {
        val r = ReceiptReader.readRows(padaria)
        assertEquals(16.0, r.total!!, 0.001)
        assertEquals("Padaria Pão Dourado", r.store)
        assertEquals(listOf("Café Expresso", "Pão de Queijo", "Água Mineral"), r.items.map { it.name })
        assertEquals(2, r.items[1].quantity)
        assertNull(r.fuel)
        assertEquals(ReceiptCategory.FOOD, r.category)
        assertEquals(LocalTime.of(8, 15, 44), r.time)
        // Desconto de R$ 2,00 sobre o subtotal dividido pelo valor de cada produto: a soma fecha com o total.
        assertEquals(2.0, r.spreadDiscount, 0.001)
        assertEquals(listOf(5.78, 7.11, 3.11), r.items.map { it.paid })
        assertTrue(r.itemsMatch)
        assertEquals(
            "Padaria Pão Dourado\nCafé Expresso: R$ 5,78\n2× Pão de Queijo: R$ 7,11\nÁgua Mineral: R$ 3,11",
            r.description,
        )
    }

    @Test
    fun `comprovante da maquininha pula a via do cliente e le o valor aprovado`() {
        val r = ReceiptReader.readRows(maquininha)
        assertEquals(40.0, r.total!!, 0.001)
        assertEquals("Lava Jato Brilho", r.store)
        assertEquals(ReceiptCategory.WASH, r.category)
        assertEquals(LocalDate.of(2026, 12, 6), r.date)
        assertEquals(LocalTime.of(10, 2), r.time)
        assertEquals("Lava Jato Brilho", r.description)
    }

    @Test
    fun `rotulo mal lido pelo OCR ainda vale e a oficina vira manutencao`() {
        val r = ReceiptReader.readRows(
            listOf(
                "OFICINA MECANICA DO ZE",
                "CNPJ 22.333.444/0001-55",
                "Troca de oleo e filtro 150,00",
                "Mao de obra 30,00",
                "VALOR TOTA1: R$ 180,00",
            ),
        )
        assertEquals(180.0, r.total!!, 0.001)
        assertEquals(TotalSource.LABELED, r.totalSource)
        assertEquals(ReceiptCategory.MAINTENANCE, r.category)
        assertEquals("Oficina Mecanica do Ze", r.store)
    }

    @Test
    fun `valor sozinho na linha de baixo do rotulo`() {
        val r = ReceiptReader.readRows(listOf("MERCADO BOM PRECO", "TOTAL R$", "R$ 27,90", "Troco 2,10"))
        assertEquals(27.9, r.total!!, 0.001)
    }

    @Test
    fun `sem rotulo usa o maior valor e avisa que e palpite`() {
        val r = ReceiptReader.readRows(listOf("Lojinha Central", "Item A 3,00", "Item B 7,50", "Troco 12,50"))
        assertEquals(7.5, r.total!!, 0.001)
        assertEquals(TotalSource.LARGEST, r.totalSource)
    }

    @Test
    fun `foto sem valor nenhum`() {
        val r = ReceiptReader.readRows(listOf("Obrigado pela preferência", "Volte sempre"))
        assertNull(r.total)
        assertNull(r.totalSource)
        assertTrue(r.hasText)
        assertFalse(ReceiptReader.readRows(emptyList()).hasText)
    }

    @Test
    fun `dinheiro ignora CNPJ, CPF, litros, datas e porcentagem`() {
        assertEquals(listOf(1234.56), ReceiptReader.money("Total R$ 1.234,56"))
        assertEquals(listOf(52.8), ReceiptReader.money("TOTAL R$52.80"))
        assertEquals(emptyList<Double>(), ReceiptReader.money("CNPJ 12.345.678/0001-90 CPF 123.456.789-00"))
        assertEquals(listOf(61.98), ReceiptReader.money("10,523 L x 5,890 61,98"))
        assertEquals(emptyList<Double>(), ReceiptReader.money("Emissão 06.12.2026 aliquota 3,50%"))
    }

    @Test
    fun `foto torta junta o rotulo com o valor da mesma linha`() {
        // Linhas descendo 4% para a direita: o valor do "Valor total" fica na altura do "Desconto".
        val angle = Math.toDegrees(Math.atan2(40.0, 1000.0)).toFloat()
        val lines = listOf(
            ReceiptLine("Valor total R$", 0, 100, 300, 132, angle),
            ReceiptLine("61,98", 900, 136, 1000, 160, angle),
            ReceiptLine("Desconto R$", 0, 140, 300, 172, angle),
            ReceiptLine("0,00", 900, 176, 1000, 200, angle),
        )
        assertEquals(listOf("Valor total R$ 61,98", "Desconto R$ 0,00"), ReceiptReader.rows(lines))
        assertEquals(61.98, ReceiptReader.read(lines).total!!, 0.001)
    }

    @Test
    fun `colunas separadas pelo OCR voltam a ser uma linha`() {
        val lines = listOf(
            ReceiptLine("TOTAL", 10, 500, 120, 530),
            ReceiptLine("AUTO POSTO SOL", 10, 20, 400, 50),
            ReceiptLine("R$ 75,00", 600, 502, 760, 528),
        )
        assertEquals(listOf("AUTO POSTO SOL", "TOTAL R$ 75,00"), ReceiptReader.rows(lines))
        val r = ReceiptReader.read(lines)
        assertEquals(75.0, r.total!!, 0.001)
        assertEquals(ReceiptCategory.FUEL, r.category)
    }

    @Test
    fun `data da nota so vale se for recente e nao for do futuro`() {
        val now = at(2026, 12, 6, 15, 0)
        val r = Receipt(date = LocalDate.of(2026, 12, 5), time = LocalTime.of(14, 32))
        assertEquals(at(2026, 12, 5, 14, 32), ReceiptReader.whenOf(r, now, zone))
        // Sem hora: meio-dia do dia da nota.
        assertEquals(at(2026, 12, 4, 12, 0), ReceiptReader.whenOf(Receipt(date = LocalDate.of(2026, 12, 4)), now, zone))
        // Hoje sem hora: fica o horário de agora.
        assertNull(ReceiptReader.whenOf(Receipt(date = LocalDate.of(2026, 12, 6)), now, zone))
        // Futuro (data mal lida) e antiga demais: não vale.
        assertNull(ReceiptReader.whenOf(Receipt(date = LocalDate.of(2026, 12, 8)), now, zone))
        assertNull(ReceiptReader.whenOf(Receipt(date = LocalDate.of(2026, 9, 1)), now, zone))
        assertNull(ReceiptReader.whenOf(Receipt(), now, zone))
    }

    @Test
    fun `descricao com diesel e corte no tamanho maximo`() {
        val r = ReceiptReader.readRows(listOf("POSTO ESTRADA", "1 7890 OLEO DIESEL S10 40,000 L 6,10 244,00", "TOTAL 244,00"))
        assertEquals("Diesel S10", r.fuel)
        assertEquals(40.0, r.liters!!, 0.001)
        assertEquals("Posto Estrada\nDiesel S10 40,00 L: R$ 244,00", r.description)
        // 40 L não vira "40×": quantidade só com unidade de contagem.
        assertNull(r.items.single().quantity)
        val long = Receipt(store = "Loja", items = List(40) { ReceiptItem("Produto muito comprido número $it", paid = 1.0) })
        assertTrue(long.description!!.length <= ReceiptReader.MAX_DESCRIPTION + 2)
    }

    // Nota real do dono (06/12/2026), com os erros do OCR na fonte em negrito: M lido como N.
    private val zaffari = listOf(
        "CNPJ do Emitente 91.156.471/0067-75",
        "INPORTADORA E EXPORTADORA DE CEREAIS SA",
        "AVENIDA ASSIS BRASIL, 4822, SALA 8, SAO SEBASTIAO - PORTO",
        "ALEGRE-RS, FONE (51)37148100",
        "Documento Auxiliar da Nota Fiscal de Consumidor Eletronica",
        "06/12/26 17:23:42 LJ 00063 PDV 015 DOC 7008 OP INGRIDI BEATRIS M",
        "ENITIDA EN CONTINGENCIA",
        "Pendente de autorizacao",
        "CODIGO DESCRICAO QTDE UN VL UNIT VL TOTAL",
        "001 7898938890045 ENERGETICO NONSTER 473ML PIPELIN PU LT",
        "1UN 8,79 8,79",
        "DESCONTO -4,55% R$ -0,40 8,39",
        "002 7622210534576 CHOCOLATE BIS XTRA LACTA 45G BRANCO",
        "1UN 5,45 5,45",
        "003 7622210575975 BISC BIS LACTA 100,8 G AO L 1UN 7,69 7,69",
        "004 70847022015 ENERGETICO MONSTER 473 ML TRADICIONAL",
        "6UN 8,79 52,74",
        "DESCONTO -4,55% R$ -2,40 50,34",
        "Qtde. Total de Itens 4",
        "Valor a Pagar R$ 71,87",
        "FORMA PAGAMENTO VALOR PAGO",
        "CARTEIRA DIGITAL 71,87",
        "Total de Descontos:2,80",
        "PIX PIX",
        "COMPRA CARTEIRA DIGITAL",
        "VAL: R$ 71,87",
        "DOC:000868051551 E: 091156471006775",
        "Consulte pela Chave de Acesso em",
        "www.sefaz.rs.gov.br/nfce/consulta",
        "4326 1291 5647 1006 7756 5215 0000 0035 1190 7755 7333",
        "CONSUMIDOR - CPF 019.883.050-55",
        "NFC-e n. 000003511 Serie 215 06/12/2026 17:25:10",
        "Via Consumidor",
    )

    @Test
    fun `nota real lista cada produto com o preco depois do desconto e corrige o M lido como N`() {
        val r = ReceiptReader.readRows(zaffari)
        assertEquals(71.87, r.total!!, 0.001)
        assertEquals("Importadora e Exportadora de Cereais", r.store)
        assertEquals(
            listOf(
                ReceiptItem("Energético Monster 473ml Pipelin Pu Lt", null, 8.79, 0.40, 8.39),
                ReceiptItem("Chocolate Bis Xtra Lacta 45g Branco", null, 5.45, 0.0, 5.45),
                ReceiptItem("Biscoito Bis Lacta 100,8 g ao L", null, 7.69, 0.0, 7.69),
                ReceiptItem("Energético Monster 473 ml Tradicional", 6, 52.74, 2.40, 50.34),
            ),
            r.items,
        )
        assertTrue(r.itemsMatch)
        assertEquals(0.0, r.spreadDiscount, 0.0)
        assertEquals(ReceiptCategory.FOOD, r.category)
        assertEquals(LocalTime.of(17, 23, 42), r.time)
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
    fun `porcentagem do desconto mal lida nao vira o desconto`() {
        // OCR leu "%" como "X": o par que soma o preço do produto (0,40 + 8,39 = 8,79) continua valendo.
        val rows = zaffari.map { if (it.startsWith("DESCONTO -4,55% R$ -0,40")) "DESCONTO -4,55X R$ -0,40 8,39" else it }
        assertEquals(8.39, ReceiptReader.readRows(rows).items.first().paid!!, 0.001)
    }

    @Test
    fun `soma dos itens diferente do total avisa`() {
        // Preço do chocolate mal lido (5,45 → 3,45): sem desconto que explique, nada é dividido.
        val rows = zaffari.map { it.replace("1UN 5,45 5,45", "1UN 3,45 3,45") }
        val r = ReceiptReader.readRows(rows)
        assertFalse(r.itemsMatch)
        assertEquals(69.87, r.itemsSum!!, 0.001)
        assertEquals(0.0, r.spreadDiscount, 0.0)
    }

    @Test
    fun `letras trocadas pelo OCR`() {
        assertEquals("Monster", ReceiptReader.fixWord("NONSTER"))
        assertEquals("Importadora", ReceiptReader.fixWord("INPORTADORA"))
        assertEquals("Energético", ReceiptReader.fixWord("ENERGETICO"))
        assertEquals("Biscoito", ReceiptReader.fixWord("BISC"))
        // "rn" lido no lugar de "m".
        assertEquals("Lanche", ReceiptReader.fixWord("LANCHE"))
        assertEquals("Comum", ReceiptReader.fixWord("CORNUM"))
        // Palavra desconhecida só ganha a primeira maiúscula (sem chute).
        assertEquals("Pipelin", ReceiptReader.fixWord("PIPELIN"))
        assertEquals("Jose", ReceiptReader.fixWord("JOSE"))
        assertEquals("473ml", ReceiptReader.prettyName("473ML"))
        assertEquals("Água Mineral 500ml com Gás", ReceiptReader.prettyName("AGUA MINERAL 500ML C/ GAS"))
    }
}
