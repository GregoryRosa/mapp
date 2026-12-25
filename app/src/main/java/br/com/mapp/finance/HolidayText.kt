package br.com.mapp.finance

import br.com.mapp.core.calendar.HolidayStats
import br.com.mapp.core.calendar.HolidayYear
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Texto do aviso: [short] na notificação fechada, [full] ao abrir. */
data class HolidayNoticeText(val title: String, val short: String, val full: String)

/** Textos das datas comemorativas (calendário dos Relatórios e notificação). Sem Android, testável em JVM. */
object HolidayText {
    /** Diferença menor que isto (%) é "na média". */
    private const val SAME = 3.0
    private const val MAX_YEARS = 5

    /** "35% acima" / "12% abaixo" / "na média". */
    fun compare(percent: Double): String = when {
        percent >= SAME -> "${Math.round(percent)}% acima"
        percent <= -SAME -> "${Math.round(-percent)}% abaixo"
        else -> "na média"
    }

    /** "sex 25/12". */
    fun dayLabel(d: LocalDate): String =
        "${Format.WEEKDAYS[d.dayOfWeek.value - 1].lowercase(Format.PT_BR)} %02d/%02d".format(d.dayOfMonth, d.monthValue)

    /** "2026: R$ 420 de lucro (35% acima)". */
    fun yearLine(y: HolidayYear): String =
        "${y.date.year}: ${Format.brlWhole(y.profit)} de lucro" + (y.percent?.let { " (${compare(it)})" } ?: "")

    /** Média da data nos anos anteriores; sem histórico, o dia comum como referência. */
    fun average(s: HolidayStats): String {
        val profit = s.profit
            ?: return "Ainda sem ganhos seus nessa data em anos anteriores." +
                (s.usualNow?.let { " Seu dia comum: ${Format.brlWhole(it)} de lucro." } ?: "")
        val percent = s.percent
        val usual = s.usual
        val base = "Média de ${Format.brlWhole(profit)} de lucro nessa data"
        return if (percent == null || usual == null) "$base." else {
            val word = compare(percent)
            "$base, ${if (word == "na média") "igual à" else "$word da"} sua média da época (${Format.brlWhole(usual)})."
        }
    }

    /** Aviso do dia [day] visto em [today]. [stats] = uma por data comemorativa do dia; [off] = folga marcada. */
    fun notice(day: LocalDate, today: LocalDate, stats: List<HolidayStats>, off: Boolean): HolidayNoticeText {
        val names = stats.joinToString(" e ") { it.holiday.label }
        val title = when (val left = ChronoUnit.DAYS.between(today, day)) {
            0L -> "🎉 Hoje é $names"
            1L -> "🎉 Amanhã é $names"
            else -> "🎉 Faltam $left dias: $names"
        } + " · ${dayLabel(day)}"
        val several = stats.size > 1
        val averages = stats.map { (if (several) "${it.holiday.label}: " else "") + average(it) }
        val years = stats.flatMap { s ->
            s.years.take(MAX_YEARS).map { (if (several) "${s.holiday.label} " else "") + yearLine(it) }
        }
        val offLine = if (off) listOf("Você marcou folga nesse dia.") else emptyList()
        return HolidayNoticeText(title, averages.first(), (averages + years + offLine).joinToString("\n"))
    }
}
