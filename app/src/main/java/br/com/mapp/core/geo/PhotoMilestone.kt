package br.com.mapp.core.geo

import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** Contador de imagens pedidas ao Google: cada um tem a sua cota grátis no mês. */
enum class PhotoKind(val id: String) {
    /** Fotos da rua (Street View): Card, notificação, Atividades e foto da próxima rua. */
    STREET("rua"),

    /** Vistas de satélite (Maps Static API). */
    SATELLITE("satelite"),
}

/**
 * Aviso de **mais [PhotoMilestones.EVERY] imagens do Google no mês** (pedido do dono, 09/12/2026): pop-up que
 * só fecha no botão *Fechar*, para acompanhar o gasto. [count] = marco atingido (1.000, 2.000…), [month] = "2026-12".
 */
data class PhotoMilestone(val kind: PhotoKind, val count: Int, val month: String) {

    val title: String
        get() = when (kind) {
            PhotoKind.STREET -> "📷 ${PhotoMilestones.number(count)} fotos da rua no mês"
            PhotoKind.SATELLITE -> "🛰️ ${PhotoMilestones.number(count)} vistas de satélite no mês"
        }

    val message: String
        get() {
            val free = if (kind == PhotoKind.STREET) StreetView.FREE_PER_MONTH else SatelliteView.FREE_PER_MONTH
            val limit = if (kind == PhotoKind.STREET) StreetView.LIMIT_PER_MONTH else SatelliteView.LIMIT_PER_MONTH
            val what = when (kind) {
                PhotoKind.STREET -> "fotos da rua do Google (Card, notificação, Atividades e foto da próxima rua)"
                PhotoKind.SATELLITE -> "vistas de satélite do Google"
            }
            val left = (limit - count).coerceAtLeast(0)
            return "O MApp já pegou ${PhotoMilestones.number(count)} $what em ${PhotoMilestones.monthName(month)}. " +
                "O Google não cobra as ${PhotoMilestones.number(free)} primeiras do mês; o MApp para em " +
                "${PhotoMilestones.number(limit)} — faltam ${PhotoMilestones.number(left)}."
        }

    fun encode(): String = "${kind.id}|$count|$month"

    companion object {
        fun decode(text: String): PhotoMilestone? {
            val p = text.split('|')
            if (p.size != 3) return null
            val kind = PhotoKind.entries.firstOrNull { it.id == p[0] } ?: return null
            val count = p[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
            return PhotoMilestone(kind, count, p[2])
        }
    }
}

object PhotoMilestones {

    /** Um aviso a cada tantas imagens do mesmo tipo no mês. */
    const val EVERY = 1_000

    private val PT_BR = Locale("pt", "BR")

    /**
     * O contador passou de [before] para [after] no mês [month]: marco atingido (o mais alto, se pulou mais de
     * um) ou null. O contador zera quando o mês vira ([StreetViewBudget.usedIn]).
     */
    fun crossed(kind: PhotoKind, month: String, before: StreetViewBudget, after: StreetViewBudget): PhotoMilestone? {
        val from = before.usedIn(month)
        val to = after.usedIn(month)
        if (to <= from || to / EVERY == from / EVERY) return null
        return PhotoMilestone(kind, to / EVERY * EVERY, month)
    }

    /** Fila de avisos ainda não fechados, um por linha; o mesmo marco não entra duas vezes. */
    fun enqueue(queue: List<PhotoMilestone>, milestone: PhotoMilestone): List<PhotoMilestone> =
        if (milestone in queue) queue else queue + milestone

    fun encode(queue: List<PhotoMilestone>): String = queue.joinToString("\n") { it.encode() }

    fun decode(text: String?): List<PhotoMilestone> =
        text.orEmpty().lines().mapNotNull { line -> line.trim().takeIf { it.isNotEmpty() }?.let(PhotoMilestone::decode) }

    /** "1.000". */
    fun number(n: Int): String = String.format(PT_BR, "%,d", n)

    /** "2026-12" → "dezembro"; formato inesperado → "este mês". */
    fun monthName(month: String): String = try {
        YearMonth.parse(month).month.getDisplayName(TextStyle.FULL, PT_BR)
    } catch (e: Exception) {
        "este mês"
    }
}
