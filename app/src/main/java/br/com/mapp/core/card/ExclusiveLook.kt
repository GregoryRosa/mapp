package br.com.mapp.core.card

import java.util.Locale

/**
 * **Cores da corrida exclusiva** no Card (pedido do dono, 10/12/2026; Card → Card de corridas → *Corrida
 * exclusiva*): quando a oferta tem o selo "Exclusivo" da Uber ([CardValues.isExclusive]).
 * - [border]: faixa da borda em volta do Card (entre a do filtro e o roxo da parada — `CardFrame.colors`);
 *   null = sem faixa própria;
 * - [background]: fundo do cabeçalho no lugar do semáforo (o semáforo continua no selo ✓ / ! / ✕);
 *   null = fundo no semáforo, como nas outras corridas.
 * A tag "Exclusivo" ([CardMetric.EXCLUSIVE]) usa a cor da borda ([tagColor]).
 */
data class ExclusiveLook(
    val border: Int? = DEFAULT_BORDER,
    val background: Int? = null,
) {
    /** Cor da tag "Exclusivo": a da borda; sem borda, o azul padrão. */
    val tagColor: Int get() = border ?: DEFAULT_BORDER

    /** "v1;b=FF2979FF;bg=" (vazio = sem cor). */
    fun encode(): String = "v1;b=${hex(border)};bg=${hex(background)}"

    companion object {
        /** Azul da tag e da borda (diferente do azul dos filtros, para não confundir). */
        val DEFAULT_BORDER: Int = 0xFF2979FF.toInt()

        val DEFAULT = ExclusiveLook()

        /** Cores para escolher: o azul padrão e a paleta dos filtros. */
        val COLORS: List<Int> = listOf(DEFAULT_BORDER) + CardFilters.PALETTE.filter { it != DEFAULT_BORDER }

        /** Texto salvo → cores; vazio ou estranho = [DEFAULT]. */
        fun decode(text: String?): ExclusiveLook {
            val parts = text?.split(';') ?: return DEFAULT
            if (parts.firstOrNull() != "v1") return DEFAULT
            val map = parts.drop(1).mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
            }.toMap()
            if ("b" !in map || "bg" !in map) return DEFAULT
            return ExclusiveLook(color(map["b"]), color(map["bg"]))
        }

        private fun hex(color: Int?): String = color?.let { String.format(Locale.ROOT, "%08X", it) } ?: ""

        private fun color(text: String?): Int? =
            text?.takeIf { it.length == 8 }?.toLongOrNull(16)?.toInt()
    }
}
