package br.com.mapp.overlay

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import br.com.mapp.core.accept.RideRates
import br.com.mapp.core.bubble.BubbleStyle
import br.com.mapp.core.card.CardFilter
import br.com.mapp.core.card.CardFilters
import br.com.mapp.core.card.CardLayout
import br.com.mapp.core.card.OfferListLayout
import br.com.mapp.core.card.ExclusiveLook
import br.com.mapp.core.geo.PhotoView
import br.com.mapp.core.heat.ZoneAsk
import br.com.mapp.core.geo.StreetViewBudget
import br.com.mapp.core.geo.SatelliteZoom
import br.com.mapp.core.geo.StreetFraming
import br.com.mapp.core.geo.StreetTilt
import br.com.mapp.core.geo.StreetZoom
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavHold
import br.com.mapp.core.nav.NextStreetSize
import br.com.mapp.core.notify.NoticeLayout
import br.com.mapp.core.sound.GreatSound
import br.com.mapp.core.sound.OfferSounds
import br.com.mapp.core.shift.OfflinePause
import br.com.mapp.core.voice.VoiceLayout

/** Preferências do overlay (posição do Card, minimizado, voz, estilo do Card, som de corrida ótima, aparência do botão "M"). */
object OverlayPrefs {
    const val NAME = "mapp_overlay"
    const val KEY_VOICE_ENABLED = "voice_enabled"
    const val KEY_VOICE_LAYOUT = "voice_layout"
    const val KEY_CARD_X = "card_x"
    const val KEY_CARD_Y = "card_y"
    const val KEY_CARD_MINIMIZED = "card_minimized"
    const val KEY_BUBBLE_X = "bubble_x"
    const val KEY_BUBBLE_Y = "bubble_y"
    const val KEY_CARD_LAYOUT = "card_layout"
    const val KEY_CARD_FILTERS = "card_filters"
    const val KEY_GREAT_SOUND = "great_sound"
    const val KEY_GREAT_SOUND_URI = "great_sound_uri"
    const val KEY_STOP_SOUND = "stop_sound"
    const val KEY_STOP_SOUND_URI = "stop_sound_uri"
    const val KEY_EXCLUSIVE_SOUND = "exclusive_sound"
    const val KEY_EXCLUSIVE_SOUND_URI = "exclusive_sound_uri"
    const val KEY_EXCLUSIVE_LOOK = "exclusive_look"
    const val KEY_GOAL_MARK = "goal_mark"
    const val KEY_FIXED_GOAL_MARK = "fixed_goal_mark"
    const val KEY_BUBBLE_STYLE = "bubble_style"
    const val KEY_NOTICE_LAYOUT = "notice_layout"
    const val KEY_OFFER_LIST_LAYOUT = "offer_list_layout"
    const val KEY_STREETVIEW_ON = "streetview_on"
    const val KEY_STREETVIEW_KEY = "streetview_key"
    const val KEY_STREETVIEW_BUDGET = "streetview_budget"
    const val KEY_SATELLITE_BUDGET = "satellite_budget"
    const val KEY_PHOTO_VIEW = "photo_view"
    const val KEY_STREET_ZOOM = "street_zoom"
    const val KEY_STREET_FRAMING = "street_framing"
    const val KEY_STREET_TILT = "street_tilt"
    const val KEY_SATELLITE_ZOOM = "satellite_zoom"
    const val KEY_TRIP_MEMORY = "trip_memory"
    const val KEY_NAV_HOLD_ON = "nav_hold_on"
    const val KEY_NAV_HOLD_MS = "nav_hold_ms"
    const val KEY_NAV_BRING_ON = "nav_bring_on"
    const val KEY_NAV_APP = "nav_app"
    const val KEY_AUTO_START_ON = "auto_start_on"
    const val KEY_AUTO_START_SNOOZED_AT = "auto_start_snoozed_at"
    const val KEY_UBER_EXTRA_ON = "uber_extra_on"
    const val KEY_OFFLINE_PAUSE_MIN = "offline_pause_min"
    const val KEY_OFFLINE_PAUSED_SHIFT = "offline_paused_shift"
    const val KEY_ACCEPT_MIN = "accept_min"
    const val KEY_CANCEL_MAX = "cancel_max"
    const val KEY_ZONE_IDLE_MIN = "zone_idle_min"
    const val KEY_ZONE_AFTER_RIDE = "zone_after_ride"
    const val KEY_NEXT_STREET_ON = "next_street_on"
    const val KEY_NEXT_STREET_SIZE = "next_street_size"
    const val KEY_NEXT_STREET_X = "next_street_x"
    const val KEY_NEXT_STREET_Y = "next_street_y"

    fun of(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /**
     * Aviso da taxa de aceitação da Uber abaixo deste % (painel ⚙ do "M" → Taxas da Uber;
     * `core/accept/RideRates`). 0 = sem aviso; padrão 60%.
     */
    fun acceptMin(context: Context): Int = of(context).getInt(KEY_ACCEPT_MIN, RideRates.DEFAULT_ACCEPT_MIN)
        .takeIf { it in RideRates.ACCEPT_MIN_STEPS } ?: RideRates.DEFAULT_ACCEPT_MIN

    fun setAcceptMin(context: Context, percent: Int) {
        of(context).edit().putInt(KEY_ACCEPT_MIN, percent).apply()
    }

    /** Aviso da taxa de cancelamento da Uber acima deste % (0 = sem aviso; padrão 10%). */
    fun cancelMax(context: Context): Int = of(context).getInt(KEY_CANCEL_MAX, RideRates.DEFAULT_CANCEL_MAX)
        .takeIf { it in RideRates.CANCEL_MAX_STEPS } ?: RideRates.DEFAULT_CANCEL_MAX

    fun setCancelMax(context: Context, percent: Int) {
        of(context).edit().putInt(KEY_CANCEL_MAX, percent).apply()
    }

    /** Ligar o copiloto sozinho com a Uber aberta e online (tela inicial; padrão: ligado). */
    fun isAutoStartOn(context: Context): Boolean = of(context).getBoolean(KEY_AUTO_START_ON, true)

    /**
     * Ganho extra da Uber automático (Financeiro → Ganhos e gastos): o copiloto lança a diferença entre o
     * "Hoje" da tela inicial da Uber e as corridas contadas. Padrão ligado.
     */
    fun isUberExtraOn(context: Context): Boolean = of(context).getBoolean(KEY_UBER_EXTRA_ON, true)

    fun setUberExtraOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_UBER_EXTRA_ON, on).apply()
    }

    /**
     * Pausar a jornada depois de tantos minutos offline na Uber (tela inicial; `core/shift/OfflinePause`).
     * 0 = desligado; padrão 10 min.
     */
    fun offlinePauseMinutes(context: Context): Int =
        OfflinePause.sanitize(of(context).getInt(KEY_OFFLINE_PAUSE_MIN, OfflinePause.DEFAULT_MINUTES))

    fun setOfflinePauseMinutes(context: Context, minutes: Int) {
        of(context).edit().putInt(KEY_OFFLINE_PAUSE_MIN, OfflinePause.sanitize(minutes)).apply()
    }

    /**
     * "Ir para lá?" parado (tarefa 33): minutos online sem oferta antes de sugerir a zona quente mais
     * próxima (`core/heat/ZoneAsk`). 0 = desligado; padrão 10 min.
     */
    fun zoneIdleMinutes(context: Context): Int =
        ZoneAsk.sanitize(of(context).getInt(KEY_ZONE_IDLE_MIN, ZoneAsk.DEFAULT_MINUTES))

    fun setZoneIdleMinutes(context: Context, minutes: Int) {
        of(context).edit().putInt(KEY_ZONE_IDLE_MIN, ZoneAsk.sanitize(minutes)).apply()
    }

    /**
     * Foto da próxima rua com o Waze/Google Maps navegando (Ajustes → Foto da próxima rua; `core/nav/NextStreet`).
     * Padrão ligado; só funciona com a chave do Google colada em Card → Card de corridas.
     */
    fun isNextStreetOn(context: Context): Boolean = of(context).getBoolean(KEY_NEXT_STREET_ON, true)

    fun setNextStreetOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_NEXT_STREET_ON, on).apply()
    }

    fun nextStreetSize(context: Context): NextStreetSize = NextStreetSize.fromId(of(context).getString(KEY_NEXT_STREET_SIZE, null))

    fun setNextStreetSize(context: Context, size: NextStreetSize) {
        of(context).edit().putString(KEY_NEXT_STREET_SIZE, size.id).apply()
    }

    /** Posição arrastada da foto: (distância da borda direita, distância do topo) em px; null = canto padrão. */
    fun nextStreetPosition(context: Context): Pair<Int, Int>? {
        val prefs = of(context)
        val x = prefs.getInt(KEY_NEXT_STREET_X, -1)
        val y = prefs.getInt(KEY_NEXT_STREET_Y, -1)
        return if (x < 0 || y < 0) null else x to y
    }

    fun setNextStreetPosition(context: Context, x: Int, y: Int) {
        of(context).edit().putInt(KEY_NEXT_STREET_X, x.coerceAtLeast(0)).putInt(KEY_NEXT_STREET_Y, y.coerceAtLeast(0)).apply()
    }

    fun clearNextStreetPosition(context: Context) {
        of(context).edit().remove(KEY_NEXT_STREET_X).remove(KEY_NEXT_STREET_Y).apply()
    }

    /** "Ir para lá?" ao terminar a corrida sem outra na fila (tarefa 40). Padrão ligado. */
    fun isZoneAfterRideOn(context: Context): Boolean = of(context).getBoolean(KEY_ZONE_AFTER_RIDE, true)

    fun setZoneAfterRideOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_ZONE_AFTER_RIDE, on).apply()
    }

    /** `startedAt` da jornada que a pausa por offline pausou (0 = nenhuma): ela volta sozinha ao ficar online. */
    fun offlinePausedShift(context: Context): Long = of(context).getLong(KEY_OFFLINE_PAUSED_SHIFT, 0L)

    fun setOfflinePausedShift(context: Context, startedAt: Long) {
        of(context).edit().putLong(KEY_OFFLINE_PAUSED_SHIFT, startedAt).apply()
    }

    fun setAutoStartOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_AUTO_START_ON, on).apply()
    }

    /** Quando o copiloto foi parado à mão (0 = sem pausa do automático — ver `core/copilot/AutoStart`). */
    fun autoStartSnoozedAt(context: Context): Long = of(context).getLong(KEY_AUTO_START_SNOOZED_AT, 0L)

    fun setAutoStartSnoozedAt(context: Context, at: Long) {
        of(context).edit().putLong(KEY_AUTO_START_SNOOZED_AT, at).apply()
    }

    /** Atraso da navegação (tela inicial → Segurar a navegação): padrão desligado. Ligar/desligar também liga o atalho (`NavLinkActivity.setEnabled`). */
    fun isNavHoldOn(context: Context): Boolean = of(context).getBoolean(KEY_NAV_HOLD_ON, false)

    fun setNavHoldOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_NAV_HOLD_ON, on).apply()
    }

    /**
     * Atraso da navegação com o motorista já no Waze/Google Maps: abrir a Uber para ler a corrida antes de
     * mandar a rota (padrão: ligado; só vale com o atraso ligado).
     */
    fun isNavBringOn(context: Context): Boolean = of(context).getBoolean(KEY_NAV_BRING_ON, true)

    fun setNavBringOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_NAV_BRING_ON, on).apply()
    }

    /** App que recebe a rota depois da espera (padrão: Waze). */
    fun navApp(context: Context): NavApp = NavApp.fromId(of(context).getString(KEY_NAV_APP, null))

    fun setNavApp(context: Context, app: NavApp) {
        of(context).edit().putString(KEY_NAV_APP, app.id).apply()
    }

    /** Espera máxima da navegação, em ms (um dos [NavHold.DELAYS_MS]). */
    fun navHoldMs(context: Context): Long = NavHold.validDelay(of(context).getLong(KEY_NAV_HOLD_MS, NavHold.DEFAULT_DELAY_MS))

    fun setNavHoldMs(context: Context, ms: Long) {
        of(context).edit().putLong(KEY_NAV_HOLD_MS, NavHold.validDelay(ms)).apply()
    }

    /** Aviso por voz (padrão: ligado). */
    fun isVoiceEnabled(context: Context): Boolean = of(context).getBoolean(KEY_VOICE_ENABLED, true)

    fun setVoiceEnabled(context: Context, enabled: Boolean) {
        of(context).edit().putBoolean(KEY_VOICE_ENABLED, enabled).apply()
    }

    /** O que a voz fala de cada oferta e em que ordem (menu Card → Voz). */
    fun voiceLayout(context: Context): VoiceLayout = VoiceLayout.decode(of(context).getString(KEY_VOICE_LAYOUT, null))

    fun setVoiceLayout(context: Context, layout: VoiceLayout) {
        of(context).edit().putString(KEY_VOICE_LAYOUT, layout.encode()).apply()
    }

    /** O que aparece no cabeçalho do cartão (tela "Estilo do cartão"). */
    fun cardLayout(context: Context): CardLayout = CardLayout.decode(of(context).getString(KEY_CARD_LAYOUT, null))

    fun setCardLayout(context: Context, layout: CardLayout) {
        of(context).edit().putString(KEY_CARD_LAYOUT, layout.encode()).apply()
    }

    /** Filtros do Card (menu Card → Filtros): cor e etiqueta quando a corrida casa; ordem = prioridade da cor. */
    fun cardFilters(context: Context): List<CardFilter> = CardFilters.decode(of(context).getString(KEY_CARD_FILTERS, null))

    fun setCardFilters(context: Context, filters: List<CardFilter>) {
        of(context).edit().putString(KEY_CARD_FILTERS, CardFilters.encode(filters)).apply()
    }

    /** Som de corrida ótima (tudo verde no Card); padrão: [GreatSound.DEFAULT]. */
    fun greatSound(context: Context): GreatSound = GreatSound.fromId(of(context).getString(KEY_GREAT_SOUND, null))

    fun setGreatSound(context: Context, sound: GreatSound) {
        of(context).edit().putString(KEY_GREAT_SOUND, sound.id).apply()
    }

    /** Som do celular escolhido para [GreatSound.PHONE] (null = padrão de notificação). */
    fun greatSoundUri(context: Context): Uri? = of(context).getString(KEY_GREAT_SOUND_URI, null)?.let(Uri::parse)

    fun setGreatSoundUri(context: Context, uri: Uri?) {
        of(context).edit().putString(KEY_GREAT_SOUND_URI, uri?.toString()).apply()
    }

    /**
     * Aviso de corrida com parada no caminho ("1 parada" no cartão); padrão: [OfferSounds.STOP_DEFAULT].
     * [GreatSound.OFF] = aviso desligado.
     */
    fun stopSound(context: Context): GreatSound =
        of(context).getString(KEY_STOP_SOUND, null)?.let { GreatSound.fromId(it) } ?: OfferSounds.STOP_DEFAULT

    fun setStopSound(context: Context, sound: GreatSound) {
        of(context).edit().putString(KEY_STOP_SOUND, sound.id).apply()
    }

    /** Som do celular escolhido para o aviso de parada (null = padrão de notificação). */
    fun stopSoundUri(context: Context): Uri? = of(context).getString(KEY_STOP_SOUND_URI, null)?.let(Uri::parse)

    fun setStopSoundUri(context: Context, uri: Uri?) {
        of(context).edit().putString(KEY_STOP_SOUND_URI, uri?.toString()).apply()
    }

    /**
     * Aviso de corrida exclusiva (selo "Exclusivo" da Uber); padrão: [OfferSounds.EXCLUSIVE_DEFAULT].
     * [GreatSound.OFF] = aviso desligado.
     */
    fun exclusiveSound(context: Context): GreatSound =
        of(context).getString(KEY_EXCLUSIVE_SOUND, null)?.let { GreatSound.fromId(it) } ?: OfferSounds.EXCLUSIVE_DEFAULT

    fun setExclusiveSound(context: Context, sound: GreatSound) {
        of(context).edit().putString(KEY_EXCLUSIVE_SOUND, sound.id).apply()
    }

    /** Som do celular escolhido para o aviso de corrida exclusiva (null = padrão de notificação). */
    fun exclusiveSoundUri(context: Context): Uri? = of(context).getString(KEY_EXCLUSIVE_SOUND_URI, null)?.let(Uri::parse)

    fun setExclusiveSoundUri(context: Context, uri: Uri?) {
        of(context).edit().putString(KEY_EXCLUSIVE_SOUND_URI, uri?.toString()).apply()
    }

    /** Cores da corrida exclusiva no Card (borda e fundo; Card → Card de corridas → *Corrida exclusiva*). */
    fun exclusiveLook(context: Context): ExclusiveLook = ExclusiveLook.decode(of(context).getString(KEY_EXCLUSIVE_LOOK, null))

    fun setExclusiveLook(context: Context, look: ExclusiveLook) {
        of(context).edit().putString(KEY_EXCLUSIVE_LOOK, look.encode()).apply()
    }

    /** Última meta do dia comemorada com o som de dinheiro (`DayGoal.mark`). */
    fun goalMark(context: Context): String? = of(context).getString(KEY_GOAL_MARK, null)

    fun setGoalMark(context: Context, mark: String) {
        of(context).edit().putString(KEY_GOAL_MARK, mark).apply()
    }

    /** Último dia em que o custo fixo do dia ficou pago com som (`core/goal/FixedDayGoal`). */
    fun fixedGoalMark(context: Context): String? = of(context).getString(KEY_FIXED_GOAL_MARK, null)

    fun setFixedGoalMark(context: Context, mark: String) {
        of(context).edit().putString(KEY_FIXED_GOAL_MARK, mark).apply()
    }

    /** Aparência do botão "M" (cores, giro e som da meta), escolhida no painel ⚙ do próprio botão. */
    fun bubbleStyle(context: Context): BubbleStyle = BubbleStyle.decode(of(context).getString(KEY_BUBBLE_STYLE, null))

    fun setBubbleStyle(context: Context, style: BubbleStyle) {
        of(context).edit().putString(KEY_BUBBLE_STYLE, style.encode()).apply()
    }

    /** O que aparece na notificação da corrida aceita (menu Card → Notificação). */
    fun noticeLayout(context: Context): NoticeLayout = NoticeLayout.decode(of(context).getString(KEY_NOTICE_LAYOUT, null))

    fun setNoticeLayout(context: Context, layout: NoticeLayout) {
        of(context).edit().putString(KEY_NOTICE_LAYOUT, layout.encode()).apply()
    }

    /** O que aparece em cada oferta do Histórico de ofertas (Ofertas → ⚙). */
    fun offerListLayout(context: Context): OfferListLayout =
        OfferListLayout.decode(of(context).getString(KEY_OFFER_LIST_LAYOUT, null))

    fun setOfferListLayout(context: Context, layout: OfferListLayout) {
        of(context).edit().putString(KEY_OFFER_LIST_LAYOUT, layout.encode()).apply()
    }

    /**
     * Chave do Google colada pelo usuário (fica só no celular, fora do APK): Street View Static API
     * para as fotos da rua e Maps Static API para o satélite.
     */
    fun streetViewKey(context: Context): String? =
        of(context).getString(KEY_STREETVIEW_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setStreetViewKey(context: Context, key: String?) {
        of(context).edit().putString(KEY_STREETVIEW_KEY, key?.trim()?.takeIf { it.isNotEmpty() }).apply()
    }

    /** Fotos da rua no Card (padrão: ligado; só aparecem com a chave colada). */
    fun isStreetViewOn(context: Context): Boolean = of(context).getBoolean(KEY_STREETVIEW_ON, true)

    fun setStreetViewOn(context: Context, on: Boolean) {
        of(context).edit().putBoolean(KEY_STREETVIEW_ON, on).apply()
    }

    fun streetViewEnabled(context: Context): Boolean = isStreetViewOn(context) && streetViewKey(context) != null

    /** Fotos pedidas ao Google no mês. */
    fun streetViewBudget(context: Context): StreetViewBudget =
        StreetViewBudget.decode(of(context).getString(KEY_STREETVIEW_BUDGET, null))

    fun setStreetViewBudget(context: Context, budget: StreetViewBudget) {
        of(context).edit().putString(KEY_STREETVIEW_BUDGET, budget.encode()).apply()
    }

    /** Imagens de satélite (Maps Static API) pedidas ao Google no mês — contador separado das fotos da rua. */
    fun satelliteBudget(context: Context): StreetViewBudget =
        StreetViewBudget.decode(of(context).getString(KEY_SATELLITE_BUDGET, null))

    fun setSatelliteBudget(context: Context, budget: StreetViewBudget) {
        of(context).edit().putString(KEY_SATELLITE_BUDGET, budget.encode()).apply()
    }

    /** Zoom do satélite (padrão 8× = zoom 20 no Card, ~90 m; 1× = como era antes). */
    fun satelliteZoom(context: Context): SatelliteZoom =
        SatelliteZoom.fromId(of(context).getString(KEY_SATELLITE_ZOOM, null))

    fun setSatelliteZoom(context: Context, zoom: SatelliteZoom) {
        of(context).edit().putString(KEY_SATELLITE_ZOOM, zoom.id).apply()
    }

    /** Zoom das fotos da rua (padrão 1× = campo de visão de antes). */
    fun streetZoom(context: Context): StreetZoom = StreetZoom.fromId(of(context).getString(KEY_STREET_ZOOM, null))

    fun setStreetZoom(context: Context, zoom: StreetZoom) {
        of(context).edit().putString(KEY_STREET_ZOOM, zoom.id).apply()
    }

    /** Enquadramento da foto da rua (padrão Rua: a câmera olha a via, não a fachada). */
    fun streetFraming(context: Context): StreetFraming =
        StreetFraming.fromId(of(context).getString(KEY_STREET_FRAMING, null))

    fun setStreetFraming(context: Context, framing: StreetFraming) {
        of(context).edit().putString(KEY_STREET_FRAMING, framing.id).apply()
    }

    /** Inclinação da câmera para baixo, em graus, nos enquadramentos Rua e Mista. */
    fun streetTilt(context: Context): Int =
        StreetTilt.snap(of(context).getInt(KEY_STREET_TILT, StreetTilt.DEFAULT))

    fun setStreetTilt(context: Context, deg: Int) {
        of(context).edit().putInt(KEY_STREET_TILT, StreetTilt.snap(deg)).apply()
    }

    /**
     * Fotos do Card: foto da rua ou satélite. Toque numa foto do Card troca (e fica salvo para as
     * próximas corridas); também dá para escolher em Card → Card de corridas.
     */
    fun photoView(context: Context): PhotoView = PhotoView.fromId(of(context).getString(KEY_PHOTO_VIEW, null))

    fun setPhotoView(context: Context, view: PhotoView) {
        of(context).edit().putString(KEY_PHOTO_VIEW, view.id).apply()
    }

    /** Memória do aceite automático (`TripMatcher.snapshot`): ofertas recentes e corridas abertas. */
    fun tripMemory(context: Context): String? = of(context).getString(KEY_TRIP_MEMORY, null)

    fun setTripMemory(context: Context, text: String?) {
        of(context).edit().putString(KEY_TRIP_MEMORY, text).apply()
    }
}
