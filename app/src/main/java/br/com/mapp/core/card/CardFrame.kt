package br.com.mapp.core.card

/**
 * **Borda do Card** (tarefa 8, 08/12/2026 — escolha do dono: borda, não etiqueta): o fundo do Card fica
 * **sempre** na cor do semáforo, e o que antes trocava o fundo vai para a borda em volta do Card inteiro.
 * Cores de fora para dentro: a do 1º filtro que pinta ([CardFilters.paintColor]), a da corrida exclusiva
 * ([ExclusiveLook.border], 10/12/2026) e, com parada no caminho, o roxo da parada ([stopColor]). Vazio =
 * borda normal (fina e discreta).
 */
object CardFrame {
    /** Largura de cada faixa da borda, em dp. */
    const val WIDTH_DP = 4

    fun colors(paint: Int?, withStop: Boolean, stopColor: Int, exclusive: Int? = null): List<Int> =
        listOfNotNull(paint, exclusive, stopColor.takeIf { withStop })
}
