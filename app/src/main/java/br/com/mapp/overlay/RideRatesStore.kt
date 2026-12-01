package br.com.mapp.overlay

import android.content.Context
import android.content.SharedPreferences
import br.com.mapp.core.accept.CancelBy
import br.com.mapp.core.accept.RateBases
import br.com.mapp.core.accept.UberRates
import br.com.mapp.core.bus.OfferBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Taxas da Uber guardadas no aparelho (`core/accept/RideRates`), como a jornada:
 * - [bases]: última taxa de aceitação e de cancelamento lida na tela do perfil da Uber (com o horário);
 *   chega pelo [OfferBus.uberRates] — escutado desde a abertura do processo ([watch], em `MappApp`),
 *   então vale também com o copiloto parado;
 * - [cancelled]: ofertas aceitas que acabaram canceladas (horário da 1ª leitura) e quem cancelou
 *   ([CancelBy], resposta do aviso "Quem cancelou?"), porque o histórico tira a marca de aceita delas e
 *   a Uber ainda conta o aceite. Pergunta sem resposta que sobrou de antes (copiloto reaberto) vira do
 *   motorista.
 */
object RideRatesStore {
    private const val NAME = "mapp_ride_rates"
    private const val KEY_BASES = "bases"
    private const val KEY_CANCELLED = "cancelled"

    /** Canceladas guardadas (a conta usa só as últimas 100 aceitas). */
    private const val MAX_CANCELLED = 200

    /** Mesma taxa lida de novo: o horário da base só anda a cada minuto (a tela é lida várias vezes por segundo). */
    private const val REFRESH_MS = 60_000L

    /** Tamanho máximo da linha "tela:" do Registro. */
    private const val SEEN_CHARS = 300

    private val _bases = MutableStateFlow(RateBases())
    private val _cancelled = MutableStateFlow<Map<Long, CancelBy>>(emptyMap())
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false

    fun bases(ctx: Context): StateFlow<RateBases> { load(ctx); return _bases.asStateFlow() }

    fun cancelled(ctx: Context): StateFlow<Map<Long, CancelBy>> { load(ctx); return _cancelled.asStateFlow() }

    /** Chamado uma vez em `MappApp.onCreate`. */
    fun watch(app: Context) {
        if (started) return
        started = true
        val ctx = app.applicationContext
        scope.launch { OfferBus.uberRates.collect { onRead(ctx, it, System.currentTimeMillis()) } }
    }

    /** Taxas lidas no perfil da Uber: viram a base da conta (o MApp fica igual ao app). */
    @Synchronized
    fun onRead(ctx: Context, read: UberRates, now: Long) {
        load(ctx)
        val old = _bases.value
        val next = old.with(read, now)
        if (next == old) return
        val changed = !(next.acceptance?.sameReading(old.acceptance) ?: (old.acceptance == null)) ||
            !(next.cancellation?.sameReading(old.cancellation) ?: (old.cancellation == null))
        // Mesma leitura de novo: o horário da base só anda a cada minuto.
        val oldest = listOfNotNull(
            old.acceptance?.at?.takeIf { next.acceptance != old.acceptance },
            old.cancellation?.at?.takeIf { next.cancellation != old.cancellation },
        ).minOrNull()
        if (!changed && oldest != null && now - oldest < REFRESH_MS) return
        _bases.value = next
        prefs?.edit()?.putString(KEY_BASES, next.encode())?.apply()
        if (changed) {
            TripLog.add(ctx, "📊 Uber lida: ${next.describe()} (as taxas do MApp partem daqui)")
            // Textos da tela em volta dos rótulos: para conferir a leitura sem print (Registro).
            if (read.seen.isNotEmpty()) TripLog.add(ctx, "   tela: " + read.seen.joinToString(" | ").take(SEEN_CHARS))
        }
    }

    /**
     * Corrida aceita que acabou cancelada (busca sem embarque): [offerAt] = 1ª leitura da oferta, [by] =
     * quem cancelou ([CancelBy.ASKING] enquanto o aviso pergunta).
     */
    @Synchronized
    fun markCancelled(ctx: Context, offerAt: Long, by: CancelBy) {
        load(ctx)
        if (_cancelled.value[offerAt] == by) return
        val next = (_cancelled.value + (offerAt to by)).entries
            .sortedByDescending { it.key }
            .take(MAX_CANCELLED)
            .associate { it.key to it.value }
        _cancelled.value = next
        prefs?.edit()?.putString(KEY_CANCELLED, CancelBy.encode(next))?.apply()
    }

    /** A corrida não foi cancelada (resposta "Não foi cancelada" no aviso): sai das canceladas. */
    @Synchronized
    fun clearCancelled(ctx: Context, offerAt: Long) {
        load(ctx)
        if (offerAt !in _cancelled.value) return
        val next = _cancelled.value - offerAt
        _cancelled.value = next
        prefs?.edit()?.putString(KEY_CANCELLED, CancelBy.encode(next))?.apply()
    }

    @Synchronized
    private fun load(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        prefs = p
        _bases.value = RateBases.decode(p.getString(KEY_BASES, null))
        _cancelled.value = CancelBy.decode(p.getString(KEY_CANCELLED, null))
            .mapValues { (_, by) -> if (by == CancelBy.ASKING) CancelBy.DRIVER else by }
    }
}
