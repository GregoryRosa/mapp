package br.com.mapp.overlay

import android.content.Context
import android.content.SharedPreferences
import br.com.mapp.core.accept.RateBases
import br.com.mapp.core.accept.UberRates
import br.com.mapp.core.bus.OfferBus
import br.com.mapp.core.shift.ShiftMath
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
 * - [cancelled]: ofertas aceitas que acabaram canceladas (horário da 1ª leitura), porque o histórico tira
 *   a marca de aceita delas e a Uber ainda conta o aceite.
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
    private val _cancelled = MutableStateFlow<Set<Long>>(emptySet())
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false

    fun bases(ctx: Context): StateFlow<RateBases> { load(ctx); return _bases.asStateFlow() }

    fun cancelled(ctx: Context): StateFlow<Set<Long>> { load(ctx); return _cancelled.asStateFlow() }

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
        val changed = (read.acceptance != null && read.acceptance != old.acceptance?.percent) ||
            (read.cancellation != null && read.cancellation != old.cancellation?.percent)
        val oldest = listOfNotNull(
            old.acceptance?.at?.takeIf { read.acceptance != null },
            old.cancellation?.at?.takeIf { read.cancellation != null },
        ).minOrNull()
        if (!changed && oldest != null && now - oldest < REFRESH_MS) return
        val next = old.with(read, now)
        _bases.value = next
        prefs?.edit()?.putString(KEY_BASES, next.encode())?.apply()
        if (changed) {
            val parts = listOfNotNull(
                read.acceptance?.let { "aceitação ${ShiftMath.num(it, 0)}%" },
                read.cancellation?.let { "cancelamento ${ShiftMath.num(it, 0)}%" },
            )
            TripLog.add(ctx, "📊 Perfil da Uber lido: ${parts.joinToString(" · ")} (as taxas do MApp partem daqui)")
            // Textos da tela em volta dos rótulos: para conferir a leitura sem print (Registro).
            if (read.seen.isNotEmpty()) TripLog.add(ctx, "   tela: " + read.seen.joinToString(" | ").take(SEEN_CHARS))
        }
    }

    /** Corrida aceita que acabou cancelada (busca sem embarque): [offerAt] = 1ª leitura da oferta. */
    @Synchronized
    fun markCancelled(ctx: Context, offerAt: Long) {
        load(ctx)
        if (offerAt in _cancelled.value) return
        val next = (_cancelled.value + offerAt).sortedDescending().take(MAX_CANCELLED).toSet()
        _cancelled.value = next
        prefs?.edit()?.putString(KEY_CANCELLED, next.joinToString(","))?.apply()
    }

    @Synchronized
    private fun load(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        prefs = p
        _bases.value = RateBases.decode(p.getString(KEY_BASES, null))
        _cancelled.value = p.getString(KEY_CANCELLED, null).orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toSet()
    }
}
