package br.com.mapp.core.calendar

import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.repo.OfferRecord
import br.com.mapp.core.shift.PeriodMath
import br.com.mapp.core.shift.Shift
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Ganho de um dia rodado. [profit] = bruto − desgaste dos km, **antes** dos custos fixos e dos gastos
 * lançados: num dia muito bom o MApp usa o que sobra para abater as contas do mês, e uma troca de pneu
 * lançada no feriado não quer dizer que o feriado foi ruim.
 */
data class DayEarning(val date: LocalDate, val gross: Double, val profit: Double)

/**
 * Diário de ganhos, guardado por anos (datas comemorativas e [MonthRevenue]). O histórico de jornadas só tem as últimas 400 e não alcança o mesmo
 * feriado de anos anteriores. [frozenBefore] = dias antes deste não são mais refeitos (as jornadas deles já
 * podem ter saído do histórico); null = tudo ainda é refeito.
 */
data class DayBook(
    val days: Map<LocalDate, DayEarning> = emptyMap(),
    val frozenBefore: LocalDate? = null,
) {
    fun encode(): String = buildString {
        append("v1|").append(frozenBefore ?: "")
        days.values.sortedBy { it.date }.forEach {
            append('\n').append(it.date).append(',').append(cents(it.gross)).append(',').append(cents(it.profit))
        }
    }

    private fun cents(v: Double): Long = Math.round(v * 100)

    companion object {
        /** Lê o que [encode] gravou; linha estragada é pulada. */
        fun decode(text: String?): DayBook {
            val lines = text?.split('\n') ?: return DayBook()
            if (!lines[0].startsWith("v1|")) return DayBook()
            val frozen = runCatching { LocalDate.parse(lines[0].substringAfter('|')) }.getOrNull()
            val days = lines.drop(1).mapNotNull { line ->
                val p = line.split(',')
                runCatching { DayEarning(LocalDate.parse(p[0]), p[1].toLong() / 100.0, p[2].toLong() / 100.0) }.getOrNull()
            }
            return DayBook(days.associateBy { it.date }, frozen)
        }
    }
}

object DayLedger {
    /**
     * Dias rodados antes de [before], pela mesma conta das telas ([PeriodMath.totals]): jornadas que começaram
     * no dia, corridas aceitas fora de jornada e ganhos lançados.
     */
    fun build(
        current: Shift?,
        history: List<Shift>,
        offers: List<OfferRecord>,
        entries: List<FinanceEntry>,
        costPerKm: Double,
        before: LocalDate,
        now: Long,
        zone: ZoneId,
    ): Map<LocalDate, DayEarning> {
        fun dateOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val offersBy = offers.groupBy { dateOf(it.evaluated.raw.capturedAt) }
        val incomeBy = entries.filter { it.kind == EntryKind.INCOME }.groupBy { dateOf(it.atMillis) }
        val shiftsBy = history.groupBy { dateOf(it.startedAt) }
        return (offersBy.keys + incomeBy.keys + shiftsBy.keys).filter { it < before }.mapNotNull { d ->
            val from = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            // As jornadas vizinhas dizem quais corridas do dia já foram contadas nelas (virada da meia-noite).
            val near = (-2L..1L).flatMap { shiftsBy[d.plusDays(it)].orEmpty() }
            val t = PeriodMath.totals(
                from, to, current, near, offersBy[d].orEmpty(), incomeBy[d].orEmpty(), costPerKm, now, zone = zone,
            )
            if (t.gross > 0) DayEarning(d, t.gross, t.gross - (t.carCost - t.fixedCost)) else null
        }.associateBy { it.date }
    }

    /**
     * Junta o diário guardado com os dias refeitos agora ([fresh]). Com o histórico de jornadas cheio
     * ([historyMax]), os dias até a jornada mais antiga ficam congelados: vale o que já estava guardado.
     */
    fun merge(book: DayBook, fresh: Map<LocalDate, DayEarning>, history: List<Shift>, historyMax: Int, zone: ZoneId): DayBook {
        val full = if (history.size < historyMax) null else {
            // O dia da jornada mais antiga pode ter perdido outra jornada: também congela.
            Instant.ofEpochMilli(history.minOf { it.startedAt }).atZone(zone).toLocalDate().plusDays(1)
        }
        val frozen = listOfNotNull(book.frozenBefore, full).maxOrNull() ?: return DayBook(fresh, null)
        val kept = book.days.filterKeys { it < frozen }
        return DayBook(fresh + kept, frozen)
    }
}
