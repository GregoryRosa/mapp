package br.com.mapp.core.calendar

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/**
 * Datas comemorativas do Brasil (pedido do dono, 25/12/2026): feriados nacionais e datas que mudam o
 * movimento da rua. [date] = o dia dela em cada ano — Carnaval, Páscoa, Dia das Mães etc. mudam de dia, e o
 * histórico compara a **data**, não o dia do mês.
 */
enum class Holiday(val label: String, private val on: (Int) -> LocalDate) {
    NEW_YEAR("Ano-Novo", { LocalDate.of(it, 1, 1) }),
    CARNIVAL_SATURDAY("Sábado de Carnaval", { Holidays.easter(it).minusDays(50) }),
    CARNIVAL_SUNDAY("Domingo de Carnaval", { Holidays.easter(it).minusDays(49) }),
    CARNIVAL_MONDAY("Segunda de Carnaval", { Holidays.easter(it).minusDays(48) }),
    CARNIVAL_TUESDAY("Terça de Carnaval", { Holidays.easter(it).minusDays(47) }),
    ASH_WEDNESDAY("Quarta-feira de Cinzas", { Holidays.easter(it).minusDays(46) }),
    WOMENS_DAY("Dia da Mulher", { LocalDate.of(it, 3, 8) }),
    GOOD_FRIDAY("Sexta-feira Santa", { Holidays.easter(it).minusDays(2) }),
    EASTER("Páscoa", { Holidays.easter(it) }),
    TIRADENTES("Tiradentes", { LocalDate.of(it, 4, 21) }),
    LABOR_DAY("Dia do Trabalho", { LocalDate.of(it, 5, 1) }),
    MOTHERS_DAY("Dia das Mães", { Holidays.nth(it, 5, DayOfWeek.SUNDAY, 2) }),
    VALENTINES("Dia dos Namorados", { LocalDate.of(it, 6, 12) }),
    CORPUS_CHRISTI("Corpus Christi", { Holidays.easter(it).plusDays(60) }),
    SAINT_JOHN("São João", { LocalDate.of(it, 6, 24) }),
    FATHERS_DAY("Dia dos Pais", { Holidays.nth(it, 8, DayOfWeek.SUNDAY, 2) }),
    INDEPENDENCE("Independência do Brasil", { LocalDate.of(it, 9, 7) }),
    CHILDRENS_DAY("Dia das Crianças e N. Sra. Aparecida", { LocalDate.of(it, 10, 12) }),
    HALLOWEEN("Halloween", { LocalDate.of(it, 10, 31) }),
    ALL_SOULS("Finados", { LocalDate.of(it, 11, 2) }),
    REPUBLIC("Proclamação da República", { LocalDate.of(it, 11, 15) }),
    BLACK_AWARENESS("Dia da Consciência Negra", { LocalDate.of(it, 11, 20) }),

    /** Sexta depois da 4ª quinta-feira de novembro. */
    BLACK_FRIDAY("Black Friday", { Holidays.nth(it, 11, DayOfWeek.THURSDAY, 4).plusDays(1) }),
    CHRISTMAS_EVE("Véspera de Natal", { LocalDate.of(it, 12, 24) }),
    CHRISTMAS("Natal", { LocalDate.of(it, 12, 25) }),
    NEW_YEARS_EVE("Véspera de Ano-Novo", { LocalDate.of(it, 12, 31) });

    fun date(year: Int): LocalDate = on(year)
}

object Holidays {
    /** Datas comemorativas de [date] (duas podem cair no mesmo dia, como Páscoa e Tiradentes); vazio = dia comum. */
    fun of(date: LocalDate): List<Holiday> = Holiday.entries.filter { it.date(date.year) == date }

    /** As do mês, em ordem de dia. */
    fun inMonth(month: YearMonth): List<Pair<LocalDate, Holiday>> = Holiday.entries
        .map { it.date(month.year) to it }
        .filter { YearMonth.from(it.first) == month }
        .sortedBy { it.first }

    /** Primeiro dia com data comemorativa a partir de [from] (inclusive). */
    fun nextDay(from: LocalDate): LocalDate =
        (Holiday.entries.map { it.date(from.year) } + Holiday.entries.map { it.date(from.year + 1) })
            .filter { it >= from }.min()

    /** Domingo de Páscoa (algoritmo de Meeus/Jones/Butcher). */
    fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val g = (8 * b + 13) / 25
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val n = h + l - 7 * m + 114
        return LocalDate.of(year, n / 31, n % 31 + 1)
    }

    /** O [n]-ésimo [day] do mês. */
    fun nth(year: Int, month: Int, day: DayOfWeek, n: Int): LocalDate =
        LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, day))
}
