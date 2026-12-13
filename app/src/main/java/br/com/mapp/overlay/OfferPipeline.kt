package br.com.mapp.overlay

import android.content.Context
import android.util.Log
import br.com.mapp.MappApp
import br.com.mapp.core.accept.RideRates
import br.com.mapp.core.bus.OfferBus
import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.engine.OfferSanity
import br.com.mapp.core.model.EvaluatedOffer
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.model.Zone
import br.com.mapp.core.repo.Repositories
import br.com.mapp.core.zone.WorkZones
import br.com.mapp.maps.GeocodingRepository
import br.com.mapp.maps.LocationProvider
import br.com.mapp.maps.WorkZoneStore
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Identidade da oferta (ignora texto bruto, horário e o tipo — o OCR às vezes não lê o "UberX"),
 * usada para não repetir registro/voz.
 */
internal fun RawOffer.identity(): RawOffer = copy(rawText = "", capturedAt = 0L, category = null)

/**
 * OfferBus.raw → OfferEvaluator → OfferBus.publishEvaluated + histórico, em duas etapas:
 *  1. na hora: semáforo e valores com perfil/custos já em memória (sem esperar GPS nem rede);
 *  2. depois: posição + geocodificação da coleta/destino → reavalia com zonas e atualiza o mapa.
 * Uma oferta nova cancela a avaliação anterior; a mesma oferta republicada não reinicia nada.
 */
class OfferPipeline(
    context: Context,
    private val repos: Repositories = MappApp.repos,
) {
    private val geocoder = GeocodingRepository.get(context)
    private val location = LocationProvider.get(context)

    /** Zonas de atuação (Zonas → Zonas de atuação): com alguma ligada, verde só com o destino dentro dela. */
    private val workZones = WorkZoneStore.zones(context)

    // Configuração em memória (atualizada pelo Room): a 1ª etapa não espera o banco.
    @Volatile private var profile: FilterProfile? = null
    @Volatile private var cost: VehicleCostConfig? = null
    @Volatile private var zones: List<Zone>? = null

    private var lastIdentity: RawOffer? = null
    private var lastEvaluated: EvaluatedOffer? = null
    private var lastSeenAt = 0L
    private var job: Job? = null
    private var evaluation: Run? = null

    /** Uma avaliação. [superseded] = a mesma oferta chegou completada: esta não grava no histórico. */
    private class Run(val raw: RawOffer) {
        @Volatile var superseded = false
        /** Tipo da corrida: o do 1º quadro ou o lido num quadro seguinte (o OCR nem sempre pega o "UberX"). */
        @Volatile var category: String? = raw.category

        /** Texto da tela: o do 1º quadro ou o de um quadro seguinte que leu o selo "Exclusivo" (taxa de aceitação). */
        @Volatile var rawText: String = raw.rawText
    }

    /** Suspende enquanto o escopo estiver ativo (rodar no lifecycleScope do serviço). */
    suspend fun run(): Unit = coroutineScope {
        launch { keep(repos.profiles.active()) { profile = it } }
        launch { keep(repos.vehicle.config()) { cost = it } }
        launch { keep(repos.zones.all()) { zones = it } }

        OfferBus.raw.collect { raw ->
            // Oferta que não existe (leitura de outra tela, valor impossível): nada de Card, voz ou histórico.
            OfferSanity.problem(raw)?.let { why ->
                Log.i(TAG, "Oferta descartada ($why): R$ ${raw.price} · ${raw.tripKm} km · ${raw.tripMin} min")
                return@collect
            }
            val identity = raw.identity()
            if (identity == lastIdentity && raw.capturedAt - lastSeenAt < DEDUP_WINDOW_MS) {
                // O leitor republicou a mesma oferta: re-mostra e deixa a avaliação em curso terminar.
                lastSeenAt = raw.capturedAt
                val run = evaluation?.takeIf { it.raw.capturedAt == raw.capturedAt }
                val lateCategory = raw.category?.takeIf { run != null && run.category == null }
                // Selo "Exclusivo" lido só agora: o histórico precisa dele para a taxa de aceitação.
                val lateBadge = run != null && !RideRates.isExclusive(run.rawText) && RideRates.isExclusive(raw.rawText)
                if (run != null && (lateCategory != null || lateBadge)) {
                    // Só o tipo/selo chegou agora: entra no Card, na memória do aceite e no histórico (a jornada
                    // completa a corrida já contada pelo histórico).
                    if (lateCategory != null) run.category = lateCategory
                    if (lateBadge) run.rawText = raw.rawText
                    lastEvaluated = lastEvaluated?.withLate(run)
                    val pending = job
                    launch {
                        pending?.join()
                        lastEvaluated?.takeIf { it.raw.capturedAt == raw.capturedAt && it.raw.platform == raw.platform }
                            ?.let { safeRecord(it) }
                    }
                }
                lastEvaluated?.let { OfferBus.publishEvaluated(it) }
                return@collect
            }
            // Mesmo horário de 1ª leitura = a oferta na tela, completada pelo leitor (tempo que faltava,
            // endereço): reavalia, e só a avaliação nova grava (substitui a linha no histórico).
            val previous = evaluation
            if (previous != null && previous.raw.capturedAt == raw.capturedAt && previous.raw.platform == raw.platform) {
                previous.superseded = true
            }
            job?.cancel()
            lastIdentity = identity
            lastEvaluated = null
            lastSeenAt = raw.capturedAt
            val current = Run(raw).also { evaluation = it }
            job = launch {
                try {
                    handle(current)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Falha ao avaliar oferta", e)
                }
            }
        }
    }

    private suspend fun handle(current: Run) {
        val raw = current.raw
        val profile = profile ?: orDefault(FilterProfile()) { repos.profiles.active().first() }
        val cost = cost ?: orDefault(VehicleCostConfig()) { repos.vehicle.config().first() }
        val zones = zones ?: orDefault(emptyList()) { repos.zones.all().first() }

        // Etapa 1: semáforo imediato.
        var result = withWorkZones(OfferEvaluator.evaluate(raw, profile, cost))
        show(result.withLate(current))

        try {
            // Etapa 2: coleta, paradas e destino no mapa, e zonas.
            if (!raw.pickupAddress.isNullOrBlank() || !raw.dropoffAddress.isNullOrBlank() || raw.stopAddresses.isNotEmpty()) {
                val located = coroutineScope {
                    val here: GeoPoint? = location.lastKnown
                        ?: withTimeoutOrNull(POSITION_TIMEOUT_MS) { location.current(POSITION_TIMEOUT_MS) }
                    val pickup = async { geocode(raw.pickupAddress, here) }
                    val dropoff = async { geocode(raw.dropoffAddress, here) }
                    val stops = raw.stopAddresses.map { async { geocode(it, here) } }
                    Triple(pickup.await(), dropoff.await(), stops.awaitAll())
                }
                if (located.first != null || located.second != null || located.third.any { it != null }) {
                    result = withWorkZones(
                        OfferEvaluator.evaluate(raw, profile, cost, zones, located.first, located.second)
                            .copy(stops = located.third),
                    )
                    show(result.withLate(current))
                }
            }
        } finally {
            if (!current.superseded) withContext(NonCancellable) { safeRecord(result.withLate(current)) }
        }
    }

    /** Destino fora das zonas de atuação ligadas (ou do horário delas) = vermelho; sem destino = sem verde. */
    private fun withWorkZones(offer: EvaluatedOffer): EvaluatedOffer =
        WorkZones.apply(offer, workZones.value, ZoneId.systemDefault())

    private suspend fun safeRecord(offer: EvaluatedOffer) {
        try {
            repos.offers.record(offer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao gravar histórico", e)
        }
    }

    /** Tipo e texto lidos depois do 1º quadro ([Run.category], [Run.rawText]). */
    private fun EvaluatedOffer.withLate(run: Run): EvaluatedOffer {
        val category = run.category?.takeIf { it != raw.category }
        val text = run.rawText.takeIf { it != raw.rawText && raw.capturedAt == run.raw.capturedAt }
        if (category == null && text == null) return this
        return copy(raw = raw.copy(category = category ?: raw.category, rawText = text ?: raw.rawText))
    }

    private fun show(result: EvaluatedOffer) {
        lastEvaluated = result
        OfferBus.publishEvaluated(result)
    }

    private suspend fun geocode(address: String?, near: GeoPoint?): GeoPoint? {
        if (address.isNullOrBlank()) return null
        return withTimeoutOrNull(GEOCODE_TIMEOUT_MS) { geocoder.geocode(address, near) }
    }

    private suspend fun <T> keep(flow: Flow<T>, set: (T) -> Unit) {
        try {
            flow.collect { set(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao observar configuração", e)
        }
    }

    private suspend fun <T> orDefault(default: T, block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Usando valor padrão", e)
            default
        }

    private companion object {
        const val TAG = "MApp/Pipeline"
        const val GEOCODE_TIMEOUT_MS = 4_000L
        const val POSITION_TIMEOUT_MS = 1_500L
        const val DEDUP_WINDOW_MS = 60_000L
    }
}
