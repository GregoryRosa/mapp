package br.com.mapp.finance

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import br.com.mapp.Gate
import br.com.mapp.MappApp
import br.com.mapp.core.calendar.DayBook
import br.com.mapp.core.calendar.DayLedger
import br.com.mapp.core.calendar.HolidayAlertConfig
import br.com.mapp.core.calendar.HolidayAlertRules
import br.com.mapp.core.calendar.HolidayHistory
import br.com.mapp.core.calendar.Holidays
import br.com.mapp.overlay.ShiftTracker
import br.com.mapp.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Avisos das datas comemorativas (pedido do dono, 25/12/2026) e o diário de ganhos que alimenta o histórico
 * delas e a % de custos fixos do Card ([bookBefore]). O aviso é um alarme do Android ([AlarmManager]): sai com
 * o MApp fechado. O próximo é remarcado a cada [sync] — ao abrir o app, no alarme, ao ligar o celular, na atualização do app e na troca de hora/fuso.
 * Tudo só no aparelho.
 */
object HolidayAlerts {
    private const val TAG = "HolidayAlerts"
    private const val PREFS = "mapp_holidays"
    private const val KEY_CONFIG = "config"
    private const val KEY_SENT = "sent"
    private const val KEY_BOOK = "book"
    private const val CHANNEL_ID = "holidays"
    private const val NOTIFICATION_ID = 4125
    private const val REQUEST_ALARM = 4125
    private const val REQUEST_OPEN = 4126
    private const val MAPP_TEAL = 0xFF5EE6D8.toInt()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val _config = MutableStateFlow(HolidayAlertConfig())
    private val _book = MutableStateFlow(DayBook())
    @Volatile private var prefs: SharedPreferences? = null

    /** Dia de trabalho em que o diário foi refeito pela última vez (até a véspera dele). */
    private var builtFor: LocalDate? = null

    private fun load(ctx: Context): SharedPreferences = prefs ?: synchronized(this) {
        prefs ?: ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also {
            _config.value = HolidayAlertConfig.decode(it.getString(KEY_CONFIG, null))
            _book.value = DayBook.decode(it.getString(KEY_BOOK, null))
            prefs = it
        }
    }

    fun config(ctx: Context): StateFlow<HolidayAlertConfig> { load(ctx); return _config.asStateFlow() }

    /** Diário de ganhos por dia (anos). */
    fun book(ctx: Context): StateFlow<DayBook> { load(ctx); return _book.asStateFlow() }

    fun setConfig(ctx: Context, config: HolidayAlertConfig) {
        load(ctx).edit().putString(KEY_CONFIG, config.encode()).apply()
        _config.value = config
        schedule(ctx.applicationContext)
    }

    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch { sync(app) }
    }

    /** Remarca o próximo alarme, atualiza o diário e manda o que venceu (também o que o celular desligado perdeu). */
    suspend fun sync(ctx: Context) {
        val app = ctx.applicationContext
        lock.withLock {
            load(app)
            schedule(app)
            runCatching { updateBook(app) }.onFailure { Log.w(TAG, "Falha ao atualizar o diário de ganhos", it) }
            runCatching { sendDue(app) }.onFailure { Log.w(TAG, "Falha ao avisar a data comemorativa", it) }
        }
    }

    /**
     * Diário com todos os dias fechados antes do dia de trabalho [day]: refeito uma vez por dia, para o mês
     * que acabou entrar inteiro também quando só o copiloto ficou aberto na virada.
     */
    suspend fun bookBefore(ctx: Context, day: LocalDate): DayBook {
        val app = ctx.applicationContext
        return lock.withLock {
            load(app)
            if (builtFor != day) {
                runCatching { updateBook(app) }.onFailure { Log.w(TAG, "Falha ao atualizar o diário de ganhos", it) }
            }
            _book.value
        }
    }

    private suspend fun updateBook(app: Context) {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val current = ShiftTracker.current(app).value
        val history = ShiftTracker.history(app).value
        // O dia de trabalho ainda não fechou.
        val day = ReportMath.workDate(current?.startedAt, now, zone)
        val fresh = DayLedger.build(
            current, history,
            MappApp.repos.offers.acceptedBetween(0, now).first(),
            MappApp.repos.finance.entries(0, now).first(),
            MappApp.repos.vehicle.config().first().costPerKm,
            before = day,
            now = now,
            zone = zone,
        )
        val book = DayLedger.merge(_book.value, fresh, history, ShiftTracker.HISTORY_MAX, zone)
        builtFor = day
        if (book == _book.value) return
        load(app).edit().putString(KEY_BOOK, book.encode()).apply()
        _book.value = book
    }

    private fun sendDue(app: Context) {
        val p = load(app)
        val sent = p.getStringSet(KEY_SENT, null)?.toSet().orEmpty()
        val now = LocalDateTime.now()
        val due = HolidayAlertRules.due(_config.value, now, sent)
        if (due.isEmpty() || !Gate.isOpen(app)) return
        // Os dois avisos do mesmo dia vencidos juntos (celular desligado) viram um só.
        val done = due.groupBy { it.day }.filter { (day, _) -> notify(app, day, now.toLocalDate()) }.values.flatten()
        if (done.isEmpty()) return
        val marks = HolidayAlertRules.prune(sent + done.map { it.id }, now.toLocalDate())
        p.edit().putStringSet(KEY_SENT, marks).apply()
    }

    /** Aviso de teste: a próxima data comemorativa, na hora. false = notificações do MApp desligadas. */
    fun test(ctx: Context): Boolean {
        val today = LocalDate.now()
        load(ctx)
        return notify(ctx.applicationContext, Holidays.nextDay(today.plusDays(1)), today)
    }

    fun canNotify(ctx: Context): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }

    private fun notify(app: Context, day: LocalDate, today: LocalDate): Boolean {
        if (!canNotify(app)) return false
        val stats = Holidays.of(day).map { HolidayHistory.stats(_book.value.days, it, day.year, today) }
        if (stats.isEmpty()) return false
        val text = HolidayText.notice(day, today, stats, RoutineStore.routine(app).value.isOff(day))
        val nm = NotificationManagerCompat.from(app)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("Datas comemorativas")
                .setDescription("Avisa antes de cada data comemorativa, com o que ela rendeu nos anos anteriores")
                .build(),
        )
        val open = PendingIntent.getActivity(
            app,
            REQUEST_OPEN,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setColor(MAPP_TEAL)
            .setContentTitle(text.title)
            .setContentText(text.short)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.full))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        return try {
            nm.notify(day.toString(), NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Sem permissão de notificação", e)
            false
        }
    }

    /** Um alarme só, o do próximo aviso. Sem alarme exato: o Android pode atrasar alguns minutos. */
    private fun schedule(app: Context) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val alarm = PendingIntent.getBroadcast(
            app,
            REQUEST_ALARM,
            Intent(app, HolidayReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val next = HolidayAlertRules.next(_config.value, LocalDateTime.now())
        if (next == null) {
            am.cancel(alarm)
            return
        }
        val at = next.at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm)
    }

    /** Alarme do aviso e eventos que apagam ou deslocam o alarme (celular ligado, app atualizado, hora trocada). */
    internal fun onBroadcast(ctx: Context, pending: BroadcastReceiver.PendingResult) {
        scope.launch {
            try {
                sync(ctx)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Acorda o MApp fechado para o aviso da data comemorativa. */
class HolidayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        HolidayAlerts.onBroadcast(context.applicationContext, goAsync())
    }
}
