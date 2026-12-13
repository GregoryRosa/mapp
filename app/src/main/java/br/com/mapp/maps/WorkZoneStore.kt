package br.com.mapp.maps

import android.content.Context
import android.content.SharedPreferences
import br.com.mapp.core.zone.WorkZone
import br.com.mapp.core.zone.WorkZoneCodec
import br.com.mapp.core.zone.WorkZones
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Zonas de atuação (Zonas → Zonas de atuação): ficam no aparelho (SharedPreferences), lidas pelo
 * editor e pelo `OfferPipeline` (semáforo do Card) — mudar na tela vale na próxima oferta.
 */
object WorkZoneStore {
    private const val NAME = "mapp_work_zones"
    private const val KEY = "zones"

    private val _zones = MutableStateFlow<List<WorkZone>>(emptyList())
    private var prefs: SharedPreferences? = null

    fun zones(ctx: Context): StateFlow<List<WorkZone>> { load(ctx); return _zones.asStateFlow() }

    fun save(ctx: Context, zone: WorkZone) = update(ctx) { WorkZones.upsert(it, zone) }

    fun remove(ctx: Context, id: Long) = update(ctx) { WorkZones.remove(it, id) }

    fun setEnabled(ctx: Context, id: Long, enabled: Boolean) =
        update(ctx) { list -> list.map { if (it.id == id) it.copy(enabled = enabled) else it } }

    @Synchronized
    private fun update(ctx: Context, change: (List<WorkZone>) -> List<WorkZone>) {
        load(ctx)
        val next = change(_zones.value)
        if (next == _zones.value) return
        _zones.value = next
        prefs?.edit()?.putString(KEY, WorkZoneCodec.encode(next))?.apply()
    }

    @Synchronized
    private fun load(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        _zones.value = WorkZoneCodec.decode(p.getString(KEY, null))
        prefs = p
    }
}
