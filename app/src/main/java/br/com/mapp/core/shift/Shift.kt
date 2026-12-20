package br.com.mapp.core.shift

import br.com.mapp.core.geo.Geo
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.TripStage
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.repo.OfferRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/*
 * Monitor de jornada (Kotlin puro): o motorista dá "play" no ícone "M", o MApp soma os km pelo GPS e
 * as corridas que ele marca como pegas. Persistência e GPS ficam em overlay/ShiftTracker.
 */

/**
 * Corrida pega durante a jornada (valores da oferta lida na tela). [finished] = false: aceita e ainda
 * em andamento — não entra no ganho/lucro até ser finalizada (se for cancelada, nunca entra).
 */
data class ShiftTrip(
    val atMillis: Long,
    val platform: Platform,
    val category: String?,
    val price: Double,
    val pickupKm: Double?,
    val tripKm: Double?,
    val finished: Boolean = true,
    /** Km rodados de verdade (GPS) indo buscar o passageiro: do aceite até o embarque. */
    val gpsPickupKm: Double = 0.0,
    /** Km rodados de verdade (GPS) com o passageiro: do embarque até a corrida finalizar. */
    val gpsTripKm: Double = 0.0,
    /** Passageiro já embarcou (os km do GPS passam a ser da viagem). */
    val boarded: Boolean = false,
    /**
     * Meta do dia já batida: o que a corrida deixou (valor − % dos fixos) foi **abater o custo fixo do
     * mês** em vez de somar no lucro do dia (`core/goal/GoalAdvance`). Conta como custo fixo pago
     * ([ShiftMath.fixedCostOf]) e baixa a % dos fixos dos próximos dias ([FixedPlan]).
     */
    val fixedExtra: Double = 0.0,
) {
    /** Km da busca: o do GPS quando mediu, senão o anunciado na oferta. */
    val realPickupKm: Double? get() = if (gpsPickupKm >= MIN_GPS_KM) gpsPickupKm else pickupKm

    /** Km da viagem: o do GPS quando mediu, senão o anunciado na oferta. */
    val realTripKm: Double? get() = if (gpsTripKm >= MIN_GPS_KM) gpsTripKm else tripKm

    companion object {
        /** Abaixo disso o GPS não mediu a corrida (ruído): vale o km da oferta. */
        const val MIN_GPS_KM = 0.05

        fun from(offer: RawOffer, atMillis: Long, finished: Boolean = true) = ShiftTrip(
            atMillis = atMillis,
            platform = offer.platform,
            category = offer.category,
            price = offer.price,
            pickupKm = offer.pickupKm,
            tripKm = offer.tripKm,
            finished = finished,
        )

        /** Nome do tipo gravado por versão antiga: "Elétrico" agora é "Electric", como na Uber. */
        fun categoryName(saved: String?): String? = when (saved) {
            null, "" -> null
            "Elétrico" -> "Electric"
            else -> saved
        }
    }
}

/**
 * Jornada em andamento. [resumedAt] = null → pausada (com [kmWhilePaused], só o relógio). [activeMs] =
 * tempo trabalhado antes do último play; o tempo corrente é somado em [elapsedMs].
 */
data class Shift(
    val startedAt: Long,
    val activeMs: Long = 0,
    val resumedAt: Long? = startedAt,
    val gpsKm: Double = 0.0,
    val trips: List<ShiftTrip> = emptyList(),
    /** Custo/km do veículo (desgaste) no momento em que a jornada foi encerrada (null = usar o atual). */
    val costPerKm: Double? = null,
    /**
     * Divisão do custo por item de Custos fixos (combustível, manutenção, seguro...) gravada ao encerrar.
     * null = jornada encerrada antes de o MApp guardar a divisão.
     */
    val costParts: List<CostPart>? = null,
    /** Quando foi encerrada (null = aberta, ou gravada por versão antiga). */
    val endedAt: Long? = null,
    /**
     * **Legado:** R$ de custo fixo por corrida finalizada, gravado pelas versões que rateavam o fixo por
     * corrida. Nunca mais é gravado (vale [fixedShare]); jornada antiga com ele continua somando
     * corridas finalizadas × este valor. Encerrada antes dos custos fixos ([costPerKm] gravado, este e
     * [fixedShare] null) = 0: o custo/km dela já incluía tudo.
     */
    val fixedPerRide: Double? = null,
    /**
     * Custos fixos como fração do valor das corridas finalizadas (0,25 = 25%), gravada ao encerrar
     * (null = jornada aberta, que usa a do dia, ou gravada antes — ver [fixedPerRide]).
     */
    val fixedShare: Double? = null,
    /**
     * Pausa **só do relógio** (pausa sozinha por offline, [OfflinePause]; pedido do dono, 30/11/2026): o
     * tempo para, mas o GPS continua somando km e o custo do desgaste continua subindo. Sai ao retomar
     * ou encerrar. false = rodando, ou pausa normal (⏸ ou copiloto parado: tempo e km param).
     */
    val kmWhilePaused: Boolean = false,
) {
    val paused: Boolean get() = resumedAt == null

    /** O GPS soma km: jornada rodando ou pausada só no relógio ([kmWhilePaused]). */
    val countsKm: Boolean get() = !paused || kmWhilePaused

    /** Valor bruto das corridas finalizadas (a base dos custos fixos da jornada). */
    val finishedGross: Double get() = trips.filter { it.finished }.sumOf { it.price }

    /** Lucro acima da meta que as corridas finalizadas mandaram para o custo fixo do mês ([ShiftTrip.fixedExtra]). */
    val fixedExtra: Double get() = trips.filter { it.finished }.sumOf { it.fixedExtra }

    /** A corrida ([atMillis] + [platform]) mandou [amount] para o custo fixo do mês (meta batida). */
    fun withFixedExtra(atMillis: Long, platform: Platform, amount: Double): Shift {
        val i = trips.indexOfFirst { it.atMillis == atMillis && it.platform == platform }
        if (i < 0) return this
        return copy(trips = trips.mapIndexed { j, t -> if (j == i) t.copy(fixedExtra = max(0.0, amount)) else t })
    }

    fun elapsedMs(now: Long): Long = activeMs + (resumedAt?.let { max(0, now - it) } ?: 0)

    fun pause(now: Long): Shift =
        if (paused) this else copy(activeMs = elapsedMs(now), resumedAt = null, kmWhilePaused = false)

    fun resume(now: Long): Shift = if (paused) copy(resumedAt = now, kmWhilePaused = false) else this

    /**
     * Km do GPS: entram na jornada e, **a partir do aceite**, na corrida em andamento (a aceita mais
     * antiga ainda aberta — a da fila só começa a contar quando a atual acaba, sem contar em dobro):
     * busca até o embarque, viagem depois dele.
     */
    fun addKm(km: Double): Shift {
        if (km <= 0) return this
        val i = trips.indexOfFirst { !it.finished }
        val next = copy(gpsKm = gpsKm + km)
        if (i < 0) return next
        val t = trips[i]
        val updated = if (t.boarded) t.copy(gpsTripKm = t.gpsTripKm + km) else t.copy(gpsPickupKm = t.gpsPickupKm + km)
        return next.copy(trips = trips.mapIndexed { j, x -> if (j == i) updated else x })
    }

    /** Passageiro embarcou na corrida aberta mais antiga ([platform], ou de qualquer app). */
    fun markBoarded(platform: Platform? = null): Shift {
        val i = trips.indexOfFirst { !it.finished && (platform == null || it.platform == platform) }
        if (i < 0 || trips[i].boarded) return this
        return copy(trips = trips.mapIndexed { j, t -> if (j == i) t.copy(boarded = true) else t })
    }

    fun addTrip(trip: ShiftTrip): Shift = copy(trips = trips + trip)

    fun undoLastTrip(): Shift = copy(trips = trips.dropLast(1))

    /** Corrida aceita mais recente que ainda não terminou (null = nenhuma). */
    val pendingTrip: ShiftTrip? get() = trips.lastOrNull { !it.finished }

    private val pendingIndex: Int get() = trips.indexOfLast { !it.finished }

    /**
     * Próxima a terminar: a aceita mais ANTIGA ainda aberta. Com corrida aceita durante outra viagem
     * há duas abertas, e a que termina primeiro é a que já estava em andamento.
     */
    val nextToFinish: ShiftTrip? get() = trips.firstOrNull { !it.finished }

    /**
     * Corrida em andamento terminou ([nextToFinish]): passa a contar no ganho/lucro. Com [platform],
     * a mais antiga aberta daquele app (Uber e 99 ligados juntos).
     */
    fun finishPending(platform: Platform? = null): Shift {
        val i = trips.indexOfFirst { !it.finished && (platform == null || it.platform == platform) }
        if (i < 0) return this
        return copy(trips = trips.mapIndexed { j, t -> if (j == i) t.copy(finished = true) else t })
    }

    /** Corrida em andamento foi cancelada: sai da jornada (a mais recente; com [platform], daquele app). */
    fun cancelPending(platform: Platform? = null): Shift {
        val i = if (platform == null) pendingIndex else trips.indexOfLast { !it.finished && it.platform == platform }
        if (i < 0) return this
        return copy(trips = trips.filterIndexed { j, _ -> j != i })
    }

    /**
     * Fecha a corrida aberta [atMillis] + [platform] (a que ficou em andamento numa jornada encerrada —
     * [StrandedRides]): [finished] = true entra no ganho/lucro; false sai da jornada. Sem ela, nada muda.
     */
    fun closeTrip(atMillis: Long, platform: Platform, finished: Boolean): Shift {
        val i = trips.indexOfFirst { !it.finished && it.atMillis == atMillis && it.platform == platform }
        if (i < 0) return this
        return if (finished) {
            copy(trips = trips.mapIndexed { j, t -> if (j == i) t.copy(finished = true) else t })
        } else {
            copy(trips = trips.filterIndexed { j, _ -> j != i })
        }
    }

    /** Corrida aberta mais antiga de [platform] (null = de qualquer app). */
    fun nextToFinish(platform: Platform?): ShiftTrip? =
        trips.firstOrNull { !it.finished && (platform == null || it.platform == platform) }

    /** Corrida aberta mais recente de [platform] (null = de qualquer app). */
    fun pendingTrip(platform: Platform?): ShiftTrip? =
        trips.lastOrNull { !it.finished && (platform == null || it.platform == platform) }

    /**
     * Posição da corrida desta oferta na jornada: mesma plataforma e valor, contada perto do horário
     * em que a oferta apareceu ([offerAt]) — a mais perto dele, se houver mais de uma. -1 = não está.
     * A janela cobre a corrida da fila, contada só quando a viagem atual acaba (até 60 min depois).
     */
    fun tripIndexFor(platform: Platform, price: Double, offerAt: Long): Int {
        var best = -1
        var bestGap = Long.MAX_VALUE
        trips.forEachIndexed { i, t ->
            if (t.platform != platform || abs(t.price - price) >= 0.005) return@forEachIndexed
            if (t.atMillis !in (offerAt - MATCH_BEFORE_MS)..(offerAt + MATCH_AFTER_MS)) return@forEachIndexed
            val gap = abs(t.atMillis - offerAt)
            if (gap < bestGap) {
                best = i
                bestGap = gap
            }
        }
        return best
    }

    /**
     * A corrida desta oferta já está na jornada? Mesma plataforma e valor, contada entre a oferta
     * aparecer ([offerAt]) e [until]. Corrida contada antes da oferta é outra (duas de tarifa mínima
     * seguidas). Evita somar em dobro no +1 e no "Não foi cancelada".
     */
    fun hasTripSince(platform: Platform, price: Double, offerAt: Long, until: Long): Boolean = trips.any {
        it.platform == platform && abs(it.price - price) < 0.005 && it.atMillis in offerAt..until
    }

    /**
     * Marcação manual no histórico: coloca a corrida (se ainda não está) ou tira. Marcar como aceita
     * depois do fato = corrida feita, então ela entra (ou fica) como finalizada.
     */
    fun withTrip(trip: ShiftTrip, offerAt: Long, present: Boolean): Shift {
        val i = tripIndexFor(trip.platform, trip.price, offerAt)
        return when {
            present && i < 0 -> copy(trips = (trips + trip.copy(finished = true)).sortedBy { it.atMillis })
            present && !trips[i].finished -> copy(trips = trips.mapIndexed { j, t -> if (j == i) t.copy(finished = true) else t })
            !present && i >= 0 -> copy(trips = trips.filterIndexed { j, _ -> j != i })
            else -> this
        }
    }

    companion object {
        /**
         * Corrida contada até 1 min antes / 60 min depois da oferta é a mesma corrida (60 min = o tempo
         * que a oferta da fila fica na memória do aceite; com 20 min, desmarcar a corrida da fila em
         * Ofertas não a tirava da jornada e marcar punha outra).
         */
        const val MATCH_BEFORE_MS = 60_000L
        const val MATCH_AFTER_MS = 60 * 60_000L
    }
}

/** O que a jornada automática faz quando uma corrida começa. */
enum class AutoShiftAction { NONE, START, RESUME }

/**
 * Jornada automática: quando a corrida começa (indo buscar o passageiro ou já a bordo), a jornada
 * acompanha sozinha — abre uma nova se não havia nenhuma e continua a que ficou pausada, para a
 * corrida e os km entrarem nos números do dia. Encerrar continua sendo só do motorista.
 */
object AutoShift {
    /**
     * [rideStarted] = o acompanhamento reconheceu uma corrida começando (oferta contada, passageiro
     * novo na tela ou embarque). Tela de fim e tela inicial nunca abrem jornada.
     */
    fun action(
        shift: Shift?,
        stage: TripStage,
        rideStarted: Boolean,
        enabled: Boolean = true,
    ): AutoShiftAction {
        if (!enabled || !rideStarted) return AutoShiftAction.NONE
        if (stage != TripStage.ACCEPTED && stage != TripStage.ON_TRIP) return AutoShiftAction.NONE
        return when {
            shift == null -> AutoShiftAction.START
            shift.paused -> AutoShiftAction.RESUME
            else -> AutoShiftAction.NONE
        }
    }
}

/**
 * Aviso de **corrida iniciada** (bolha estourando no som + faíscas no ícone "M"): toca uma vez
 * quando o acompanhamento reconhece a corrida começando — indo buscar o passageiro ("Encontro com
 * <nome>") ou já a bordo, quando o aceite não foi lido. Tela de fim e tela inicial nunca avisam, e
 * [MIN_GAP_MS] evita repetir no mesmo aceite (a tela de busca e a de embarque chegam seguidas).
 */
object RideStartCue {
    const val MIN_GAP_MS = 25_000L

    /**
     * [rideStarted] = o acompanhamento reconheceu uma corrida começando (oferta contada, passageiro
     * novo na tela ou embarque); [lastCueAtMs] = quando o aviso tocou pela última vez (null = nunca).
     */
    fun shouldCue(stage: TripStage, rideStarted: Boolean, lastCueAtMs: Long?, nowMs: Long): Boolean {
        if (!rideStarted) return false
        if (stage != TripStage.ACCEPTED && stage != TripStage.ON_TRIP) return false
        return lastCueAtMs == null || nowMs - lastCueAtMs >= MIN_GAP_MS
    }
}

data class CategoryShare(val label: String, val count: Int, val percent: Double, val revenue: Double)

data class ShiftSummary(
    val hours: Double,
    val trips: Int,
    val revenue: Double,
    /** Km rodados no total: GPS (ou a soma das corridas, se o GPS somou menos). */
    val totalKm: Double,
    /** Km com passageiro (trecho da viagem das corridas pegas). */
    val kmWithTrip: Double,
    /** Km sem passageiro (busca + rodando vazio). */
    val kmWithoutTrip: Double,
    /** Custo do carro: desgaste dos km + custos fixos das corridas finalizadas ([fixedCost]). */
    val cost: Double,
    val profit: Double,
    val perKm: Double?,
    val perHour: Double?,
    val avgTripKm: Double?,
    val categories: List<CategoryShare>,
    /** Corridas aceitas ainda em andamento (fora do ganho/lucro até finalizar). */
    val pendingTrips: Int = 0,
    /** Parte do [cost] que é custo fixo (% do valor das corridas finalizadas). */
    val fixedCost: Double = 0.0,
    /** Parte do [revenue] que veio de lançamentos de Financeiro (ganho extra da Uber, ganhos lançados). */
    val launchedIncome: Double = 0.0,
    /** Parte do [cost] que veio de gastos lançados em Financeiro ([ShiftLaunches]). */
    val launchedExpenses: Double = 0.0,
)

object ShiftMath {

    /**
     * [costPerKm] (desgaste) e [fixedShare] (custos fixos, fração do valor) valem só se a jornada não
     * guardou os seus (gravados ao encerrar). Ganho/lucro: só corridas finalizadas. Custo =
     * **desgaste**: km do GPS × custo/km (sobe a cada trecho rodado; sem GPS, os km das corridas
     * finalizadas) + **fixos**: % do valor de cada corrida finalizada (aceita ou em andamento não
     * desconta; cancelada nunca) — regra em [fixedCostOf].
     */
    fun summary(shift: Shift, costPerKm: Double, now: Long, fixedShare: Double = 0.0): ShiftSummary {
        val costPerKm = shift.costPerKm ?: costPerKm
        val trips = shift.trips.filter { it.finished }
        val revenue = trips.sumOf { it.price }
        val withTrip = trips.sumOf { it.realTripKm ?: 0.0 }
        val total = kmOf(shift)
        val hours = shift.elapsedMs(now) / 3_600_000.0
        val fixedCost = fixedCostOf(shift, fixedShare)
        val cost = total * costPerKm + fixedCost
        val withKm = trips.mapNotNull { it.realTripKm }
        return ShiftSummary(
            hours = hours,
            trips = trips.size,
            revenue = revenue,
            totalKm = total,
            kmWithTrip = withTrip,
            kmWithoutTrip = max(0.0, total - withTrip),
            cost = cost,
            profit = revenue - cost,
            perKm = if (total >= 0.1 && trips.isNotEmpty()) revenue / total else null,
            perHour = if (hours >= 1.0 / 60 && trips.isNotEmpty()) revenue / hours else null,
            avgTripKm = if (withKm.isNotEmpty()) withKm.average() else null,
            categories = categories(trips),
            pendingTrips = shift.trips.size - trips.size,
            fixedCost = fixedCost,
        )
    }

    /** Km da jornada: os do GPS (sobem a cada trecho rodado); sem GPS, os km das corridas finalizadas. */
    fun kmOf(shift: Shift): Double {
        if (shift.gpsKm > 0) return shift.gpsKm
        return shift.trips.filter { it.finished }.sumOf { (it.realPickupKm ?: 0.0) + (it.realTripKm ?: 0.0) }
    }

    /**
     * Custos fixos que a jornada desconta (a regra do [summary], usada também pelo rateio do mês em
     * [FixedPlan]): [Shift.fixedShare] gravada × bruto das finalizadas; senão o legado
     * [Shift.fixedPerRide] × finalizadas; senão, encerrada antes dos fixos ([Shift.costPerKm] gravado)
     * = 0; aberta = bruto × [fixedShare] (a % do dia). **Mais** o lucro acima da meta que foi abater o
     * custo fixo do mês ([Shift.fixedExtra]).
     */
    fun fixedCostOf(shift: Shift, fixedShare: Double = 0.0): Double = shift.fixedExtra + when {
        shift.fixedShare != null -> shift.finishedGross * shift.fixedShare
        shift.fixedPerRide != null -> shift.trips.count { it.finished } * shift.fixedPerRide
        shift.costPerKm != null -> 0.0
        else -> shift.finishedGross * fixedShare
    }

    /**
     * % de corridas por tipo (UberX, Comfort, Black, Electric...), da mais comum para a menos. Só
     * corridas com o tipo lido entram (sem grupo "Outros"); o tipo que falta é completado pelo
     * histórico de ofertas ([TripCategories]).
     */
    fun categories(trips: List<ShiftTrip>): List<CategoryShare> {
        val known = trips.filter { !it.category.isNullOrBlank() }
        if (known.isEmpty()) return emptyList()
        return known.groupBy { it.category!! }
            .map { (label, list) ->
                CategoryShare(label, list.size, list.size * 100.0 / known.size, list.sumOf { it.price })
            }
            .sortedWith(compareByDescending<CategoryShare> { it.count }.thenByDescending { it.revenue })
    }

    /** Soma de várias jornadas (histórico: semana, mês). */
    fun combine(list: List<ShiftSummary>): ShiftSummary {
        val revenue = list.sumOf { it.revenue }
        val total = list.sumOf { it.totalKm }
        val hours = list.sumOf { it.hours }
        val trips = list.sumOf { it.trips }
        val withTrip = list.sumOf { it.kmWithTrip }
        val cost = list.sumOf { it.cost }
        val tripsWithKm = list.sumOf { s -> if (s.avgTripKm != null && s.avgTripKm > 0) s.kmWithTrip / s.avgTripKm else 0.0 }
        val grouped = list.flatMap { it.categories }.groupBy { it.label }
            .map { (label, c) -> CategoryShare(label, c.sumOf { it.count }, 0.0, c.sumOf { it.revenue }) }
        val known = grouped.sumOf { it.count } // só corridas com o tipo lido
        val cats = grouped.map { it.copy(percent = if (known > 0) it.count * 100.0 / known else 0.0) }
            .sortedWith(compareByDescending<CategoryShare> { it.count }.thenByDescending { it.revenue })
        return ShiftSummary(
            hours = hours,
            trips = trips,
            revenue = revenue,
            totalKm = total,
            kmWithTrip = withTrip,
            kmWithoutTrip = max(0.0, total - withTrip),
            cost = cost,
            profit = revenue - cost,
            perKm = if (total >= 0.1 && trips > 0) revenue / total else null,
            perHour = if (hours >= 1.0 / 60 && trips > 0) revenue / hours else null,
            avgTripKm = if (tripsWithKm >= 0.5) withTrip / tripsWithKm else null,
            categories = cats,
            pendingTrips = list.sumOf { it.pendingTrips },
            fixedCost = list.sumOf { it.fixedCost },
            launchedIncome = list.sumOf { it.launchedIncome },
            launchedExpenses = list.sumOf { it.launchedExpenses },
        )
    }

    /**
     * Jornada de uma corrida de [at] (marcada como aceita no histórico ou inserida à mão):
     * 1. a que estava rodando nesse horário — a atual a partir do início; a encerrada entre o início e
     *    o fim ([endOf]);
     * 2. fora de todas, a **do mesmo dia** mais perto no tempo. É o caso da viagem que o MApp não pegou
     *    (sem a leitura a jornada não abriu sozinha e começou depois dela) e da oferta vista segundos
     *    antes de a jornada automática abrir: entram na jornada de hoje, nunca na encerrada de ontem
     *    (que fica fora do dia e esconde a corrida dos números de hoje).
     * null = nenhuma jornada no dia: a corrida conta solta ([PeriodMath.looseOffers]).
     * [history] da mais nova para a mais antiga.
     */
    fun ownerOf(at: Long, current: Shift?, history: List<Shift>, zone: ZoneId = ZoneId.systemDefault()): Shift? {
        current?.takeIf { at >= it.startedAt }?.let { return it }
        history.firstOrNull { at in it.startedAt..endOf(it) }?.let { return it }
        return (listOfNotNull(current) + history)
            .filter { sameDay(it.startedAt, at, zone) || (it !== current && sameDay(endOf(it), at, zone)) }
            .minByOrNull { if (at < it.startedAt) it.startedAt - at else at - endOf(it) }
    }

    /** Fim de uma jornada encerrada (gravada por versão antiga, sem [Shift.endedAt]: início + tempo trabalhado). */
    fun endOf(s: Shift): Long = s.endedAt ?: (s.startedAt + s.activeMs)

    /**
     * Jornada "do dia" mostrada junto ao ícone "M": a atual (mesmo que tenha começado ontem) ou,
     * sem jornada aberta, a última encerrada se ela começou hoje.
     */
    fun ofToday(current: Shift?, last: Shift?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Shift? =
        current ?: last?.takeIf { sameDay(it.startedAt, now, zone) }

    /**
     * Custos do veículo mudaram: as jornadas que começaram hoje (já encerradas, com o custo/km
     * guardado) passam a usar [costPerKm], [fixedShare] (% do valor) e a divisão [parts]. Dias
     * anteriores ficam com os custos daquele dia.
     */
    fun withCostToday(
        list: List<Shift>,
        costPerKm: Double,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        parts: List<CostPart>? = null,
        fixedShare: Double = 0.0,
    ): List<Shift> =
        withCostOn(list, Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), costPerKm, zone, parts, fixedShare)

    /**
     * Igual a [withCostToday] para as jornadas que começaram em [day] — o dia de trabalho, que com a
     * jornada aberta desde ontem ainda é ontem. Todas as corridas do dia usam a mesma % do valor (o
     * legado [Shift.fixedPerRide] dessas jornadas sai).
     */
    fun withCostOn(
        list: List<Shift>,
        day: LocalDate,
        costPerKm: Double,
        zone: ZoneId = ZoneId.systemDefault(),
        parts: List<CostPart>? = null,
        fixedShare: Double = 0.0,
    ): List<Shift> = list.map {
        if (it.costPerKm != null && Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == day) {
            it.copy(costPerKm = costPerKm, fixedShare = fixedShare, fixedPerRide = null, costParts = parts ?: it.costParts)
        } else {
            it
        }
    }

    fun sameDay(a: Long, b: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(a).atZone(zone).toLocalDate() == Instant.ofEpochMilli(b).atZone(zone).toLocalDate()

    /** Linhas de texto do resumo (ícone "M" e tela inicial). */
    fun lines(s: ShiftSummary): List<String> = buildList {
        add("⏱ ${duration(s.hours)} · ${s.trips} corrida${if (s.trips == 1) "" else "s"}")
        if (s.pendingTrips > 0) add("🚕 ${s.pendingTrips} em andamento · soma no lucro ao finalizar")
        add("💰 Ganho ${money(s.revenue)} · Custo ${money(s.cost)}")
        add("${if (s.profit >= 0) "✅" else "🔻"} Lucro ${money(s.profit)}")
        add("🚗 ${km(s.totalKm)} rodados")
        add("    com passageiro ${km(s.kmWithTrip)} · sem ${km(s.kmWithoutTrip)}")
        add("R$/km ${s.perKm?.let { num(it, 2) } ?: "—"} · R$/h ${s.perHour?.let { num(it, 2) } ?: "—"}")
        add("Média por corrida ${s.avgTripKm?.let { km(it) } ?: "—"}")
        if (s.categories.isNotEmpty()) {
            add(s.categories.joinToString(" · ") { "${it.label} ${num(it.percent, 0)}%" })
        }
    }

    fun duration(hours: Double): String {
        val min = (hours * 60).toLong()
        return "${min / 60}h" + String.format(Locale.ROOT, "%02dm", min % 60)
    }

    fun money(v: Double): String = "R$ " + num(v, 2)
    fun km(v: Double): String = num(v, 1) + " km"
    fun num(v: Double, decimals: Int): String = String.format(PT_BR, "%.${decimals}f", v)

    private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
}

/**
 * Totais de um período (dia, semana da Uber, mês). É a MESMA conta em todas as telas — tela inicial,
 * Aceitas hoje, Ganhos e gastos e Relatórios —, então os números batem entre elas.
 */
data class PeriodTotals(
    /** Corridas finalizadas nas jornadas + corridas aceitas fora de jornada. */
    val rides: Int = 0,
    val ridesGross: Double = 0.0,
    /** Ganhos lançados à mão em Ganhos e gastos. */
    val manualIncome: Double = 0.0,
    /** Corridas aceitas ainda em andamento (entram no ganho ao finalizar). */
    val pendingRides: Int = 0,
    /** Km rodados: GPS das jornadas (com e sem passageiro) + km das corridas fora de jornada. */
    val km: Double = 0.0,
    val kmWithTrip: Double = 0.0,
    /** Tempo trabalhado: jornadas (sem as pausas) + tempo das corridas fora de jornada. */
    val hours: Double = 0.0,
    /**
     * Custo do carro: desgaste (km rodados × custo/km) + custos fixos ([fixedCost]: % do valor das
     * corridas finalizadas das jornadas).
     */
    val carCost: Double = 0.0,
    /** Gastos lançados à mão. */
    val expenses: Double = 0.0,
    val avgTripKm: Double? = null,
    val categories: List<CategoryShare> = emptyList(),
    val shifts: Int = 0,
    /**
     * [carCost] dividido pelos itens de Custos fixos (combustível, manutenção, depreciação, extras),
     * na ordem da tela. Vazio quando o [PeriodMath.totals] não recebeu os itens.
     */
    val carCostItems: List<CostAmount> = emptyList(),
    /** [expenses] por categoria do lançamento. */
    val expenseItems: List<CostAmount> = emptyList(),
    /** Alguma jornada antiga (sem a divisão gravada) foi dividida pelos Custos fixos de hoje. */
    val splitEstimated: Boolean = false,
    /**
     * Parte do [carCost] que é custo fixo (seguro, financiamento...): no dia de hoje, o que as corridas
     * deixaram depois do desgaste até a meta de custo fixo do dia ([FixedFill], pago primeiro); nos dias
     * anteriores, a fração gravada em cada jornada. Mais o lucro acima das metas que abateu o mês.
     */
    val fixedCost: Double = 0.0,
    /**
     * % efetiva dos custos fixos no período (0,25 = 25%): [fixedCost] sem o [goalExtra] ÷ bruto das
     * corridas finalizadas das jornadas (as de fora de jornada não pagam fixo). null sem custo fixo.
     */
    val fixedShare: Double? = null,
    /**
     * Parte do [fixedCost] que veio do lucro acima da meta do dia (meta batida: as corridas seguintes
     * abatem o custo fixo do mês — [ShiftTrip.fixedExtra]).
     */
    val goalExtra: Double = 0.0,
) {
    /** Parte do [carCost] que é desgaste (km × custo/km). */
    val kmCost: Double get() = carCost - fixedCost
    /** Valor bruto: tudo o que entrou, sem tirar custos. */
    val gross: Double get() = ridesGross + manualIncome
    val cost: Double get() = carCost + expenses
    /** Valor líquido: bruto − custo do carro − gastos lançados. */
    val net: Double get() = gross - cost
    val kmWithoutTrip: Double get() = max(0.0, km - kmWithTrip)
    private val hasKm: Boolean get() = km >= 0.1 && gross > 0
    private val hasTime: Boolean get() = hours >= 1.0 / 60 && gross > 0
    val perKm: Double? get() = if (hasKm) gross / km else null
    val netPerKm: Double? get() = if (hasKm) net / km else null
    val perHour: Double? get() = if (hasTime) gross / hours else null
    val netPerHour: Double? get() = if (hasTime) net / hours else null
    /** Custo/km efetivo do período, com os custos fixos (jornadas encerradas guardam o custo/km do dia). */
    val carCostPerKm: Double? get() = if (km > 0) carCost / km else null
    /** Custo/km do desgaste no período (sem os custos fixos). */
    val kmCostPerKm: Double? get() = if (km > 0) kmCost / km else null
    val isEmpty: Boolean
        get() = rides == 0 && pendingRides == 0 && shifts == 0 && manualIncome <= 0.0 && expenses <= 0.0
}

object PeriodMath {
    /**
     * Soma o período [from]..[to] sem contar nada duas vezes:
     * - jornadas que COMEÇARAM no período: corridas finalizadas, km do GPS, tempo e custo
     *   ([ShiftMath.summary]). Dentro do horário de uma jornada, ela manda: corrida cancelada lá não
     *   conta, mesmo que tenha ficado marcada como aceita no histórico de ofertas;
     * - corridas marcadas como aceitas no histórico FORA de qualquer jornada: valor, km (busca + viagem)
     *   e tempo da oferta, custo = km × [costPerKm] (os custos fixos são rateados só pelo valor das
     *   corridas das jornadas — [FixedPlan] —, para a soma do mês bater com o total);
     * - lançamentos manuais: ganho soma no bruto (km informado soma nos km e no custo do carro), gasto
     *   soma nos custos.
     * [current] = jornada aberta (vale até [now]); [history] = encerradas.
     * [parts] = itens do custo de agora ([CostSplit.parts]): dividem o custo do carro item a item
     * ([PeriodTotals.carCostItems]). Jornada encerrada usa a divisão que gravou; sem ela, a de agora.
     * [fixedShare] = custos fixos em fração do valor das corridas finalizadas, para a jornada aberta (a
     * encerrada usa a sua) quando não há [fill].
     * [fill] = meta de custo fixo do dia de trabalho ([FixedPlan.fillFor]), **paga primeiro**: as jornadas
     * desse dia (aberta e encerradas) descontam agora o que o bruto delas deixa depois do desgaste e do
     * abatido, até a meta ([FixedPlan.dayShare]) — o lucro do dia não fica negativo por causa dos fixos.
     */
    fun totals(
        from: Long,
        to: Long,
        current: Shift?,
        history: List<Shift>,
        offers: List<OfferRecord>,
        entries: List<FinanceEntry>,
        costPerKm: Double,
        now: Long,
        parts: List<CostPart> = emptyList(),
        fixedShare: Double = 0.0,
        fill: FixedFill? = null,
        zone: ZoneId = ZoneId.systemDefault(),
    ): PeriodTotals {
        val spans = shiftSpans(current, history, now)
        // Custo fixo do dia pago primeiro: as jornadas do dia usam a fração do bruto de agora.
        val dayShare = fill?.let { FixedPlan.dayShare(it, spans.map { s -> s.first }, costPerKm, zone) }
        val onFillDay = { s: Shift -> fill != null && FixedPlan.dateOf(s.startedAt, zone) == fill.day }
        val inPeriod = spans.map { it.first }.filter { it.startedAt in from..to }.map { s ->
            if (dayShare != null && s.costPerKm != null && onFillDay(s)) s.copy(fixedShare = dayShare, fixedPerRide = null) else s
        }
        val pairs = inPeriod.map {
            it to ShiftMath.summary(it, costPerKm, now, if (dayShare != null && onFillDay(it)) dayShare else fixedShare)
        }
        val summaries = pairs.map { it.second }

        val loose = looseOffers(from, to, spans, offers)
        val looseKm = loose.sumOf { offerKm(it) }
        val looseHours = loose.sumOf { it.evaluated.metrics.totalMin ?: 0 } / 60.0

        val inRange = entries.filter { it.atMillis in from..to }
        val income = inRange.filter { it.kind == EntryKind.INCOME }
        val manualKm = income.sumOf { e -> e.km?.takeIf { it > 0 } ?: 0.0 }

        val rides = inPeriod.flatMap { s -> s.trips.filter { it.finished } } +
            loose.map { ShiftTrip.from(it.evaluated.raw, it.evaluated.raw.capturedAt) }
        val tripKms = rides.mapNotNull { it.realTripKm }
        val fixedCost = summaries.sumOf { it.fixedCost }
        val goalExtra = inPeriod.sumOf { it.fixedExtra }
        val shiftsGross = summaries.sumOf { it.revenue } // base dos fixos: só as corridas das jornadas
        val expenseList = inRange.filter { it.kind == EntryKind.EXPENSE }

        // Custo do carro item a item: cada jornada pela divisão que gravou ao encerrar; jornada antiga
        // (sem divisão) e o que rodou fora de jornada, pelos Custos fixos de agora.
        val nowPerKm = parts.sumOf { it.perKm }
        var estimated = false
        val carItems = if (parts.isEmpty()) emptyList() else {
            val items = pairs.flatMap { (s, sum) ->
                val stored = s.costParts
                if (stored == null && s.costPerKm != null && sum.cost > 0 && abs(s.costPerKm - nowPerKm) > 0.0005) {
                    estimated = true
                }
                CostSplit.split(sum.cost - sum.fixedCost, stored ?: parts) +
                    CostSplit.splitFixed(sum.fixedCost, stored ?: parts)
            } + CostSplit.split((looseKm + manualKm) * costPerKm, parts)
            CostSplit.merge(items)
        }
        return PeriodTotals(
            rides = rides.size,
            ridesGross = rides.sumOf { it.price },
            manualIncome = income.sumOf { it.amount },
            pendingRides = inPeriod.sumOf { s -> s.trips.count { !it.finished } },
            km = summaries.sumOf { it.totalKm } + looseKm + manualKm,
            kmWithTrip = tripKms.sum(),
            hours = summaries.sumOf { it.hours } + looseHours,
            carCost = summaries.sumOf { it.cost } + (looseKm + manualKm) * costPerKm,
            expenses = expenseList.sumOf { it.amount },
            avgTripKm = if (tripKms.isNotEmpty()) tripKms.average() else null,
            categories = ShiftMath.categories(rides),
            shifts = inPeriod.size,
            carCostItems = carItems,
            expenseItems = expenseList.groupBy { it.category.trim().ifEmpty { "Outros" } }
                .map { (category, list) -> CostAmount(category, list.sumOf { it.amount }) },
            splitEstimated = estimated,
            fixedCost = fixedCost,
            // A % é a regra do rateio: o lucro acima da meta que abateu os fixos fica de fora (vem em goalExtra).
            fixedShare = (fixedCost - goalExtra).let { byShare ->
                if (byShare > 0.005 && shiftsGross > 0) byShare / shiftsGross else null
            },
            goalExtra = goalExtra,
        )
    }

    /**
     * Corridas marcadas como aceitas no histórico, vistas em [from]..[to], **fora** de qualquer jornada
     * (nem no horário dela, nem contadas nela): as que só o histórico de ofertas conta.
     */
    fun looseOffers(
        from: Long,
        to: Long,
        current: Shift?,
        history: List<Shift>,
        offers: List<OfferRecord>,
        now: Long,
    ): List<OfferRecord> = looseOffers(from, to, shiftSpans(current, history, now), offers)

    private fun looseOffers(from: Long, to: Long, spans: List<Pair<Shift, Long>>, offers: List<OfferRecord>): List<OfferRecord> =
        offers.filter { r ->
            val raw = r.evaluated.raw
            r.accepted == true && raw.capturedAt in from..to &&
                spans.none { (s, end) ->
                    raw.capturedAt in s.startedAt..end || s.tripIndexFor(raw.platform, raw.price, raw.capturedAt) >= 0
                }
        }

    /** Jornadas com o fim de cada uma: a aberta vai até [now]. */
    private fun shiftSpans(current: Shift?, history: List<Shift>, now: Long): List<Pair<Shift, Long>> =
        listOfNotNull(current).map { it to max(now, it.startedAt) } +
            history.map { it to ShiftMath.endOf(it) }

    /** Km da oferta: busca + viagem (com o que foi estimado quando o OCR não leu). */
    private fun offerKm(r: OfferRecord): Double {
        val raw = r.evaluated.raw
        return r.evaluated.metrics.totalKm ?: ((raw.pickupKm ?: 0.0) + (raw.tripKm ?: 0.0))
    }
}

/** Posição do GPS com precisão (metros) e horário. */
data class Fix(val point: GeoPoint, val accuracyM: Float?, val atMillis: Long)

/**
 * Hodômetro pelo GPS: ignora leituras imprecisas, o "tremido" parado no lugar e saltos impossíveis.
 * Movimentos pequenos acumulam (a âncora só anda quando o deslocamento passa do mínimo).
 */
class Odometer(
    private val maxAccuracyM: Float = 50f,
    private val minStepM: Double = 25.0,
    private val maxSpeedKmh: Double = 160.0,
) {
    private var anchor: Fix? = null

    /** Km a somar com esta leitura (0 se descartada). */
    fun add(fix: Fix): Double {
        val acc = fix.accuracyM
        if (acc != null && acc > maxAccuracyM) return 0.0
        val a = anchor ?: run { anchor = fix; return 0.0 }
        if (fix.atMillis <= a.atMillis) return 0.0
        val km = Geo.haversineKm(a.point, fix.point)
        val hours = (fix.atMillis - a.atMillis) / 3_600_000.0
        if (km / hours > maxSpeedKmh) { anchor = fix; return 0.0 } // salto de GPS: recomeça daqui
        if (km * 1000 < max(minStepM, (acc ?: 0f).toDouble())) return 0.0
        anchor = fix
        return km
    }

    /**
     * Pausa/retomada: o caminho feito com a jornada parada não conta. A pausa só do relógio
     * ([Shift.kmWhilePaused]) não zera: os km seguem somando.
     */
    fun reset() { anchor = null }
}

/** Grava a jornada em texto (SharedPreferences). Formato próprio, linha a linha, sem bibliotecas. */
object ShiftCodec {
    private const val SEP = "\t"
    private const val KM_WHILE_PAUSED = "1"

    fun encode(s: Shift): String = buildString {
        val head = mutableListOf<Any>(
            "v1", s.startedAt, s.activeMs, s.resumedAt ?: "", s.gpsKm, s.costPerKm ?: "", s.endedAt ?: "",
            CostSplit.encode(s.costParts), s.fixedPerRide ?: "", s.fixedShare ?: "",
        )
        // 11º campo só na pausa do relógio: as outras jornadas ficam gravadas como antes.
        if (s.kmWhilePaused) head.add(KM_WHILE_PAUSED)
        append(head.joinToString(SEP))
        s.trips.forEach { t ->
            append('\n')
            append(
                (listOf(
                    t.atMillis, t.platform.name, clean(t.category), t.price, t.pickupKm ?: "", t.tripKm ?: "",
                    if (t.finished) "" else "0",
                ) + gpsFields(t)).joinToString(SEP),
            )
        }
    }

    fun decode(text: String?): Shift? {
        if (text.isNullOrBlank()) return null
        return try {
            val rows = text.split('\n')
            val h = rows.first().split(SEP)
            if (h[0] != "v1") return null
            Shift(
                startedAt = h[1].toLong(),
                activeMs = h[2].toLong(),
                resumedAt = h[3].toLongOrNull(),
                gpsKm = h[4].toDouble(),
                costPerKm = h.getOrNull(5)?.toDoubleOrNull(),
                endedAt = h.getOrNull(6)?.toLongOrNull(),
                costParts = CostSplit.decode(h.getOrNull(7)),
                fixedPerRide = h.getOrNull(8)?.toDoubleOrNull(),
                fixedShare = h.getOrNull(9)?.toDoubleOrNull(), // gravação antiga: sem o campo
                kmWhilePaused = h.getOrNull(10) == KM_WHILE_PAUSED,
                trips = rows.drop(1).filter { it.isNotBlank() }.map { row ->
                    val c = row.split(SEP)
                    ShiftTrip(
                        atMillis = c[0].toLong(),
                        platform = Platform.valueOf(c[1]),
                        category = ShiftTrip.categoryName(c[2]),
                        price = c[3].toDouble(),
                        pickupKm = c[4].toDoubleOrNull(),
                        tripKm = c[5].toDoubleOrNull(),
                        finished = c.getOrNull(6) != "0", // gravações antigas: finalizada
                        gpsPickupKm = c.getOrNull(7)?.toDoubleOrNull() ?: 0.0, // antigas: sem km do GPS
                        gpsTripKm = c.getOrNull(8)?.toDoubleOrNull() ?: 0.0,
                        boarded = c.getOrNull(9) == "1",
                        fixedExtra = c.getOrNull(10)?.toDoubleOrNull()?.takeIf { it > 0 } ?: 0.0, // antigas: nada abatido
                    )
                },
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Separador entre jornadas da lista (caractere de controle que nunca aparece nos dados). */
    private const val RECORD = "\u001E"

    fun encodeList(list: List<Shift>): String = list.joinToString(RECORD) { encode(it) }

    /** Jornadas ilegíveis são puladas (não apagam as outras). */
    fun decodeList(text: String?): List<Shift> =
        if (text.isNullOrBlank()) emptyList() else text.split(RECORD).mapNotNull { decode(it) }

    /**
     * Km do GPS da corrida e o que ela abateu do custo fixo do mês: só gravados quando existem (as
     * outras corridas ficam como antes). O abatido vai depois dos km (campo 10).
     */
    private fun gpsFields(t: ShiftTrip): List<Any> {
        val gps = t.gpsPickupKm != 0.0 || t.gpsTripKm != 0.0 || t.boarded
        if (!gps && t.fixedExtra <= 0.0) return emptyList()
        val km = listOf<Any>(t.gpsPickupKm, t.gpsTripKm, if (t.boarded) "1" else "")
        return if (t.fixedExtra > 0.0) km + String.format(java.util.Locale.ROOT, "%.2f", t.fixedExtra) else km
    }

    private fun clean(v: String?) = v?.replace('\t', ' ')?.replace('\n', ' ') ?: ""
}
