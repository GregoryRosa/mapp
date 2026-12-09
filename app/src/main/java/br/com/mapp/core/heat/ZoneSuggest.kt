package br.com.mapp.core.heat

import br.com.mapp.core.geo.Geo
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Zone
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.pin.ZonePin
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
 * - **Minhas zonas e pins** (pedido do dono, 09/12/2026): as zonas de **alta demanda** desenhadas em Zonas e
 *   os pins 📍 de demanda marcados no "M" ([MyPlace]) entram na sugestão junto das zonas do mapa de calor —
 *   vale a mais perto. Zona perigosa nunca; personalizada também não (pode ser posto, casa…).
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
    /** De onde veio o lugar: mapa de calor, zona desenhada ou pin do motorista. */
    val kind: PlaceKind = PlaceKind.HEAT,
    /** Nome da zona desenhada pelo motorista (null no mapa de calor e no pin). */
    val placeName: String? = null,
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

/** De onde veio o lugar sugerido. */
enum class PlaceKind {
    /** Zona detectada pelo mapa de calor (histórico de ofertas). */
    HEAT,
    /** Zona de alta demanda desenhada pelo motorista em Zonas. */
    MY_ZONE,
    /** Pin 📍 de alta demanda marcado no "M". */
    MY_PIN,
}

/**
 * Lugar de alta demanda marcado pelo motorista (pedido do dono, 09/12/2026): zona desenhada ou pin. A rota
 * vai para [target] (miolo da zona ou o próprio pin); [polygon] vazio = pin.
 */
data class MyPlace(
    val kind: PlaceKind,
    val target: GeoPoint,
    val name: String? = null,
    val polygon: List<GeoPoint> = emptyList(),
) {
    /** O motorista já está aqui: dentro da zona ou a menos de [ZoneSuggest.HERE_KM] do miolo/pin. */
    fun isHere(p: GeoPoint): Boolean =
        Geo.contains(polygon, p) || Geo.haversineKm(p, target) < ZoneSuggest.HERE_KM

    /** Oferta que conta nos números do lugar: dentro da zona ou até [PIN_AREA_KM] do pin. */
    fun covers(p: GeoPoint): Boolean =
        if (polygon.size >= 3) Geo.contains(polygon, p) else Geo.haversineKm(p, target) <= PIN_AREA_KM

    companion object {
        /** Raio em volta do pin para os números do pop-up (o pin marca um ponto, a demanda é o entorno). */
        const val PIN_AREA_KM = 0.4
    }
}

object MyPlaces {

    /**
     * Zonas de **alta demanda** desenhadas e pins de demanda. Perigosa nunca é destino; personalizada
     * pode ser qualquer coisa (posto, casa), então também fica fora.
     */
    fun of(zones: List<Zone>, pins: List<ZonePin>): List<MyPlace> =
        zones.filter { it.type == ZoneType.HIGH_DEMAND && it.polygon.size >= 3 }.map { z ->
            MyPlace(PlaceKind.MY_ZONE, center(z.polygon), z.name.trim().takeIf { it.isNotEmpty() }, z.polygon)
        } + pins.filter { it.type == ZoneType.HIGH_DEMAND }.map { MyPlace(PlaceKind.MY_PIN, it.point) }

    /**
     * Miolo da zona desenhada: centroide do polígono (plano, bom para o tamanho de um bairro). Zona em "U"
     * com o centroide do lado de fora: o vértice mais perto dele (a rota chega na borda da zona).
     */
    fun center(polygon: List<GeoPoint>): GeoPoint {
        val avg = GeoPoint(polygon.sumOf { it.lat } / polygon.size, polygon.sumOf { it.lon } / polygon.size)
        var area = 0.0
        var cx = 0.0
        var cy = 0.0
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val x0 = a.lon - avg.lon
            val y0 = a.lat - avg.lat
            val x1 = b.lon - avg.lon
            val y1 = b.lat - avg.lat
            val cross = x0 * y1 - x1 * y0
            area += cross
            cx += (x0 + x1) * cross
            cy += (y0 + y1) * cross
        }
        val c = if (kotlin.math.abs(area) < 1e-14) avg else GeoPoint(avg.lat + cy / (3 * area), avg.lon + cx / (3 * area))
        if (Geo.contains(polygon, c)) return c
        return polygon.minByOrNull { Geo.haversineKm(it, c) } ?: c
    }
}

/**
 * Sugestão de zona: o lugar, a distância até ele e a zona do mapa de calor (null = zona ou pin do
 * motorista).
 */
data class ZoneSuggestion(val info: ZoneInfo, val distanceKm: Double, val zone: HeatZone? = null)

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
     *
     * [mine] = zonas e pins de alta demanda do motorista ([MyPlaces.of]): valem sempre (não precisam de
     * histórico) e entram na disputa pela distância — **se o lugar dele estiver mais perto que a zona do
     * mapa de calor, é ele que vai no pop-up**. Já estando num deles = [SuggestResult.AlreadyThere].
     */
    fun suggest(
        points: List<HeatPoint>,
        here: GeoPoint,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        avoid: List<List<GeoPoint>> = emptyList(),
        maxKm: Double = MAX_KM,
        mine: List<MyPlace> = emptyList(),
    ): SuggestResult {
        if (mine.any { it.isHere(here) }) return SuggestResult.AlreadyThere
        var heat: SuggestResult = SuggestResult.None
        for (hours in listOf(hoursAround(now, zone), null)) {
            heat = suggestIn(points, here, now, zone, hours, avoid, maxKm)
            if (heat != SuggestResult.None) break
        }
        if (heat == SuggestResult.AlreadyThere) return heat
        val own = nearestMine(points, here, now, zone, avoid, maxKm, mine) ?: return heat
        val fromHeat = (heat as? SuggestResult.Go)?.suggestion
        return if (fromHeat == null || own.distanceKm <= fromHeat.distanceKm) SuggestResult.Go(own) else heat
    }

    /** Zona ou pin do motorista mais perto, até [maxKm] e fora de zona perigosa, com os números de lá. */
    private fun nearestMine(
        points: List<HeatPoint>,
        here: GeoPoint,
        now: Long,
        zone: ZoneId,
        avoid: List<List<GeoPoint>>,
        maxKm: Double,
        mine: List<MyPlace>,
    ): ZoneSuggestion? {
        val (place, km) = mine
            .map { it to Geo.haversineKm(here, it.target) }
            .filter { (p, km) -> km <= maxKm && avoid.none { poly -> Geo.contains(poly, p.target) } }
            .minByOrNull { it.second }
            ?: return null
        return ZoneSuggestion(placeInfo(points, place, now, zone), km)
    }

    /**
     * Números do lugar do motorista: as coletas que caíram nele (zona) ou em volta (pin) neste horário
     * dos últimos [PERIOD_DAYS] dias; sem nenhuma, o dia todo; sem nenhuma, só o lugar (0 chamadas).
     */
    fun placeInfo(points: List<HeatPoint>, place: MyPlace, now: Long, zone: ZoneId = ZoneId.systemDefault()): ZoneInfo {
        for (hours in listOf(hoursAround(now, zone), null)) {
            val filter = HeatFilter(metric = HeatMetric.CALLS, period = HeatPeriod.DAYS_30, hours = hours)
            val inside = HeatPoints.filter(points, filter, now, zone).filter { place.covers(it.point) }
            if (inside.isEmpty()) continue
            return ZoneInfo(
                target = place.target,
                calls = inside.size,
                accepted = inside.count { it.accepted },
                perKm = inside.mapNotNull { it.perKm }.averageOrNull(),
                perHour = inside.mapNotNull { it.perHour }.averageOrNull(),
                profit = inside.mapNotNull { it.profit }.averageOrNull(),
                price = inside.map { it.price }.averageOrNull(),
                topCategory = inside.mapNotNull { it.category }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
                hours = hours,
                kind = place.kind,
                placeName = place.name,
            )
        }
        return ZoneInfo(target = place.target, calls = 0, accepted = 0, kind = place.kind, placeName = place.name)
    }

    private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()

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
        mineLabel(info)?.let { out.add("⭐ $it") }
        val whenText = info.hours?.takeUnless { it.isAll }?.let { "das ${it.label}" } ?: "no dia todo"
        val where = distanceKm?.let { "📍 ${distance(it)} daqui" }
        val calls = if (info.calls == 1) "1 chamada" else "${info.calls} chamadas"
        val around = info.nearby?.takeIf { it >= info.calls + 1 }?.let { " (~${it.toInt()} por perto)" } ?: ""
        val period = if (info.periodDays > 0) "últimos ${info.periodDays} dias" else "todo o histórico"
        if (info.calls > 0 || info.kind == PlaceKind.HEAT) {
            out.add(listOfNotNull(where, "$calls$around $whenText, $period").joinToString(" · "))
        } else {
            // Lugar do motorista sem oferta registrada ali: vale pela marcação dele.
            out.add(listOfNotNull(where, "sem ofertas registradas ali ainda").joinToString(" · "))
        }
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

    /** Linha de cima do pop-up para o lugar do motorista (o nome da zona vai no título; null = mapa de calor). */
    fun mineLabel(info: ZoneInfo): String? = when (info.kind) {
        PlaceKind.HEAT -> null
        PlaceKind.MY_ZONE -> "Sua zona de alta demanda"
        PlaceKind.MY_PIN -> "Seu pin de alta demanda"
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
