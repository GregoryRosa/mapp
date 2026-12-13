package br.com.mapp.core.geo

import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Imagens do Google pegas por dia (dia do celular) num contador ([PhotoKind]), para o ritmo do mês. [since] =
 * dia em que a contagem por dia começou (dia sem imagem não entra em [counts], mas conta como dia de zero).
 */
data class PhotoDays(val since: LocalDate? = null, val counts: Map<LocalDate, Int> = emptyMap()) {

    /** Mais uma imagem no dia [day]; guarda só os últimos [PhotoPace.KEEP_DAYS] dias. */
    fun add(day: LocalDate): PhotoDays {
        val oldest = day.minusDays(PhotoPace.KEEP_DAYS - 1L)
        val next = (counts + (day to (counts[day] ?: 0) + 1)).filterKeys { !it.isBefore(oldest) }
        return PhotoDays(since ?: day, next)
    }

    /** Imagens de [from] a [to], os dois inclusive. */
    fun sum(from: LocalDate, to: LocalDate): Int =
        counts.entries.sumOf { (d, n) -> if (d.isBefore(from) || d.isAfter(to)) 0 else n }

    /** "v1|2026-12-09|2026-12-09=310,2026-12-10=640". */
    fun encode(): String =
        "v1|${since ?: ""}|" + counts.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }

    companion object {
        fun decode(text: String?): PhotoDays {
            val p = text.orEmpty().split('|')
            if (p.size != 3 || p[0] != "v1") return PhotoDays()
            val since = p[1].takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val counts = p[2].split(',').mapNotNull { item ->
                val (d, n) = item.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
                val day = runCatching { LocalDate.parse(d) }.getOrNull() ?: return@mapNotNull null
                val count = n.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                day to count
            }.toMap()
            return PhotoDays(since ?: counts.keys.minByOrNull { it.toEpochDay() }, counts)
        }
    }
}

/** De onde veio o ritmo: os últimos dias contados um a um ou a média do mês. */
enum class PaceBasis { RECENT, MONTH }

/**
 * Estimativa de **quando o contador [kind] chega ao limite do mês** ([limit] = onde o MApp para, abaixo das
 * 10.000 grátis do Google) no ritmo de [perDay] imagens por dia. [hitDay] = dia em que chega; [monthEnd] =
 * último dia do mês. [basisDays] = dias olhados no ritmo [RECENT].
 */
data class PhotoForecast(
    val kind: PhotoKind,
    val used: Int,
    val limit: Int,
    val perDay: Double,
    val hitDay: LocalDate,
    val monthEnd: LocalDate,
    val basis: PaceBasis,
    val basisDays: Int,
) {
    /** Chega ao limite antes de o mês fechar (as fotos param até o mês virar). */
    val beforeMonthEnd: Boolean get() = !hitDay.isAfter(monthEnd)

    val left: Int get() = (limit - used).coerceAtLeast(0)
}

/**
 * **Ritmo das imagens do Google** (pedido do dono, 11/12/2026): a cada [CHECK_EVERY] fotos da rua ou vistas de
 * satélite no mês ([checkpoint], pedido do dono em 13/12/2026 — antes era a cada foto, uma vez por dia), o MApp
 * refaz a estimativa de quando o contador chega ao limite. Se for antes de o mês fechar e a **foto da próxima
 * rua** (Waze/Google Maps) estiver ligada, pergunta se ele quer mantê-la — *Desativar* desliga na hora, e ficam
 * só as fotos do Card, da notificação e de Atividades.
 *
 * Ritmo = imagens dos últimos [WINDOW_DAYS] dias (hoje incluído, dias sem imagem contam como zero) ÷ o tempo
 * desses dias até agora (nunca menos de [MIN_SPAN] — no começo do dia a conta não explode). Enquanto a
 * contagem por dia ainda não cobre os [WINDOW_DAYS] dias (logo depois da atualização), vale o maior entre esse
 * ritmo e a média do mês (contador do mês ÷ tempo desde o dia 1). Com menos de [MIN_SAMPLE] imagens na conta,
 * não há estimativa.
 */
object PhotoPace {

    /** A estimativa é refeita (e o pop-up pode aparecer) a cada tantas imagens do mesmo contador no mês. */
    const val CHECK_EVERY = 250

    const val WINDOW_DAYS = 7
    const val KEEP_DAYS = 14
    const val MIN_SAMPLE = 100
    val MIN_SPAN: Duration = Duration.ofDays(1)

    private val PT_BR = Locale("pt", "BR")
    private val DAY_MONTH = DateTimeFormatter.ofPattern("dd/MM")
    private const val DAY_MS = 86_400_000.0

    /** Estimativa do contador [kind] ([used] de [limit] no mês de [now]); null = sem ritmo ou limite já batido. */
    fun forecast(kind: PhotoKind, used: Int, limit: Int, days: PhotoDays, now: ZonedDateTime): PhotoForecast? {
        val left = limit - used
        if (left <= 0) return null
        val zone = now.zone
        val today = now.toLocalDate()
        val windowStart = today.minusDays(WINDOW_DAYS - 1L)
        val since = days.since ?: today
        val covered = !since.isAfter(windowStart)
        val recentStart = when {
            covered -> windowStart
            since.isAfter(today) -> today
            else -> since
        }
        val recentCount = days.sum(recentStart, today)
        val recentSpan = spanDays(recentStart.atStartOfDay(zone), now)
        val recentRate = recentCount / recentSpan

        val monthStart = today.withDayOfMonth(1)
        val monthRate = used / spanDays(monthStart.atStartOfDay(zone), now)

        val useMonth = !covered && monthRate > recentRate
        val rate = if (useMonth) monthRate else recentRate
        val sample = if (useMonth) used else recentCount
        if (sample < MIN_SAMPLE || rate <= 0.0) return null

        val hitAt = now.plus(Duration.ofMillis((left / rate * DAY_MS).toLong().coerceAtLeast(0L)))
        return PhotoForecast(
            kind = kind,
            used = used,
            limit = limit,
            perDay = rate,
            hitDay = hitAt.toLocalDate(),
            monthEnd = today.withDayOfMonth(today.lengthOfMonth()),
            basis = if (useMonth) PaceBasis.MONTH else PaceBasis.RECENT,
            basisDays = ceil(recentSpan).toInt().coerceIn(1, WINDOW_DAYS),
        )
    }

    /**
     * O contador do mês passou de [before] para [after] imagens e cruzou um múltiplo de [CHECK_EVERY] (250, 500,
     * 750…): hora de refazer a estimativa. Mês virado (contador recomeçou) não conta.
     */
    fun checkpoint(before: Int, after: Int): Boolean = after > before && after / CHECK_EVERY != before / CHECK_EVERY

    /**
     * Perguntar? Só com a foto da próxima rua ligada ([featureOn]) e algum contador chegando ao limite antes de o
     * mês fechar. Quem chama decide quando olhar: a cada [checkpoint].
     */
    fun shouldAsk(forecasts: List<PhotoForecast>, featureOn: Boolean): Boolean =
        featureOn && forecasts.any { it.beforeMonthEnd }

    const val ASK_TITLE = "📷 As fotos do Google vão acabar antes do fim do mês"
    const val KEEP = "Manter ativada"
    const val TURN_OFF = "Desativar"

    /** Texto do pop-up: os contadores que acabam antes do mês fechar e a pergunta. */
    fun askMessage(forecasts: List<PhotoForecast>): String {
        val ending = forecasts.filter { it.beforeMonthEnd }
        val lines = ending.joinToString("\n") { "• ${line(it)}" }
        return "$lines\n\nDepois disso o Card e a notificação ficam sem foto até o mês virar. A foto da próxima rua " +
            "(Waze/Google Maps) gasta do mesmo limite. Quer deixar ela ativada?"
    }

    /** "Fotos da rua: 4.210 de 9.500, ~640 por dia nos últimos 7 dias → acaba por volta de 19/12". */
    fun line(f: PhotoForecast): String {
        val what = if (f.kind == PhotoKind.STREET) "Fotos da rua" else "Satélite"
        val end = if (f.beforeMonthEnd) "acaba por volta de ${f.hitDay.format(DAY_MONTH)}" else "dá até o fim do mês"
        return "$what: ${number(f.used)} de ${number(f.limit)}, ~${number(f.perDay.roundToInt())} por dia " +
            "${basisText(f)} → $end"
    }

    private fun basisText(f: PhotoForecast): String = when {
        f.basis == PaceBasis.MONTH -> "no mês"
        f.basisDays <= 1 -> "hoje"
        else -> "nos últimos ${f.basisDays} dias"
    }

    private fun spanDays(from: ZonedDateTime, to: ZonedDateTime): Double {
        val ms = Duration.between(from, to).coerceAtLeast(MIN_SPAN).toMillis()
        return ms / DAY_MS
    }

    private fun number(n: Int): String = String.format(PT_BR, "%,d", n)
}
