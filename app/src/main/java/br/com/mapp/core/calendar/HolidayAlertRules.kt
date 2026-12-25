package br.com.mapp.core.calendar

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Quando avisar das datas comemorativas: na véspera às [dayBeforeHour] h e/ou no próprio dia às
 * [sameDayHour] h. As duas desligadas = sem aviso.
 */
data class HolidayAlertConfig(
    val dayBefore: Boolean = true,
    val dayBeforeHour: Int = 18,
    val sameDay: Boolean = false,
    val sameDayHour: Int = 8,
) {
    fun encode(): String = "v1|${if (dayBefore) 1 else 0}|$dayBeforeHour|${if (sameDay) 1 else 0}|$sameDayHour"

    companion object {
        fun decode(text: String?): HolidayAlertConfig {
            val p = text?.split('|') ?: return HolidayAlertConfig()
            if (p.size != 5 || p[0] != "v1") return HolidayAlertConfig()
            val before = p[2].toIntOrNull()?.takeIf { it in 0..23 } ?: return HolidayAlertConfig()
            val same = p[4].toIntOrNull()?.takeIf { it in 0..23 } ?: return HolidayAlertConfig()
            return HolidayAlertConfig(p[1] == "1", before, p[3] == "1", same)
        }
    }
}

/** Um aviso: a data [day] no horário [at]. [id] marca o que já foi enviado. */
data class HolidayAlert(val day: LocalDate, val at: LocalDateTime, val id: String)

object HolidayAlertRules {
    /** Celular desligado na hora do aviso: ele ainda sai ao religar, até esta hora do próprio dia. */
    const val LAST_HOUR = 22

    /** Avisos do dia [day] (vazio em dia comum). */
    fun of(day: LocalDate, config: HolidayAlertConfig): List<HolidayAlert> {
        if (Holidays.of(day).isEmpty()) return emptyList()
        return listOfNotNull(
            if (config.dayBefore) HolidayAlert(day, day.minusDays(1).atTime(config.dayBeforeHour, 0), "$day:before") else null,
            if (config.sameDay) HolidayAlert(day, day.atTime(config.sameDayHour, 0), "$day:same") else null,
        )
    }

    /** Próximo aviso depois de [now]; null = avisos desligados. */
    fun next(config: HolidayAlertConfig, now: LocalDateTime): HolidayAlert? =
        (0L..366L).asSequence().map { now.toLocalDate().plusDays(it) }
            .flatMap { of(it, config) }
            .filter { it.at > now }
            // Avisos de um dia nunca passam do dia seguinte: bastam os dois primeiros dias com aviso.
            .take(4)
            .minByOrNull { it.at }

    /** Avisos com a hora vencida que ainda não saíram ([sent]) e ainda servem: os de hoje e os de amanhã. */
    fun due(config: HolidayAlertConfig, now: LocalDateTime, sent: Set<String>): List<HolidayAlert> {
        val today = now.toLocalDate()
        return listOf(today, today.plusDays(1))
            .filter { it != today || now.hour < LAST_HOUR }
            .flatMap { of(it, config) }
            .filter { it.at <= now && it.id !in sent }
    }

    /** Marcas de avisos velhos não precisam ficar. */
    fun prune(sent: Set<String>, today: LocalDate): Set<String> =
        sent.filter { id -> runCatching { LocalDate.parse(id.substringBefore(':')) >= today.minusDays(2) }.getOrDefault(false) }.toSet()
}
