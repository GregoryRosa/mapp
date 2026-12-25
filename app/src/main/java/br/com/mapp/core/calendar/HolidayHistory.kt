package br.com.mapp.core.calendar

import java.time.LocalDate

/** A data num ano em que ele rodou. [usual] = lucro médio dos dias comuns em volta dela (null = poucos dias). */
data class HolidayYear(val date: LocalDate, val gross: Double, val profit: Double, val usual: Double?) {
    /** 35.0 = 35% acima dos dias comuns da época; negativo = abaixo. */
    val percent: Double? get() = usual?.let { (profit - it) / it * 100 }
}

/** O que a data rendeu nos anos anteriores ([years], do mais novo ao mais antigo) e o dia comum de hoje. */
data class HolidayStats(val holiday: Holiday, val years: List<HolidayYear>, val usualNow: Double?) {
    val profit: Double? get() = years.map { it.profit }.averageOrNull()

    private val compared get() = years.filter { it.usual != null }

    /** Média dos dias comuns nas épocas comparadas. */
    val usual: Double? get() = compared.mapNotNull { it.usual }.averageOrNull()

    /** Média das diferenças de cada ano (cada ano comparado com a época dele). */
    val percent: Double? get() = compared.mapNotNull { it.percent }.averageOrNull()
}

private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()

object HolidayHistory {
    /** Dias comuns antes e depois da data que entram na comparação. */
    const val WINDOW_DAYS = 30L
    /** Com menos dias comuns que isto não há comparação. */
    const val MIN_USUAL_DAYS = 5

    /** Lucro médio dos dias rodados perto de [date], sem ela e sem outras datas comemorativas. */
    fun usual(days: Map<LocalDate, DayEarning>, date: LocalDate): Double? =
        (-WINDOW_DAYS..WINDOW_DAYS).map { date.plusDays(it) }
            .filter { it != date }
            .mapNotNull { days[it] }
            .filter { Holidays.of(it.date).isEmpty() }
            .takeIf { it.size >= MIN_USUAL_DAYS }
            ?.map { it.profit }?.average()?.takeIf { it > 0 }

    /** Como foi o dia [date]; null = não rodou nele. */
    fun year(days: Map<LocalDate, DayEarning>, date: LocalDate): HolidayYear? =
        days[date]?.let { HolidayYear(date, it.gross, it.profit, usual(days, date)) }

    /** Histórico de [holiday] nos anos anteriores a [year]. */
    fun stats(days: Map<LocalDate, DayEarning>, holiday: Holiday, year: Int, today: LocalDate): HolidayStats {
        val first = days.keys.minOrNull()?.year ?: year
        val years = (year - 1 downTo first).mapNotNull { y -> year(days, holiday.date(y)) }
        return HolidayStats(holiday, years, usual(days, today))
    }
}
