package br.com.mapp.finance

import android.content.Context
import android.content.SharedPreferences
import br.com.mapp.core.goal.Routine
import br.com.mapp.core.goal.RoutineProfile
import br.com.mapp.core.goal.Routines
import br.com.mapp.core.goal.TypicalDays
import br.com.mapp.core.goal.WorkDays
import br.com.mapp.core.shift.Shift
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import java.time.ZoneId

/**
 * Rotina do motorista (🚩 Metas → *Sua rotina*, pedido do dono em 06/12/2026): só Uber ou Uber + outro
 * emprego, com as folgas marcadas no calendário. Fica só no aparelho (SharedPreferences). Também guarda
 * o dia em que o MApp já perguntou "Hoje foi folga do outro emprego?" (uma vez por dia).
 */
object RoutineStore {
    private const val PREFS = "mapp_routine"
    private const val KEY = "routine"
    private const val KEY_ASKED = "asked_day"

    private val _routine = MutableStateFlow(Routine())
    @Volatile private var prefs: SharedPreferences? = null

    private fun load(ctx: Context): SharedPreferences = prefs ?: synchronized(this) {
        prefs ?: ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also {
            _routine.value = Routine.decode(it.getString(KEY, null))
            prefs = it
        }
    }

    fun routine(ctx: Context): StateFlow<Routine> {
        load(ctx)
        return _routine.asStateFlow()
    }

    fun set(ctx: Context, routine: Routine) {
        val kept = routine.pruned(LocalDate.now())
        load(ctx).edit().putString(KEY, kept.encode()).apply()
        _routine.value = kept
    }

    fun askedDay(ctx: Context): LocalDate? =
        load(ctx).getString(KEY_ASKED, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun setAskedDay(ctx: Context, day: LocalDate) {
        load(ctx).edit().putString(KEY_ASKED, day.toString()).apply()
    }

    private var memoKey: Any? = null
    private var memo: RoutineProfile = RoutineProfile.EMPTY

    /**
     * Dia comum × dia de folga (`Routines.profile`) dos últimos 30 dias, guardado até mudar a rotina, o
     * histórico de jornadas, o R$/km ou o dia — o ícone "M" pede a cada km e a conta não precisa refazer.
     */
    @Synchronized
    fun profile(
        history: List<Shift>,
        costPerKm: Double,
        routine: Routine,
        today: LocalDate,
        zone: ZoneId,
        now: Long,
    ): RoutineProfile {
        val key = listOf(System.identityHashCode(history), history.size, costPerKm, routine, today)
        if (key == memoKey) return memo
        val days = TypicalDays.days(history, costPerKm, today, zone, now)
        memo = Routines.profile(days, routine, today, WorkDays.of(history, zone))
        memoKey = key
        return memo
    }
}
