package br.com.mapp.core.heat

import br.com.mapp.core.geo.Geo
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.shift.ShiftMath
import java.time.Instant
import java.time.ZoneId

/*
 * "Ir para lá?" (tarefas 33, 39 e 40, pedido do dono em 08/12/2026). Kotlin puro, testes em
 * `ZoneSuggestTest`.
 *
 * - 39: tocar num hexágono do mapa de calor abre o pop-up com os números do lugar e "Ir para lá".
 * - 40: corrida finalizada sem outra na fila → o MApp sugere a zona quente mais próxima que vale a pena.
 * - 33: X minutos online sem oferta → a mesma sugestão, no mesmo pop-up (igual ao "Quem cancelou?").
 *
 * Nunca decide nada pelo motorista: só pergunta, e "Ir" abre a rota no app de navegação escolhido.
 */

/** O que o pop-up mostra de um lugar do mapa de calor (hexágono tocado ou zona sugerida). */
data class ZoneInfo(
    /** Para onde a rota vai. */
    val target: GeoPoint,
    /** Ofertas que caíram no lugar (hexágono ou zona) no período olhado. */
    val calls: Int,
    val accepted: Int,
    val perKm: Double? = null,
    val perHour: Double? = null,
    val profit: Double? = null,
    val price: Double? = null,
    val topCategory: String? = null,
    /** Ofertas da vizinhança, já com o peso da distância (só no hexágono: dá a ideia do entorno). */
    val nearby: Double? = null,
    /** Faixa de horário dos números (null = o dia todo). */
    val hours: HeatHours? = null,
    /** Dias de histórico olhados. */
    val periodDays: Int = ZoneSuggest.PERIOD_DAYS,
) {
    companion object {
        /** Hexágono tocado: os números da vizinhança que dão a cor dele. */
        fun ofCell(cell: HeatCell, hours: HeatHours? = null, periodDays: Int = ZoneSuggest.PERIOD_DAYS) = ZoneInfo(
            target = cell.center,
            calls = cell.count,
            accepted = cell.accepted,
            perKm = cell.avgPerKm,
            perHour = cell.avgPerHour,
            profit = cell.avgProfit,
            price = cell.avgPrice,
            topCategory = cell.topCategory,
            nearby = cell.weight,
            hours = hours,
            periodDays = periodDays,
        )

        /**
         * Zona detectada: os números da zona inteira. A rota vai para [target] (o hexágono tocado) ou,
         * sem ele, para o miolo da zona — o hexágono mais cheio, onde as chamadas estão.
         */
        fun ofZone(
            zone: HeatZone,
            target: GeoPoint? = null,
            hours: HeatHours? = null,
            periodDays: Int = ZoneSuggest.PERIOD_DAYS,
        ) = ZoneInfo(
            target = target ?: ZoneSuggest.heart(zone),
            calls = zone.count,
            accepted = zone.accepted,
            perKm = zone.avg(HeatMetric.PER_KM),
            perHour = zone.avg(HeatMetric.PER_HOUR),
            profit = zone.avg(HeatMetric.PROFIT),
            price = zone.avg(HeatMetric.PRICE),
            topCategory = zone.topCategory,
            hours = hours,
            periodDays = periodDays,
        )
    }
}

/** Sugestão de zona: o lugar, a distância até ele e o miolo da zona (para o nome do bairro). */
data class ZoneSuggestion(val info: ZoneInfo, val distanceKm: Double, val zone: HeatZone)

/** Resultado da procura por uma zona que vale a pena. */
sealed interface SuggestResult {
    /** Há zona quente perto que vale ir. */
    data class Go(val suggestion: ZoneSuggestion) : SuggestResult

    /** O motorista já está numa zona quente: nada a sugerir. */
    data object AlreadyThere : SuggestResult

    /** Sem histórico bastante ou nenhuma zona dentro do alcance. */
    data object None : SuggestResult
}

object ZoneSuggest {

    /** Dias de histórico olhados na sugestão. */
    const val PERIOD_DAYS = 30

    /** Zoom da grade da sugestão: hexágono de ~400 m, do tamanho de um pedaço de bairro. */
    const val SUGGEST_ZOOM = 13.0

    /** Zona só vale com pelo menos tantas chamadas no período (menos que isso é acaso). */
    const val MIN_CALLS = 4

    /** Mais longe que isso não compensa o km vazio. */
    const val MAX_KM = 8.0

    /** A menos disso do miolo da zona, o motorista já está nela. */
    const val HERE_KM = 0.5

    /** Horas antes e depois da hora de agora que contam como "este horário". */
    const val HOURS_BEFORE = 1
    const val HOURS_AFTER = 2

    /** Faixa de horário em volta de agora: da hora anterior até 2 h depois (3 h no total). */
    fun hoursAround(now: Long, zone: ZoneId = ZoneId.systemDefault()): HeatHours {
        val hour = Instant.ofEpochMilli(now).atZone(zone).hour
        return HeatHours((hour - HOURS_BEFORE + 24) % 24, (hour + HOURS_AFTER) % 24)
    }

    /** Miolo da zona: o centro do hexágono mais cheio (é lá que as chamadas aparecem). */
    fun heart(zone: HeatZone): GeoPoint =
        zone.cells.maxWithOrNull(compareBy<HeatCell> { it.weight }.thenBy { it.count })?.center ?: zone.center

    /**
     * Procura a zona quente mais perto de [here] que vale a pena (pedido do dono: "a zona mais próxima
     * que vale a pena direcionar"). [points] = coletas do histórico (`HeatPoints.of(…, HeatSpot.PICKUP)`).
     *
     * Primeiro olha **este horário** (a hora de agora ± [hoursAround]) dos últimos [PERIOD_DAYS] dias;
     * sem zona boa nele, o dia todo. Vale a pena = zona de chamadas (mapa "Chamadas") com pelo menos
     * [MIN_CALLS], até [maxKm] e fora de zona perigosa desenhada ([avoid]). Já estando numa zona quente
     * (dentro dela ou a menos de [HERE_KM] do miolo) = [SuggestResult.AlreadyThere].
     */
    fun suggest(
        points: List<HeatPoint>,
        here: GeoPoint,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        avoid: List<List<GeoPoint>> = emptyList(),
        maxKm: Double = MAX_KM,
    ): SuggestResult {
        val windows = listOf(hoursAround(now, zone), null)
        for (hours in windows) {
            val result = suggestIn(points, here, now, zone, hours, avoid, maxKm)
            if (result != SuggestResult.None) return result
        }
        return SuggestResult.None
    }

    private fun suggestIn(
        points: List<HeatPoint>,
        here: GeoPoint,
        now: Long,
        zone: ZoneId,
        hours: HeatHours?,
        avoid: List<List<GeoPoint>>,
        maxKm: Double,
    ): SuggestResult {
        val filter = HeatFilter(metric = HeatMetric.CALLS, period = HeatPeriod.DAYS_30, hours = hours)
        val shown = HeatPoints.filter(points, filter, now, zone)
        if (shown.isEmpty()) return SuggestResult.None
        val map = HeatGrid.build(shown, SUGGEST_ZOOM)
        val scale = HeatScale.of(map.cells, HeatMetric.CALLS)
        val zones = HeatZones.of(map, scale, HeatMetric.CALLS)
            .filter { it.count >= MIN_CALLS }
        if (zones.isEmpty()) return SuggestResult.None
        if (zones.any { isInside(it, here) }) return SuggestResult.AlreadyThere
        val best = zones
            .map { it to Geo.haversineKm(here, heart(it)) }
            .filter { (z, km) -> km <= maxKm && avoid.none { poly -> Geo.contains(poly, heart(z)) } }
            .minByOrNull { it.second }
            ?: return SuggestResult.None
        val (z, km) = best
        return SuggestResult.Go(ZoneSuggestion(ZoneInfo.ofZone(z, hours = hours), km, z))
    }

    /** O motorista está dentro da zona (ou colado no miolo dela). */
    fun isInside(zone: HeatZone, here: GeoPoint): Boolean =
        Geo.contains(zone.polygon, here) || Geo.haversineKm(here, heart(zone)) < HERE_KM

    /** Hexágono pintado debaixo de [point] (toque no mapa); null = fora da mancha. */
    fun cellAt(map: HeatMap, point: GeoPoint): HeatCell? {
        if (map.isEmpty || map.sizeMeters <= 0.0) return null
        val (q, r) = HexMath.cellOf(map.plane.xy(point), map.sizeMeters)
        val key = HexMath.key(q, r)
        return map.cells.firstOrNull { it.key == key }
    }

    /**
     * Linhas do pop-up, em pt-BR: distância, quando, chamadas e números da corrida. [distanceKm] null =
     * sem posição agora (a linha some).
     */
    fun lines(info: ZoneInfo, distanceKm: Double?): List<String> {
        val out = ArrayList<String>()
        val whenText = info.hours?.takeUnless { it.isAll }?.let { "das ${it.label}" } ?: "no dia todo"
        val where = distanceKm?.let { "📍 ${distance(it)} daqui · " } ?: ""
        val calls = if (info.calls == 1) "1 chamada" else "${info.calls} chamadas"
        val around = info.nearby?.takeIf { it >= info.calls + 1 }?.let { " (~${it.toInt()} por perto)" } ?: ""
        val period = if (info.periodDays > 0) "últimos ${info.periodDays} dias" else "todo o histórico"
        out.add("$where$calls$around $whenText, $period")
        val money = listOfNotNull(
            info.perKm?.let { "${ShiftMath.money(it)}/km" },
            info.perHour?.let { "${ShiftMath.money(it)}/h" },
            info.price?.let { "valor médio ${ShiftMath.money(it)}" },
        )
        if (money.isNotEmpty()) out.add(money.joinToString(" · "))
        val extra = listOfNotNull(
            info.profit?.let { "lucro médio ${ShiftMath.money(it)}" },
            info.topCategory?.let { "mais vista: $it" },
            info.accepted.takeIf { it > 0 }?.let { if (it == 1) "1 aceita" else "$it aceitas" },
        )
        if (extra.isNotEmpty()) out.add(extra.joinToString(" · "))
        return out
    }

    /** "800 m" ou "2,4 km". */
    fun distance(km: Double): String =
        if (km < 1.0) "${(km * 1000 / 50).toInt().coerceAtLeast(1) * 50} m" else ShiftMath.km(km)
}

/** Momento de perguntar "Ir para lá?" sozinho (tarefas 33 e 40). */
object ZoneAsk {

    const val OFF = 0

    /** Minutos parado sem oferta antes de sugerir (Ajustes → Copiloto). */
    val CHOICES = listOf(OFF, 5, 10, 15, 20, 30)
    const val DEFAULT_MINUTES = 10

    /** Espera depois de a corrida terminar: a tela de avaliação da Uber passa e o aviso não briga com ela. */
    const val AFTER_RIDE_DELAY_MS = 6_000L

    fun label(minutes: Int): String = if (minutes <= OFF) "Desligado" else "$minutes min"

    fun sanitize(minutes: Int): Int = if (minutes in CHOICES) minutes else DEFAULT_MINUTES

    /**
     * Parado há tempo bastante (tarefa 33): online na Uber, sem corrida aberta e sem oferta desde
     * [idleSince] (a mais nova entre ficar online, a última oferta, o fim da última corrida e a última
     * pergunta) por [minutes] minutos.
     */
    fun idleDue(minutes: Int, online: Boolean, rideOpen: Boolean, idleSince: Long, now: Long): Boolean =
        minutes > OFF && online && !rideOpen && idleSince > 0L && now - idleSince >= minutes * 60_000L

    /**
     * Sugerir depois da corrida (tarefa 40): ligado, nenhuma corrida na fila (nem aberta) e nenhuma
     * oferta na tela agora.
     */
    fun afterRide(on: Boolean, ridesOpen: Int, offerOnScreen: Boolean): Boolean =
        on && ridesOpen <= 0 && !offerOnScreen
}
