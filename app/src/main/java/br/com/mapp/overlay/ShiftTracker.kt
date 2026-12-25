package br.com.mapp.overlay

import android.content.Context
import android.content.SharedPreferences
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.shift.CostPart
import br.com.mapp.core.shift.OfflineMark
import br.com.mapp.core.shift.OfflinePause
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.ShiftCodec
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.shift.ShiftTrip
import br.com.mapp.core.shift.StrandedRide
import br.com.mapp.core.shift.StrandedRides
import br.com.mapp.core.shift.TripCategories
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Jornada em andamento (play/pausa no ícone "M") e a última encerrada. Fica salva no aparelho
 * (SharedPreferences) para sobreviver ao fechamento do app ou do copiloto.
 */
object ShiftTracker {
    private const val NAME = "mapp_shift"
    private const val KEY_CURRENT = "current"
    private const val KEY_LAST = "last"
    private const val KEY_HISTORY = "history"
    /** Jornadas guardadas no histórico (~1 ano de trabalho diário). */
    internal const val HISTORY_MAX = 400

    private val _current = MutableStateFlow<Shift?>(null)
    private val _last = MutableStateFlow<Shift?>(null)
    private val _history = MutableStateFlow<List<Shift>>(emptyList())
    private var prefs: SharedPreferences? = null

    /** Jornada atual (null = nenhuma). */
    fun current(ctx: Context): StateFlow<Shift?> { load(ctx); return _current.asStateFlow() }

    /** Última jornada encerrada (tela inicial). */
    fun last(ctx: Context): StateFlow<Shift?> { load(ctx); return _last.asStateFlow() }

    /** Jornadas encerradas, da mais nova para a mais antiga. */
    fun history(ctx: Context): StateFlow<List<Shift>> { load(ctx); return _history.asStateFlow() }

    /** Apaga uma jornada do histórico (identificada pelo início). */
    @Synchronized
    fun deleteFromHistory(ctx: Context, startedAt: Long) {
        load(ctx)
        val list = _history.value.filterNot { it.startedAt == startedAt }
        _history.value = list
        val edit = prefs?.edit()?.putString(KEY_HISTORY, ShiftCodec.encodeList(list))
        if (_last.value?.startedAt == startedAt) {
            _last.value = null
            edit?.remove(KEY_LAST)
        }
        edit?.apply()
    }

    fun start(ctx: Context, now: Long = System.currentTimeMillis()) =
        update(ctx) { it?.resume(now) ?: Shift(startedAt = now) }

    fun pause(ctx: Context, now: Long = System.currentTimeMillis()) = update(ctx) { it?.pause(now) }

    /**
     * Pausa por offline (`core/shift/OfflinePause`): a jornada da [mark], ainda rodando, pausa **só no
     * relógio**, no momento em que ficou offline; os km do GPS e o custo continuam contando
     * (`Shift.kmWhilePaused`). false = nada mudou.
     */
    fun pauseAt(ctx: Context, mark: OfflineMark): Boolean {
        var done = false
        update(ctx) { s ->
            if (s != null && !s.paused && s.startedAt == mark.shiftStartedAt) {
                done = true
                OfflinePause.pausedAt(s, mark)
            } else s
        }
        return done
    }

    /**
     * Encerra, guarda como "última jornada" e no histórico (com o custo/km de agora, a fração dos
     * custos fixos [fixedShare] — % do valor das corridas, 0,25 = 25% — e a divisão por item de Custos
     * fixos, [costParts] — vai para o detalhamento de custos do mês). `Shift.fixedPerRide` é legado e
     * não é mais gravado.
     */
    @Synchronized
    fun end(
        ctx: Context,
        costPerKm: Double? = null,
        costParts: List<CostPart>? = null,
        fixedShare: Double = 0.0,
        now: Long = System.currentTimeMillis(),
    ): Shift? {
        load(ctx)
        val ended = _current.value?.pause(now)
            ?.copy(
                costPerKm = costPerKm,
                fixedShare = fixedShare.takeIf { costPerKm != null },
                fixedPerRide = null,
                costParts = costParts?.takeIf { costPerKm != null },
                endedAt = now,
                kmWhilePaused = false, // encerrada na pausa do offline: os km param aqui
            )
            ?: return null
        val list = (listOf(ended) + _history.value).take(HISTORY_MAX)
        _current.value = null
        _last.value = ended
        _history.value = list
        prefs?.edit()
            ?.remove(KEY_CURRENT)
            ?.putString(KEY_LAST, ShiftCodec.encode(ended))
            ?.putString(KEY_HISTORY, ShiftCodec.encodeList(list))
            ?.apply()
        return ended
    }

    /**
     * Custos do veículo salvos: jornadas do dia de trabalho [day] (padrão: hoje) já encerradas passam a
     * usar o custo/km novo, a fração nova dos custos fixos (% do valor das corridas) e a divisão.
     */
    @Synchronized
    fun applyCostToday(
        ctx: Context,
        costPerKm: Double,
        costParts: List<CostPart>? = null,
        fixedShare: Double = 0.0,
        now: Long = System.currentTimeMillis(),
        day: LocalDate? = null,
    ) {
        val zone = ZoneId.systemDefault()
        val on = day ?: Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        updateHistory(ctx) { ShiftMath.withCostOn(it, on, costPerKm, zone, costParts, fixedShare) }
    }

    /**
     * Troca as jornadas encerradas por [change] (ex.: fechamento do mês dos custos fixos) e grava. A
     * "última jornada" acompanha a sua cópia no histórico.
     */
    @Synchronized
    fun updateHistory(ctx: Context, change: (List<Shift>) -> List<Shift>) {
        load(ctx)
        val list = change(_history.value)
        val last = _last.value?.let { l -> list.firstOrNull { it.startedAt == l.startedAt } ?: change(listOf(l)).single() }
        if (list == _history.value && last == _last.value) return
        _history.value = list
        _last.value = last
        val edit = prefs?.edit()?.putString(KEY_HISTORY, ShiftCodec.encodeList(list))
        if (last != null) edit?.putString(KEY_LAST, ShiftCodec.encode(last))
        edit?.apply()
    }

    fun addKm(ctx: Context, km: Double) = update(ctx) { it?.addKm(km) }

    /** Passageiro embarcou: os km do GPS da corrida aberta passam a ser da viagem. */
    fun markBoarded(ctx: Context, platform: Platform? = null) = update(ctx) { it?.markBoarded(platform) }

    fun addTrip(ctx: Context, trip: ShiftTrip) = update(ctx) { it?.addTrip(trip) }

    fun undoLastTrip(ctx: Context) = update(ctx) { it?.undoLastTrip() }

    /** Corrida em andamento terminou (entra no lucro). */
    fun finishPending(ctx: Context, platform: Platform? = null) = update(ctx) { it?.finishPending(platform) }

    /**
     * Meta do dia batida: a corrida ([atMillis] + [platform]) mandou [amount] para o custo fixo do mês
     * (`ShiftTrip.fixedExtra`). Na jornada aberta ou, se ela já foi encerrada, no histórico.
     */
    @Synchronized
    fun setFixedExtra(ctx: Context, atMillis: Long, platform: Platform, amount: Double) {
        load(ctx)
        val open = _current.value
        if (open != null && open.trips.any { it.atMillis == atMillis && it.platform == platform }) {
            update(ctx) { it?.withFixedExtra(atMillis, platform, amount) }
        } else {
            updateHistory(ctx) { list -> list.map { it.withFixedExtra(atMillis, platform, amount) } }
        }
    }

    /** Corrida em andamento foi cancelada (sai da jornada). */
    fun cancelPending(ctx: Context, platform: Platform? = null) = update(ctx) { it?.cancelPending(platform) }

    /**
     * Corrida que ficou aberta numa jornada já encerrada ([StrandedRides]): [finished] = true entra no
     * ganho daquela jornada; false sai dela.
     */
    fun closeStranded(ctx: Context, ride: StrandedRide, finished: Boolean) =
        updateHistory(ctx) { StrandedRides.close(it, ride, finished) }

    /**
     * Marcação manual no histórico de ofertas: coloca/tira a corrida na jornada em que a oferta
     * apareceu (a atual ou uma encerrada). Devolve false se nenhuma jornada cobre esse horário.
     */
    @Synchronized
    fun setTrip(ctx: Context, trip: ShiftTrip, offerAt: Long, present: Boolean): Boolean {
        load(ctx)
        // A jornada que já tem esta corrida (não duplica; tirar acha também a que foi parar numa jornada
        // de outro dia por versão anterior) ou a do horário.
        val all = listOfNotNull(_current.value) + _history.value
        val owner = all.firstOrNull { it.tripIndexFor(trip.platform, trip.price, offerAt) >= 0 }
            ?: ShiftMath.ownerOf(offerAt, _current.value, _history.value)
            ?: return false
        val changed = owner.withTrip(trip, offerAt, present)
        if (changed == owner) return true
        if (owner === _current.value) {
            update(ctx) { changed }
            return true
        }
        val list = _history.value.map { if (it === owner) changed else it }
        _history.value = list
        val edit = prefs?.edit()?.putString(KEY_HISTORY, ShiftCodec.encodeList(list))
        if (_last.value?.startedAt == owner.startedAt) {
            _last.value = changed
            edit?.putString(KEY_LAST, ShiftCodec.encode(changed))
        }
        edit?.apply()
        return true
    }

    /**
     * Corridas sem tipo (UberX, Comfort...) na jornada atual e nas encerradas recebem o tipo da oferta
     * do histórico ([TripCategories]). Grava só o que mudou.
     */
    @Synchronized
    fun fillCategories(ctx: Context, offers: List<RawOffer>) {
        load(ctx)
        if (offers.none { !it.category.isNullOrBlank() }) return
        update(ctx) { it?.let { s -> TripCategories.fill(s, offers) } }
        val list = _history.value.map { TripCategories.fill(it, offers) }
        if (list.indices.all { list[it] === _history.value[it] }) return
        _history.value = list
        val edit = prefs?.edit()?.putString(KEY_HISTORY, ShiftCodec.encodeList(list))
        _last.value?.let { last ->
            val filled = list.firstOrNull { it.startedAt == last.startedAt } ?: TripCategories.fill(last, offers)
            if (filled != last) {
                _last.value = filled
                edit?.putString(KEY_LAST, ShiftCodec.encode(filled))
            }
        }
        edit?.apply()
    }

    @Synchronized
    private fun update(ctx: Context, change: (Shift?) -> Shift?) {
        load(ctx)
        val next = change(_current.value)
        if (next == _current.value) return
        _current.value = next
        prefs?.edit()?.apply {
            if (next == null) remove(KEY_CURRENT) else putString(KEY_CURRENT, ShiftCodec.encode(next))
        }?.apply()
    }

    @Synchronized
    private fun load(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        _current.value = ShiftCodec.decode(p.getString(KEY_CURRENT, null))
        _last.value = ShiftCodec.decode(p.getString(KEY_LAST, null))
        // Versões antigas só guardavam a última jornada: ela vira o 1º item do histórico.
        _history.value = ShiftCodec.decodeList(p.getString(KEY_HISTORY, null))
            .ifEmpty { listOfNotNull(_last.value) }
        prefs = p
    }
}
