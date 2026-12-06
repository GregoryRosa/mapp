package br.com.mapp.core.goal

import br.com.mapp.core.shift.Shift
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Costume de rodar: chance de o motorista rodar em cada dia da semana, pelo histórico. Com pouco
 * histórico ([fromHistory] = false) conta que ele roda todos os dias que restam.
 */
data class WorkHabit(val chances: Map<DayOfWeek, Double>, val fromHistory: Boolean) {
    /** Chance (0..1) de rodar em [date]. */
    fun chance(date: LocalDate): Double = if (fromHistory) chances[date.dayOfWeek] ?: 0.0 else 1.0

    /** Dias rodados numa semana, pelo costume (7 sem histórico). */
    val daysPerWeek: Double get() = if (fromHistory) DayOfWeek.values().sumOf { chances[it] ?: 0.0 } else 7.0

    companion object {
        /** Sem histórico: roda todos os dias. */
        val EVERY_DAY = WorkHabit(emptyMap(), fromHistory = false)
    }
}

/**
 * Dias rodados e o costume de rodar (pedido do dono, 06/12/2026): o ritmo da meta é o lucro por **dia
 * rodado** — dia de folga não puxa a média para baixo — e os dias que faltam contam pelo costume de
 * cada dia da semana (quem folga às segundas não "roda" a segunda que vem).
 */
object WorkDays {
    /** Janela do costume: as últimas 8 semanas antes de hoje. */
    const val WINDOW_DAYS = 56L
    /** Menos histórico que isso: pouco para saber as folgas — conta todos os dias. */
    const val MIN_HISTORY_DAYS = 14L
    /** Dia com menos km de GPS e sem corrida finalizada (jornada aberta e fechada) não é dia rodado. */
    const val MIN_DAY_KM = 1.0

    /**
     * Dias rodados: dia em que a jornada começou (a que vira a meia-noite conta no dia em que começou),
     * com ≥ [MIN_DAY_KM] de GPS no dia ou alguma corrida finalizada.
     */
    fun of(shifts: List<Shift>, zone: ZoneId): Set<LocalDate> =
        shifts.groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
            .filterValues { list -> list.sumOf { it.gpsKm } >= MIN_DAY_KM || list.any { s -> s.trips.any { it.finished } } }
            .keys

    /**
     * Costume pelos dias rodados antes de [today], nas últimas [WINDOW_DAYS]. Chance de cada dia da
     * semana = vezes que rodou nele ÷ vezes que ele apareceu, puxada um pouco para a média geral
     * (poucas semanas não decidem sozinhas). Menos de [MIN_HISTORY_DAYS] desde o 1º dia rodado =
     * [WorkHabit.EVERY_DAY].
     */
    fun habit(worked: Set<LocalDate>, today: LocalDate, exclude: (LocalDate) -> Boolean = { false }): WorkHabit {
        val end = today.minusDays(1)
        val first = worked.filter { it <= end }.minOrNull() ?: return WorkHabit.EVERY_DAY
        val start = maxOf(first, today.minusDays(WINDOW_DAYS))
        val span = ChronoUnit.DAYS.between(start, end) + 1
        if (span < MIN_HISTORY_DAYS) return WorkHabit.EVERY_DAY
        // [exclude] = folgas do outro emprego: ficam fora do costume dos dias comuns (têm chance própria).
        val window = (0 until span).map { start.plusDays(it) }.filterNot(exclude)
        if (window.isEmpty()) return WorkHabit.EVERY_DAY
        val rate = window.count { it in worked }.toDouble() / window.size
        val chances = DayOfWeek.values().associateWith { wd ->
            val days = window.filter { it.dayOfWeek == wd }
            (days.count { it in worked } + rate) / (days.size + 1)
        }
        return WorkHabit(chances, fromHistory = true)
    }
}
