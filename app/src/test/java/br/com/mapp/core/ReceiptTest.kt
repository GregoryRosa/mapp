package br.com.mapp.core

import br.com.mapp.core.receipt.Receipt
import br.com.mapp.core.receipt.ReceiptCategory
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
        assertEquals("Gasolina Comum 10,52 L · Auto Posto Primavera", r.description)
    }

    @Test
    fun `cupom com desconto usa o total depois do desconto e lista os produtos`() {
        val r = ReceiptReader.readRows(padaria)
        assertEquals(16.0, r.total!!, 0.001)
        assertEquals("Padaria Pão Dourado", r.store)
        assertEquals(listOf("Cafe Expresso", "Pao de Queijo", "Agua Mineral"), r.items)
        assertNull(r.fuel)
        assertEquals(ReceiptCategory.FOOD, r.category)
        assertEquals(LocalTime.of(8, 15, 44), r.time)
        assertEquals("Cafe Expresso +2 itens · Padaria Pão Dourado", r.description)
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
        assertEquals("Diesel S10 40,00 L · Posto Estrada", r.description)
        val long = Receipt(store = "Loja ".repeat(30).trim())
        assertTrue(long.description!!.length <= ReceiptReader.MAX_DESCRIPTION)
    }
}
