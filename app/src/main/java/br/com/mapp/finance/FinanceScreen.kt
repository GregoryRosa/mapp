@file:OptIn(ExperimentalMaterial3Api::class)

package br.com.mapp.finance

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RequestQuote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.MappApp
import br.com.mapp.core.earnings.UberExtra
import br.com.mapp.core.goal.GoalForecast
import br.com.mapp.core.goal.GoalPace
import br.com.mapp.core.goal.GoalPlan
import br.com.mapp.core.goal.PaceFixed
import br.com.mapp.core.goal.Routine
import br.com.mapp.core.goal.RoutineOutlook
import br.com.mapp.core.goal.RoutineProfile
import br.com.mapp.core.goal.Routines
import br.com.mapp.core.goal.TypicalDay
import br.com.mapp.core.goal.TypicalDays
import br.com.mapp.core.goal.WorkDays
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.receipt.Receipt
import br.com.mapp.core.receipt.ReceiptReader
import br.com.mapp.core.receipt.TotalSource
import br.com.mapp.core.repo.EntryKind
import br.com.mapp.core.repo.FinanceEntry
import br.com.mapp.core.repo.Goals
import br.com.mapp.core.shift.CostSplit
import br.com.mapp.core.shift.FixedPlan
import br.com.mapp.core.shift.PeriodTotals
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.overlay.OverlayPrefs
import br.com.mapp.overlay.ShiftTracker
import br.com.mapp.ui.MappColors
import br.com.mapp.ui.Routes
import br.com.mapp.ui.SupportTab
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.launch
import br.com.mapp.ui.GlassSurface
import br.com.mapp.ui.IconText

private val EXPENSE_CATEGORIES = listOf("Combustível", "Manutenção", "Alimentação", "Lavagem", "Outros")
private const val OTHER_PLATFORM = "Outros"

/** Abas da tela Financeiro, com os mesmos ícones do menu da tela inicial. */
private enum class FinanceTab(val label: String, val icon: ImageVector) {
    EARNINGS("Ganhos e gastos", Icons.Outlined.AccountBalanceWallet),
    REPORTS("Relatórios", Icons.Outlined.BarChart),
    FIXED_COSTS("Custos fixos", Icons.Outlined.RequestQuote),
}

/** Tela Financeiro: abas Ganhos e gastos, Relatórios e Custos fixos (antes eram 3 telas do menu). */
@Composable
fun FinanceScreen(onBack: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showGoals by remember { mutableStateOf(false) }
    SupportTab(Routes.FINANCE, FinanceTab.entries[tab].label)
    Scaffold(
        topBar = {
            BackTopBar("Financeiro", onBack) {
                if (tab == FinanceTab.EARNINGS.ordinal) {
                    IconButton(onClick = { showGoals = true }) { Icon(Icons.Filled.Flag, contentDescription = "Metas") }
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent, contentColor = MappColors.Teal) {
                FinanceTab.entries.forEach { t ->
                    Tab(
                        selected = tab == t.ordinal,
                        onClick = { tab = t.ordinal },
                        selectedContentColor = MappColors.Teal,
                        unselectedContentColor = MappColors.TextDim,
                    ) {
                        Icon(t.icon, contentDescription = null, modifier = Modifier.padding(top = 10.dp).size(22.dp))
                        Text(
                            t.label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp, end = 4.dp, bottom = 10.dp),
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (FinanceTab.entries[tab]) {
                    FinanceTab.EARNINGS -> EarningsTab(showGoals = showGoals, onGoalsDone = { showGoals = false })
                    FinanceTab.REPORTS -> ReportsTab()
                    FinanceTab.FIXED_COSTS -> FixedCostsTab()
                }
            }
        }
    }
}

/** Aba Ganhos e gastos: Hoje, Semana, Mês e os lançamentos. Metas abrem pelo 🚩 da barra de cima. */
@Composable
private fun EarningsTab(showGoals: Boolean, onGoalsDone: () -> Unit) {
    val repos = MappApp.repos
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    val zone = remember { ZoneId.systemDefault() }
    val ctx = LocalContext.current
    // Modo simples por padrão (tarefa 19): só bruto, custos e líquido, com "?" em cada um.
    var detailed by remember { mutableStateOf(FinanceMode.detailed(ctx)) }
    val openShift by remember { ShiftTracker.current(ctx) }.collectAsStateWithLifecycle()
    // "Hoje" = dia de trabalho: com jornada aberta depois da meia-noite, ainda é o dia em que ela começou.
    val todayDate = ReportMath.workDate(openShift?.startedAt, now, zone)
    // Dia escolhido no calendário da seção "Hoje" (null = hoje). Guardado como dia epoch.
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val date = pickedDay?.let { LocalDate.ofEpochDay(it) }?.takeIf { it <= todayDate } ?: todayDate
    // Períodos são data classes: recalculados a cada minuto, só mudam na virada do dia/semana/mês.
    val day = if (date == todayDate) ReportMath.workDay(openShift?.startedAt, now, zone) else ReportMath.day(date, zone)
    val week = ReportMath.uberWeek(now, zone)
    val month = ReportMath.currentMonth(now, zone)

    val entries by remember(month) { repos.finance.entries(month.from, month.to) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val goals by remember { repos.finance.goals() }.collectAsStateWithLifecycle(initialValue = Goals())

    // Mesma conta da tela inicial e do histórico: jornadas + corridas aceitas fora de jornada + lançamentos.
    val dayTotals = rememberPeriodTotals(day, now)
    val weekTotals = rememberPeriodTotals(week, now)
    val monthTotals = rememberPeriodTotals(month, now)
    // Lucro do dia de trabalho de hoje (mesmo com outro dia escolhido no calendário): base do ritmo.
    val todayTotals = rememberPeriodTotals(ReportMath.workDay(openShift?.startedAt, now, zone), now)

    // Metas são de LUCRO LÍQUIDO (bruto − custo do carro − gastos lançados): é o que precisa sobrar.
    // Meta da semana = a meta mensal dividida pelas semanas (ou a soma das metas dos dias, sem mensal).
    val monday = ReportMath.dateOf(week.from, zone)
    val yearMonth = YearMonth.from(ReportMath.dateOf(month.from, zone))
    val shiftHistory by remember { ShiftTracker.history(ctx) }.collectAsStateWithLifecycle()
    val costCfg by remember { repos.vehicle.config() }.collectAsStateWithLifecycle(VehicleCostConfig())
    // Rotina (🚩 Metas → Sua rotina): folgas do outro emprego rendem mais e levam uma parte maior da meta.
    val routine by remember { RoutineStore.routine(ctx) }.collectAsStateWithLifecycle()
    val profile = remember(shiftHistory, costCfg, routine, todayDate) {
        RoutineStore.profile(shiftHistory, costCfg.costPerKm, routine, todayDate, zone, now)
    }
    val factor = remember(routine, profile) { Routines.factor(routine, profile) }
    // A meta mensal vai só para os dias que você costuma rodar (pela chance de rodar em cada um).
    val chance = remember(routine, profile) { Routines.chance(routine, profile) }
    val weekGoal = remember(goals, monday, factor, chance) { GoalPlan.weekGoal(goals, monday, factor, chance) }
    val weekProgress = ReportMath.goalProgress(weekTotals.net, weekGoal?.amount)
    val monthProgress = ReportMath.goalProgress(monthTotals.net, goals.monthly)
    // Em que dia bate a meta no ritmo atual (ou quanto fica faltando). Ritmo = lucro por DIA RODADO
    // (folga não puxa a média); os dias comuns que faltam contam pelo costume de cada dia da semana e as
    // folgas marcadas pela chance de rodar nelas.
    val workedDays = remember(shiftHistory, openShift) { WorkDays.of(shiftHistory + listOfNotNull(openShift), zone) }
    val habit = remember(workedDays, todayDate, routine) { WorkDays.habit(workedDays, todayDate, routine::isOff) }
    val workingToday = openShift != null || todayDate in workedDays || todayTotals.rides > 0
    val weight = { d: LocalDate -> GoalPlan.weight(goals, d, factor) }
    val worked = { d: LocalDate -> d in workedDays }
    val outlook = if (routine.otherJob) RoutineOutlook(routine::isOff, profile.off, profile.offWorkRate) else null
    // Custos fixos: cada dia paga primeiro a sua parte; com as metas do DIA e da SEMANA batidas, o lucro acima
    // da do dia adianta o fixo do mês (GoalAdvance). O ritmo é medido antes dos fixos e o fixo do mês entra uma vez só.
    val fixedLeft = if (costCfg.hasFixed && YearMonth.from(todayDate) == yearMonth) {
        val since = costCfg.ledger.since ?: FixedPlan.startDate(shiftHistory, openShift, now, zone)
        val target = FixedPlan.monthTarget(costCfg.fixedMonthTotal, yearMonth, since)
        Triple(target, (target - monthTotals.fixedCost).coerceAtLeast(0.0),
            FixedPlan.monthTarget(costCfg.fixedMonthTotal, yearMonth.plusMonths(1), since))
    } else {
        null
    }
    // Dia normal (sem os dias fora da curva) — com outro emprego, o dia comum (as folgas têm média própria).
    val typicalDay = profile.common
    val paceFixed = { paid: Double ->
        fixedLeft?.let { (target, left, next) ->
            PaceFixed(
                paid, todayTotals.fixedCost, left, target, next,
                weekGoal = { m -> GoalPlan.weekGoal(goals, m, factor, chance)?.amount }, weekNet = weekTotals.net,
                dayGoal = { d -> GoalPlan.dayGoal(goals, d, factor, chance) }, todayNet = todayTotals.net,
            )
        }
    }
    val weekForecast = weekProgress?.let {
        GoalPace.forecast(
            it.goal, weekTotals.net, todayTotals.net, GoalPlan.weekDays(monday), todayDate, weight, worked, workingToday, habit,
            paceFixed(weekTotals.fixedCost), weekTotals.gross, todayTotals.gross, typicalDay, outlook,
        )
    }
    val monthForecast = monthProgress?.let {
        GoalPace.forecast(
            it.goal, monthTotals.net, todayTotals.net, GoalPlan.daysOf(yearMonth), todayDate, weight, worked, workingToday, habit,
            paceFixed(monthTotals.fixedCost), monthTotals.gross, todayTotals.gross, typicalDay, outlook,
        )
    }
    val fixedToPay = fixedLeft?.second ?: 0.0
    val monthWorkDays = remember(habit, yearMonth, routine) { TypicalDays.workDaysIn(yearMonth, habit, routine::isOff) }
    // Folgas marcadas no mês × chance de rodar nelas (para a conferência da meta no 🚩 Metas).
    val monthOffDays = if (routine.otherJob) {
        GoalPlan.daysOf(yearMonth).count(routine::isOff) * profile.offWorkRate
    } else {
        0.0
    }
    val monthFixedTotal = if (costCfg.hasFixed) costCfg.fixedMonthTotal else 0.0
    // Gastos lançados por dia rodado nos últimos 30 dias: o mês típico do 🚩 Metas também paga eles.
    val windowEntries by remember(todayDate) {
        repos.finance.entries(
            todayDate.minusDays(TypicalDays.WINDOW_DAYS).atStartOfDay(zone).toInstant().toEpochMilli(),
            todayDate.atStartOfDay(zone).toInstant().toEpochMilli() - 1,
        )
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val expensePerDay = remember(windowEntries, workedDays, todayDate) {
        TypicalDays.expensePerDay(windowEntries, workedDays, todayDate, zone)
    }
    val monthCosts = remember(monthTotals) { CostSplit.breakdown(monthTotals) }
    // Meses fechados (dia 1 ao último dia), do mais recente para trás; só os que tiveram movimento.
    val closedPeriods = remember(month) { ReportMath.closedMonths(CLOSED_MONTHS, month.from + 1, zone) }
    val closedTotals = rememberPeriodsTotals(closedPeriods, now)
    val closed = closedPeriods.zip(closedTotals).filter { !it.second.isEmpty }

    var showPicker by remember { mutableStateOf(false) }
    // Saveable: a foto da nota abre o app da câmera, e a tela pode ser recriada antes de o diálogo voltar.
    var showEntryDialog by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editing = editingId?.let { id -> entries.firstOrNull { it.id == id } }
    var toDelete by remember { mutableStateOf<FinanceEntry?>(null) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                ModeChips(detailed) {
                    detailed = it
                    FinanceMode.setDetailed(ctx, it)
                }
            }
            // Corrida que ficou aberta numa jornada encerrada: ✓ Finalizada / ✕ Não aconteceu.
            item { StrandedRidesCard() }
            item {
                PeriodCard(
                    detailed = detailed,
                    title = dayTitle(date, todayDate),
                    subtitle = null,
                    totals = dayTotals,
                    // Com meta mensal, a parte dela no dia (igual à semana); sem ela, a meta do dia.
                    goal = ReportMath.goalProgress(dayTotals.net, GoalPlan.dayGoal(goals, date, factor, chance)),
                    goalExtraLine = true,
                    goalHint = true,
                    titleActions = {
                        IconButton(onClick = { showPicker = true }) {
                            Icon(Icons.Outlined.CalendarMonth, contentDescription = "Escolher o dia")
                        }
                        if (date != todayDate) {
                            TextButton(onClick = { pickedDay = null }) { Text("Hoje") }
                        }
                    },
                )
            }
            item {
                PeriodCard(
                    detailed = detailed,
                    title = "Semana",
                    subtitle = "Seg ${Format.day(week.from)} às 4h até seg ${Format.day(week.to)} às 4h (fechamento da Uber)",
                    totals = weekTotals,
                    goal = weekProgress,
                    goalHint = true,
                    forecast = weekForecast?.let { f ->
                        weekProgress?.let { p -> weekForecastText(f, p, todayDate, fixedToPay, typicalDay != null) }
                    },
                    noGoalText = "Sem meta da semana: defina a meta mensal na bandeira (ela é dividida pelas semanas).",
                )
            }
            item {
                PeriodCard(
                    detailed = detailed,
                    title = "Mês · ${ReportMath.monthName(month.from, zone)}",
                    subtitle = null,
                    totals = monthTotals,
                    goal = monthProgress,
                    goalHint = true,
                    forecast = monthForecast?.let { f ->
                        monthProgress?.let { p -> monthForecastText(f, p, todayDate, fixedLeft, typicalDay != null) }
                    },
                    footer = {
                        if (!monthCosts.isEmpty) {
                            HorizontalDivider(Modifier.padding(vertical = 4.dp))
                            CostBreakdownBlock(monthCosts, monthTotals.km)
                        }
                    },
                )
            }
            if (detailed && closed.isNotEmpty()) {
                item { SectionTitle("Meses fechados") }
                items(closed, key = { "mes-" + it.first.from }) { (p, t) -> ClosedMonthCard(p, t, zone) }
            }
            if (detailed && monthTotals.rides > 0) {
                item {
                    Text(
                        "Ganhos incluem ${monthTotals.rides} corridas do mês (${Format.brl(monthTotals.ridesGross)}), " +
                            "contadas sozinhas pela jornada e pelo histórico de ofertas. Não lance essas corridas de novo aqui.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (detailed) item { UberExtraRow() }
            item { SectionTitle("Lançamentos do mês") }
            if (entries.isEmpty()) {
                item { EmptyText("Nenhum lançamento neste mês. Toque em Lançar para registrar um ganho ou gasto.") }
            }
            items(entries, key = { it.id }) { e ->
                EntryRow(
                    entry = e,
                    onClick = { editingId = e.id; showEntryDialog = true },
                    onDelete = { toDelete = e },
                )
            }
        }
        ExtendedFloatingActionButton(
            text = { Text("Lançar") },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            onClick = { editingId = null; showEntryDialog = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }

    if (showPicker) {
        DayPickerDialog(
            selected = date,
            today = todayDate,
            onPick = { picked -> pickedDay = if (picked == todayDate) null else picked.toEpochDay() },
            onDismiss = { showPicker = false },
        )
    }
    // Editando: espera a lista do mês carregar (tela recriada) para não abrir como lançamento novo.
    if (showEntryDialog && (editingId == null || editing != null)) {
        EntryDialog(
            initial = editing,
            onDismiss = { showEntryDialog = false },
            onSave = { entry ->
                scope.launch { repos.finance.save(entry) }
                showEntryDialog = false
            },
        )
    }
    if (showGoals) {
        GoalsDialog(
            goals = goals,
            month = yearMonth,
            monthLabel = ReportMath.monthName(month.from, zone),
            typical = typicalDay,
            workDays = monthWorkDays,
            fixedTotal = monthFixedTotal,
            expensePerDay = expensePerDay,
            routine = routine,
            profile = profile,
            offDays = monthOffDays,
            factor = factor,
            chance = chance,
            today = todayDate,
            onRoutine = { RoutineStore.set(ctx, it) },
            onDismiss = onGoalsDone,
            onSave = { g ->
                scope.launch { repos.finance.saveGoals(g) }
                onGoalsDone()
            },
        )
    }
    toDelete?.let { e ->
        ConfirmDeleteDialog(
            title = "Excluir lançamento?",
            text = "${e.category} · ${Format.brl(e.amount)} em ${Format.dayTime(e.atMillis)}",
            onConfirm = { scope.launch { repos.finance.delete(e.id) } },
            onDismiss = { toDelete = null },
        )
    }
}

/**
 * Chave do **ganho extra da Uber** automático: com o copiloto ligado, na tela inicial da Uber o MApp
 * compara o "Hoje" dela com as corridas contadas e lança a diferença (`overlay/UberExtraSync`).
 */
@Composable
private fun UberExtraRow() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(OverlayPrefs.isUberExtraOn(ctx)) }
    GlassSurface(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ganho extra da Uber sozinho", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (on) "Na tela inicial da Uber, o MApp compara o \"Hoje\" dela com as corridas contadas. " +
                        "O que a Uber pagou a mais (percurso maior, destino mudado, gorjeta, taxa de cancelamento) " +
                        "fica em \"Ganho extra\", um lançamento por dia atualizado sozinho."
                    else "Desligado: a diferença para o \"Hoje\" da Uber não é lançada.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.TextDim,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = on, onCheckedChange = { on = it; OverlayPrefs.setUberExtraOn(ctx, it) })
        }
    }
}

/** Quantos meses fechados aparecem embaixo do Mês (o histórico de jornadas guarda até 400). */
private const val CLOSED_MONTHS = 12

/**
 * Mês fechado: card menor (mês, bruto, corridas, km e líquido); toque abre os números e cada custo
 * com o valor tirado do bruto — "Combustível (23%)".
 */
@Composable
private fun ClosedMonthCard(p: Period, t: PeriodTotals, zone: ZoneId) {
    val costs = remember(t) { CostSplit.breakdown(t) }
    val netPct = CostSplit.percentOf(t.net, t.gross)
    ClosedPeriodCard(
        key = p.from,
        title = ReportMath.monthTitle(p.from, zone),
        value = Format.brl(t.gross),
        summary = "${Format.day(p.from, zone)} a ${Format.day(p.to, zone)} · ${t.rides} corrida${if (t.rides == 1) "" else "s"} · " +
            "${Format.km(t.km)} · líquido ${Format.withPercent(Format.brl(t.net), netPct)}",
    ) {
        StatRow(
            Triple("Bruto", Format.brl(t.gross), Color.Unspecified),
            Triple("Custos", Format.brl(t.cost), RedSignal),
            Triple("Líquido", Format.brl(t.net), profitColor(t.net)),
        )
        StatRow(
            Triple("Corridas", t.rides.toString(), Color.Unspecified),
            Triple("Tempo", ShiftMath.duration(t.hours), Color.Unspecified),
            Triple("Km rodados", Format.km(t.km), Color.Unspecified),
        )
        if (t.km > 0) {
            Text(
                "${Format.perKm(t.perKm)} · ${Format.perHour(t.perHour)} bruto · " +
                    "${Format.perKm(t.netPerKm)} · ${Format.perHour(t.netPerHour)} líquido",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(4.dp))
        CostBreakdownBlock(costs, t.km)
    }
}

/** "Hoje", "Ontem, 12/11" ou "Qua, 11/11". */
private fun dayTitle(date: LocalDate, today: LocalDate): String {
    val dm = "%02d/%02d".format(date.dayOfMonth, date.monthValue)
    return when (date) {
        today -> "Hoje"
        today.minusDays(1) -> "Ontem, $dm"
        else -> "${Format.WEEKDAYS[date.dayOfWeek.value - 1]}, $dm"
    }
}

/**
 * Previsão da meta no card da **Semana** (pedido do dono, 06/12/2026): primeiro a semana, depois as contas
 * do mês. 🎯 quanto falta e quanto de bruto precisa por dia de trabalho (comparado com o dia normal) e
 * ✅/⚠️ se, no dia normal, bate e quando — ou com quanto fecha. Batida: o que passar dela vai para as
 * contas do mês. Valores sem centavos (são estimativas).
 */
private fun weekForecastText(
    f: GoalForecast,
    p: GoalProgress,
    today: LocalDate,
    fixedLeft: Double,
    normal: Boolean,
): String? {
    val label = if (normal) "seu normal" else "sua média"
    val pace = if (normal) "No seu ritmo normal" else "Na sua média"
    return when (f) {
        GoalForecast.Reached ->
            if (fixedLeft >= 0.005) {
                "✅ Meta da semana batida! Cada dia enche a meta dele e o que passar vai para as contas do mês " +
                    "(faltam ${Format.brlWhole(fixedLeft)})."
            } else {
                "✅ Meta da semana batida! O que passar dela é lucro do mês."
            }
        GoalForecast.NoPace -> "Ainda sem corridas para calcular o seu ritmo."
        is GoalForecast.ReachOn -> listOfNotNull(
            needLine(weekPrefix(p), f.neededGrossPerDay, f.neededPerDay,
                f.daysLeft, f.onlyToday, f.grossPerDay, label, f.neededGrossOffDay, f.offDaysLeft, f.commonDaysLeft),
            "✅ $pace, você bate ${whenText(f.date, today)}.",
        ).joinToString("\n")
        is GoalForecast.Short ->
            if (f.outOfReach) {
                val amount = amountText(f.neededGrossPerDay, f.neededPerDay)
                val day = if (f.onlyToday) "hoje" else "por dia"
                "⚠️ Para bater a semana precisaria de $amount $day — bem acima do $label" +
                    (f.grossPerDay?.let { " (${Format.brlWhole(it)})." } ?: ".")
            } else {
                listOfNotNull(
                    needLine(weekPrefix(p), f.neededGrossPerDay,
                        f.neededPerDay, f.daysLeft, f.onlyToday, f.grossPerDay, label,
                        f.neededGrossOffDay, f.offDaysLeft, f.commonDaysLeft),
                    "⚠️ $pace, fecha a semana com ~${Format.brlWhole(f.projected)} (${Format.brlWhole(f.missing)} abaixo da meta).",
                ).joinToString("\n")
            }
    }
}

/**
 * Previsão da meta no card do **Mês**: 🧾 quanto das contas do mês (custo fixo) já foi pago e, no dia
 * normal, quando elas acabam e com quanto de lucro o mês fecha (✅ bate / ⚠️ não bate, com o bruto por
 * dia que a meta pede). [fixed] = total do mês, quanto falta e o do mês seguinte (null sem fixo).
 */
private fun monthForecastText(
    f: GoalForecast,
    p: GoalProgress,
    today: LocalDate,
    fixed: Triple<Double, Double, Double>?,
    normal: Boolean,
): String? {
    val bills = fixed?.let { (target, left, _) ->
        if (left < 0.005) {
            "🧾 Contas do mês pagas ✅ — daqui pra frente é lucro."
        } else {
            "🧾 Contas do mês: ${Format.brlWhole(target - left)} de ${Format.brlWhole(target)} pagas."
        }
    }
    val pace = if (normal) "No seu ritmo normal" else "Na sua média"
    val label = if (normal) "seu normal" else "sua média"
    fun payoff(date: LocalDate?): String = when (date) {
        null -> ""
        today -> "paga as contas hoje e "
        else -> "paga as contas até ${shortDate(date)} e "
    }
    val goal = Format.brlWhole(p.goal)
    return when (f) {
        GoalForecast.Reached -> bills
        GoalForecast.NoPace -> listOfNotNull(bills, "Ainda sem corridas para calcular o seu ritmo.").joinToString("\n")
        is GoalForecast.ReachOn -> listOfNotNull(
            bills,
            "✅ $pace, ${payoff(f.fixedPaidOn)}fecha o mês com ~${Format.brlWhole(f.projected)} de lucro (meta $goal).",
        ).joinToString("\n")
        is GoalForecast.Short -> {
            // Três linhas (pedido do dono, 06/12/2026): contas, como o mês fecha no dia normal e o que a meta pede.
            val gross = f.grossPerDay?.let { " (${Format.brlWhole(it)} de bruto)" } ?: ""
            val bills2 = f.fixedPaidOn?.let { d ->
                val dm = "%02d/%02d".format(d.dayOfMonth, d.monthValue)
                when {
                    d == today -> "as contas terminam hoje e "
                    d == d.withDayOfMonth(d.lengthOfMonth()) -> "as contas só terminam em $dm e "
                    else -> "as contas terminam em $dm e "
                }
            } ?: ""
            val target = when {
                f.daysLeft <= 0 || (f.neededGrossPerDay == null && f.neededPerDay == null) -> null
                f.outOfReach ->
                    "🎯 Para bater a meta precisaria de ${amountText(f.neededGrossPerDay, f.neededPerDay)} por dia — " +
                        "bem acima do $label."
                else -> needLine(
                    "🎯 Para bater a meta, ", f.neededGrossPerDay, f.neededPerDay, f.daysLeft, f.onlyToday, null, label,
                    f.neededGrossOffDay, f.offDaysLeft, f.commonDaysLeft,
                )
            }
            listOfNotNull(
                bills,
                "⚠️ $pace$gross, ${bills2}o mês fecha com ~${Format.brlWhole(f.projected)} de lucro — abaixo da meta de $goal.",
                target,
            ).joinToString("\n")
        }
    }
}

/**
 * "🎯 Faltam R$ 237 de lucro para a meta da semana. Para chegar lá, " — a meta é de lucro líquido, e o
 * que vem depois ([needLine]) é o **bruto** que o motorista precisa faturar por dia. Texto mudado a pedido
 * do dono (14/12/2026): "Faltam R$ 237…: ~R$ 178 de bruto nos dias comuns" parecia que o dia normal dele
 * rendia R$ 178 e a meta batia em 2 dias.
 */
private fun weekPrefix(p: GoalProgress): String =
    "🎯 Faltam ${Format.brlWhole(p.remaining)} de lucro para a meta da semana. Para chegar lá, "

/**
 * "🎯 Faltam R$ 160 de lucro para a meta da semana. Para chegar lá, fature mais ~R$ 230 de bruto hoje
 * (seu normal: R$ 400)." — [prefix] + o bruto que precisa faturar por dia de trabalho + o dia normal.
 */
private fun needLine(
    prefix: String,
    neededGross: Double?,
    neededProfit: Double?,
    daysLeft: Int,
    onlyToday: Boolean,
    grossPerDay: Double?,
    label: String,
    offGross: Double? = null,
    offLeft: Int = 0,
    commonLeft: Int = 0,
): String? {
    if (daysLeft <= 0 || (neededGross == null && neededProfit == null)) return null
    // Sem o bruto, o que falta é lucro: "tire ~R$ X de lucro".
    val verb = if (neededGross != null) "fature" else "tire"
    // Com folgas do outro emprego pela frente: um valor para o dia comum e outro para a folga.
    if (offLeft > 0 && offGross != null) {
        val offAmount = "~${Format.brlWhole(offGross.coerceAtLeast(0.0))}"
        val folgas = if (offLeft == 1) "1 folga" else "$offLeft folgas"
        return if (commonLeft > 0) {
            val comuns = if (commonLeft == 1) "1 dia comum" else "$commonLeft dias comuns"
            prefix + "$verb ${amountText(neededGross, neededProfit)} por dia comum e $offAmount por folga " +
                "(faltam $comuns e $folgas)."
        } else if (offLeft == 1) {
            prefix + "fature $offAmount de bruto na folga que falta."
        } else {
            prefix + "fature $offAmount de bruto por folga nas $folgas que faltam."
        }
    }
    val amount = amountText(neededGross, neededProfit)
    val days = when {
        onlyToday -> "$verb mais $amount hoje"
        daysLeft == 1 -> "$verb $amount no dia de trabalho que falta"
        else -> "$verb $amount por dia nos ~$daysLeft dias de trabalho que faltam"
    }
    return prefix + days + (grossPerDay?.let { " ($label: ${Format.brlWhole(it)})." } ?: ".")
}

/** "~R$ 390 de bruto" (ou de lucro, sem o bruto). */
private fun amountText(neededGross: Double?, neededProfit: Double?): String = when {
    neededGross != null -> "~${Format.brlWhole(neededGross.coerceAtLeast(0.0))} de bruto"
    else -> "~${Format.brlWhole((neededProfit ?: 0.0).coerceAtLeast(0.0))} de lucro"
}

/** "hoje" / "amanhã" / "em 27/12 (dom)". */
private fun whenText(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "hoje"
    today.plusDays(1) -> "amanhã"
    else -> "em ${shortDate(date)}"
}

/** "22/11 (dom)". */
private fun shortDate(date: LocalDate): String =
    "%02d/%02d (%s)".format(date.dayOfMonth, date.monthValue, Format.WEEKDAYS[date.dayOfWeek.value - 1].lowercase())

/**
 * Resumo de um período: bruto, custos e líquido sempre à vista, cada um com "?" que explica a conta
 * ([MoneyHelp]). No modo **simples** (padrão, tarefa 19) fica só isso e a meta; no **detalhado**, também
 * corridas e tempo, o botão Bruto/Líquido (R$/km e R$/h bruto ou líquido e de onde vêm os custos), a
 * previsão e o rodapé.
 */
@Composable
private fun PeriodCard(
    detailed: Boolean,
    title: String,
    subtitle: String?,
    totals: PeriodTotals,
    goal: GoalProgress?,
    goalHint: Boolean,
    forecast: String? = null,
    noGoalText: String = "Sem meta definida (toque na bandeira).",
    titleActions: @Composable RowScope.() -> Unit = {},
    footer: @Composable () -> Unit = {},
    /** Dia: mostra o lucro acima da meta que abateu o custo fixo do mês (`GoalAdvance`). */
    goalExtraLine: Boolean = false,
) {
    var net by rememberSaveable { mutableStateOf(false) }
    var help by remember { mutableStateOf<MoneyHelp?>(null) }
    val t = totals
    // Meta batida: o lucro das corridas seguintes já está no custo fixo (abate o do mês).
    val netValue = t.net
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                titleActions()
                Spacer(Modifier.weight(1f))
                if (detailed) NetToggle(net, onToggle = { net = !net })
            }
            if (detailed) subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            // Bruto, custos e líquido sempre à vista, com "?" explicando cada um.
            Row(Modifier.fillMaxWidth()) {
                LabeledValue("Ganho bruto", Format.brl(t.gross), Modifier.weight(1f), onHelp = { help = MoneyHelp.GROSS })
                LabeledValue("Custos", Format.brl(t.cost), Modifier.weight(1f), color = RedSignal, onHelp = { help = MoneyHelp.COST })
                LabeledValue(
                    "Líquido",
                    Format.brl(netValue),
                    Modifier.weight(1f),
                    color = if (netValue < 0) RedSignal else GreenSignal,
                    onHelp = { help = MoneyHelp.NET },
                )
            }
            if (detailed) PeriodDetails(t, net, goalExtraLine)
            if (goal != null) {
                LinearProgressIndicator(progress = { goal.fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
                Text(
                    if (goal.reached) {
                        "Meta de lucro de ${Format.brl(goal.goal)} batida! (${goal.percent}%)"
                    } else {
                        "Meta de lucro ${Format.brl(goal.goal)} · ${goal.percent}% · faltam ${Format.brl(goal.remaining)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (detailed) forecast?.let { IconText(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold) }
            } else if (goalHint) {
                Text(noGoalText, style = MaterialTheme.typography.bodySmall)
            }
            if (detailed) footer()
        }
    }
    help?.let { h ->
        AlertDialog(
            onDismissRequest = { help = null },
            confirmButton = { TextButton(onClick = { help = null }) { Text("Entendi") } },
            title = { Text("${h.title} · $title") },
            text = { Text(h.explain(t)) },
        )
    }
}

/** Linhas do modo detalhado embaixo de bruto/custos/líquido. */
@Composable
private fun PeriodDetails(t: PeriodTotals, net: Boolean, goalExtraLine: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            LabeledValue("Corridas", t.rides.toString(), Modifier.weight(1f))
            LabeledValue("Tempo", ShiftMath.duration(t.hours), Modifier.weight(1f))
            Spacer(Modifier.weight(1f))
        }
        if (t.km > 0) {
            Text(
                if (net) {
                    "${Format.km(t.km)} · ${Format.perKm(t.netPerKm)} · ${Format.perHour(t.netPerHour)} líquidos"
                } else {
                    "${Format.km(t.km)} · ${Format.perKm(t.perKm)} · ${Format.perHour(t.perHour)}"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (net) {
            Text(
                "Custos: desgaste ${Format.brl(t.kmCost)} (${Format.km(t.km)} × ${Format.perKm(t.kmCostPerKm)})" +
                    fixedCostText(t) + " + gastos lançados ${Format.brl(t.expenses)}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (t.manualIncome > 0) {
            Text(
                "Bruto = corridas ${Format.brl(t.ridesGross)} + ganhos lançados ${Format.brl(t.manualIncome)}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (t.pendingRides > 0) {
            IconText(
                "🚕 ${t.pendingRides} em andamento · soma no ganho ao finalizar",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (goalExtraLine && t.goalExtra >= 0.005) {
            IconText(
                "🛡️ Metas do dia e da semana batidas: ${Format.brl(t.goalExtra)} do lucro acima delas adiantados para o " +
                    "custo fixo do mês (o custo fixo dos próximos dias cai)",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Simples (padrão) ou detalhado; a escolha fica salva (tarefa 19). */
@Composable
private fun ModeChips(detailed: Boolean, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = !detailed, onClick = { onChange(false) }, label = { Text("Simples") })
        FilterChip(selected = detailed, onClick = { onChange(true) }, label = { Text("Detalhado") })
        Text(
            if (detailed) "Tudo: corridas, tempo, R$/km, previsões e custos por item"
            else "Toque no ? para ver de onde vem cada número",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Modo do Financeiro: simples por padrão (tarefa 19, 08/12/2026); só o motorista troca. */
private object FinanceMode {
    private const val PREFS = "mapp_finance_ui"
    private const val KEY_DETAILED = "detailed"

    fun detailed(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DETAILED, false)

    fun setDetailed(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DETAILED, on).apply()
    }
}

/** O "?" de cada número do Financeiro: de onde ele vem, com os valores do período. */
private enum class MoneyHelp(val title: String) {
    GROSS("Ganho bruto") {
        override fun explain(t: PeriodTotals): String = buildString {
            append("Tudo o que entrou no período, antes de tirar qualquer custo.\n\n")
            append("Corridas finalizadas: ${Format.brl(t.ridesGross)} (${t.rides})")
            if (t.manualIncome > 0) append("\nGanhos lançados (inclui o ganho extra da Uber): ${Format.brl(t.manualIncome)}")
            if (t.pendingRides > 0) append("\n\n${t.pendingRides} em andamento: entram quando terminarem.")
        }
    },
    COST("Custos") {
        override fun explain(t: PeriodTotals): String = buildString {
            append("O que o carro e os gastos custaram no período.\n\n")
            append("Desgaste do carro: ${Format.brl(t.kmCost)}")
            if (t.km > 0) append(" (${Format.km(t.km)} × ${Format.perKm(t.kmCostPerKm)})")
            if (t.fixedCost >= 0.005) {
                append("\nCusto fixo (seguro, financiamento…): ${Format.brl(t.fixedCost)}")
                if (t.goalExtra >= 0.005) append(", com ${Format.brl(t.goalExtra)} adiantados depois das metas batidas")
            }
            append("\nGastos lançados: ${Format.brl(t.expenses)}")
            append("\n\nO desgaste por km e o custo fixo vêm de Financeiro → Custos fixos.")
        }
    },
    NET("Líquido") {
        override fun explain(t: PeriodTotals): String =
            "O que sobra de verdade: ganho bruto ${Format.brl(t.gross)} − custos ${Format.brl(t.cost)} = " +
                "${Format.brl(t.net)}.\n\nAs metas do dia, da semana e do mês são de lucro líquido."
    };

    abstract fun explain(t: PeriodTotals): String
}

/** Calendário para escolher o dia da seção "Hoje" (até hoje). */
@Composable
private fun DayPickerDialog(selected: LocalDate, today: LocalDate, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    // O DatePicker trabalha com meia-noite UTC de cada data.
    val todayUtc = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selected.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= todayUtc
            override fun isSelectableYear(year: Int): Boolean = year <= today.year
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(LocalDate.ofEpochDay(Math.floorDiv(it, 86_400_000L))) }
                onDismiss()
            }) { Text("Ver dia") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    ) {
        DatePicker(state = state)
    }
}

@Composable
private fun LabeledValue(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    /** Com ele, um "?" ao lado do nome explica o número (o toque vale no nome e no valor). */
    onHelp: (() -> Unit)? = null,
) {
    Column(if (onHelp != null) modifier.clickable(onClick = onHelp) else modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            if (onHelp != null) {
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(16.dp).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("?", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun EntryRow(entry: FinanceEntry, onClick: () -> Unit, onDelete: () -> Unit) {
    val income = entry.kind == EntryKind.INCOME
    val details = buildList {
        add(Format.dayTime(entry.atMillis))
        entry.km?.let { add(Format.km(it)) }
    }.joinToString(" · ")
    val note = entry.note?.takeIf { it.isNotBlank() }
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = {
            Text(
                when {
                    // Lançado sozinho pela diferença para o "Hoje" da Uber (core/earnings/UberExtra).
                    UberExtra.isExtra(entry) -> "Ganho extra · ${entry.platform?.label.orEmpty()} (automático)"
                    income -> "Ganho · ${entry.category}"
                    else -> "Gasto · ${entry.category}"
                },
            )
        },
        supportingContent = {
            Column {
                Text(details)
                // Nota com vários produtos: até 6 linhas aqui; o lançamento aberto mostra tudo.
                note?.let { Text(it, maxLines = 6, overflow = TextOverflow.Ellipsis) }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (income) "+" else "−") + Format.brl(entry.amount),
                    color = if (income) GreenSignal else RedSignal,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Excluir") }
            }
        },
    )
}

@Composable
private fun EntryDialog(initial: FinanceEntry?, onDismiss: () -> Unit, onSave: (FinanceEntry) -> Unit) {
    // Saveable: o app da câmera pode fazer o Android recriar a tela (girar o celular) com o diálogo aberto.
    var kind by rememberSaveable { mutableStateOf(initial?.kind ?: EntryKind.INCOME) }
    var platform by rememberSaveable { mutableStateOf(if (initial == null) Platform.UBER else initial.platform) }
    var incomeCategory by rememberSaveable {
        mutableStateOf(initial?.takeIf { it.kind == EntryKind.INCOME }?.category ?: Platform.UBER.label)
    }
    var expenseCategory by rememberSaveable {
        mutableStateOf(initial?.takeIf { it.kind == EntryKind.EXPENSE }?.category ?: EXPENSE_CATEGORIES.first())
    }
    var amount by rememberSaveable { mutableStateOf(Format.input(initial?.amount)) }
    var km by rememberSaveable { mutableStateOf(Format.input(initial?.km)) }
    var note by rememberSaveable { mutableStateOf(initial?.note.orEmpty()) }

    // Foto da nota (só gasto): lida no aparelho, preenche valor, observação, categoria e a data da nota.
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Texto do que está lendo (null = parado): "Lendo a nota…", "Consultando a nota na SEFAZ…".
    var reading by remember { mutableStateOf<String?>(null) }
    var sefazOn by remember { mutableStateOf(ReceiptScanner.sefazOn(ctx)) }
    var scanMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var scanOk by rememberSaveable { mutableStateOf(true) }
    var receiptAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var useReceiptDate by rememberSaveable { mutableStateOf(true) }
    var photoUri by rememberSaveable { mutableStateOf<String?>(null) }

    fun scan(uri: Uri, fromCamera: Boolean) {
        reading = "Lendo a nota…"
        scanMessage = null
        scope.launch {
            val result = ReceiptScanner.read(ctx, uri, sefazOn) { stage -> reading = stage }
            if (fromCamera) ReceiptScanner.clear(ctx)
            reading = null
            when (result) {
                is ReceiptScanner.Result.Failed -> {
                    scanOk = false
                    scanMessage = "⚠️ ${result.reason}. Tente de novo ou digite o valor."
                }
                is ReceiptScanner.Result.Ok -> {
                    val r = result.receipt
                    kind = EntryKind.EXPENSE
                    r.total?.let { amount = Format.input(it) }
                    r.description?.let { note = it }
                    r.category?.let { c -> if (c.label in EXPENSE_CATEGORIES) expenseCategory = c.label }
                    receiptAt = ReceiptReader.whenOf(r, System.currentTimeMillis(), ZoneId.systemDefault())
                    useReceiptDate = true
                    scanOk = r.total != null && r.totalSource != TotalSource.LARGEST &&
                        (r.items.isEmpty() || r.itemsSum == null || r.itemsMatch)
                    scanMessage = receiptMessage(r, result.lookup, sefazOn)
                }
            }
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val uri = photoUri?.let(Uri::parse)
        photoUri = null
        if (taken && uri != null) scan(uri, fromCamera = true) else ReceiptScanner.clear(ctx)
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scan(uri, fromCamera = false)
    }

    val amountValue = Format.parse(amount)
    val valid = amountValue != null && amountValue > 0 && (kind == EntryKind.EXPENSE || isBlankOrNumber(km))

    AlertDialog(
        onDismissRequest = { if (reading == null) onDismiss() },
        title = { Text(if (initial == null) "Novo lançamento" else "Editar lançamento") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = kind == EntryKind.INCOME, onClick = { kind = EntryKind.INCOME }, label = { Text("Ganho") })
                    FilterChip(selected = kind == EntryKind.EXPENSE, onClick = { kind = EntryKind.EXPENSE }, label = { Text("Gasto") })
                }
                if (kind == EntryKind.INCOME) {
                    Text("Plataforma", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Platform.entries.forEach { p ->
                            FilterChip(
                                selected = platform == p,
                                onClick = { platform = p; incomeCategory = p.label },
                                label = { Text(p.label) },
                            )
                        }
                        FilterChip(
                            selected = platform == null,
                            onClick = { platform = null; incomeCategory = OTHER_PLATFORM },
                            label = { Text(OTHER_PLATFORM) },
                        )
                    }
                } else {
                    ReceiptButtons(
                        reading = reading,
                        onCamera = {
                            val uri = ReceiptScanner.newPhotoUri(ctx)
                            photoUri = uri.toString()
                            try {
                                camera.launch(uri)
                            } catch (e: ActivityNotFoundException) {
                                photoUri = null
                                scanOk = false
                                scanMessage = "⚠️ Nenhum app de câmera encontrado. Use a Galeria ou digite o valor."
                            }
                        },
                        onGallery = {
                            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                    // QR Code da nota → itens e valores exatos da SEFAZ (vai só o link do QR, com internet).
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Buscar os itens na SEFAZ pelo QR Code da nota",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Switch(
                            checked = sefazOn,
                            onCheckedChange = { sefazOn = it; ReceiptScanner.setSefazOn(ctx, it) },
                            enabled = reading == null,
                        )
                    }
                    scanMessage?.let {
                        IconText(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (scanOk) MappColors.Teal else MappColors.Loss,
                        )
                    }
                    Text("Categoria", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EXPENSE_CATEGORIES.forEach { c ->
                            FilterChip(selected = expenseCategory == c, onClick = { expenseCategory = c }, label = { Text(c) })
                        }
                    }
                }
                MoneyField("Valor", amount, { amount = it })
                if (kind == EntryKind.INCOME) {
                    NumberField("Km rodados (opcional)", km, { km = it }, suffix = "km")
                }
                // Várias linhas: a foto da nota põe um produto por linha com o preço pago.
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Observação (opcional)") },
                    maxLines = 10,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                val at = receiptAt
                if (kind == EntryKind.EXPENSE && at != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Lançar na data da nota (${Format.dayTime(at)})",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Switch(checked = useReceiptDate, onCheckedChange = { useReceiptDate = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && reading == null,
                onClick = {
                    val income = kind == EntryKind.INCOME
                    val noteAt = receiptAt?.takeIf { !income && useReceiptDate }
                    onSave(
                        FinanceEntry(
                            id = initial?.id ?: 0,
                            kind = kind,
                            category = if (income) incomeCategory else expenseCategory,
                            amount = amountValue ?: 0.0,
                            platform = if (income) platform else null,
                            km = if (income) Format.parse(km)?.takeIf { it > 0 } else null,
                            note = note.trim().ifEmpty { null },
                            atMillis = noteAt ?: initial?.atMillis ?: System.currentTimeMillis(),
                        )
                    )
                },
            ) { Text("Salvar") }
        },
        dismissButton = { TextButton(enabled = reading == null, onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** 📷 Foto da nota e Galeria; lendo, mostra o que está fazendo no lugar. */
@Composable
private fun ReceiptButtons(reading: String?, onCamera: () -> Unit, onGallery: () -> Unit) {
    if (reading != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(reading, style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onCamera) {
            Icon(Icons.Outlined.PhotoCamera, contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Foto da nota")
        }
        TextButton(onClick = onGallery) {
            Icon(Icons.Outlined.Image, contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Galeria")
        }
    }
}

/** O que a foto (e a SEFAZ, pelo QR Code) deu, para conferir antes de salvar. */
private fun receiptMessage(r: Receipt, lookup: ReceiptScanner.Lookup, sefazOn: Boolean): String {
    val head = when (lookup) {
        is ReceiptScanner.Lookup.Failed -> "QR Code lido, mas ${lookup.reason}. " +
            if (r.totalSource == TotalSource.QR_CODE) "O total veio do QR Code e os itens, da foto." else "Usei a foto."
        is ReceiptScanner.Lookup.Off ->
            if (r.totalSource == TotalSource.QR_CODE) "Total do QR Code da nota (consulta na SEFAZ desligada)." else null
        else -> null
    }
    val body = receiptBody(r)
    val tip = "Dica: com o QR Code da nota na foto, o MApp busca os itens exatos na SEFAZ."
        .takeIf { lookup is ReceiptScanner.Lookup.NoQr && sefazOn && r.totalSource != null && !r.itemsMatch }
    return listOfNotNull(head, body, tip).joinToString("\n")
}

private fun receiptBody(r: Receipt): String {
    val total = r.total
    val n = r.items.size
    val items = if (n == 1) "1 item" else "$n itens"
    val sum = r.itemsSum
    return when {
        r.totalSource == TotalSource.SEFAZ && total != null ->
            "✓ Nota conferida na SEFAZ: ${Format.brl(total)} · $items com os valores exatos" +
                (if (r.spreadDiscount > 0) " (desconto de ${Format.brl(r.spreadDiscount)} dividido entre eles)" else "") +
                ". Confira antes de salvar."
        !r.hasText -> "⚠️ Não achei texto na foto. Fotografe a nota inteira, reta e com luz, ou digite o valor."
        total == null -> "⚠️ Li a nota, mas não achei o valor. Digite o valor" +
            (if (r.description != null) " (a observação já foi preenchida)." else ".")
        r.totalSource == TotalSource.LARGEST ->
            "⚠️ Não achei a linha do total: usei o maior valor da nota (${Format.brl(total)}). Confira antes de salvar."
        n == 0 -> "✓ Nota lida: ${Format.brl(total)}. Confira antes de salvar."
        sum == null -> "✓ Nota lida: ${Format.brl(total)} · $items, mas alguns sem preço. Confira a observação."
        !r.itemsMatch -> "⚠️ Nota lida: ${Format.brl(total)}, mas a soma dos $items deu ${Format.brl(sum)}. " +
            "Algum preço foi lido errado: confira a observação com a nota."
        r.spreadDiscount > 0 -> "✓ Nota lida: ${Format.brl(total)} · $items. O desconto de " +
            "${Format.brl(r.spreadDiscount)} na nota inteira foi dividido entre eles. Confira antes de salvar."
        else -> "✓ Nota lida: ${Format.brl(total)} · $items, a soma confere com o total. Confira antes de salvar."
    }
}

/**
 * 🚩 Metas → **Sua rotina** (pedido do dono, 06/12/2026): só Uber ou Uber + outro emprego. Com outro
 * emprego, o calendário de folgas (toque no dia para marcar/desmarcar; salva na hora) — a escala dele muda
 * de grupo todo mês, então cada folga é marcada à mão. O MApp separa o dia comum do dia de folga e mostra o
 * que aprendeu de cada um.
 */
@Composable
private fun RoutineSection(routine: Routine, profile: RoutineProfile, today: LocalDate, onRoutine: (Routine) -> Unit) {
    SectionTitle("Sua rotina")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = !routine.otherJob,
            onClick = { onRoutine(routine.copy(otherJob = false)) },
            label = { Text("Só Uber") },
        )
        FilterChip(
            selected = routine.otherJob,
            onClick = { onRoutine(routine.copy(otherJob = true)) },
            label = { Text("Uber + outro emprego") },
        )
    }
    if (!routine.otherJob) return
    Text(
        "Toque nos dias de folga do outro emprego (passados e os que você já sabe). Folga em que você roda vira " +
            "\"dia de folga\", com média própria; folga sem rodar é descanso e não conta. Salva na hora.",
        style = MaterialTheme.typography.bodySmall,
    )
    OffDaysCalendar(routine, today) { d -> onRoutine(routine.toggle(d)) }
    val common = profile.common
    val off = profile.off
    Text(
        listOfNotNull(
            common?.let { "Dia comum: ~${hoursText(it.hours)} · ${Format.brlWhole(it.gross)} de bruto" },
            off?.let { "Folga: ~${hoursText(it.hours)} · ${Format.brlWhole(it.gross)} de bruto" }
                ?: "Folga: marque as folgas passadas para o MApp aprender quanto você faz nelas",
            if (off != null && profile.offWorkRate < 1.0) {
                "Roda em ${(profile.offWorkRate * 100).toInt()}% das folgas"
            } else {
                null
            },
        ).joinToString("\n"),
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.SemiBold,
        color = MappColors.Teal,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Perguntar \"Hoje foi folga?\" quando eu rodar bem mais que o normal",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
        )
        Switch(checked = routine.askOffDay, onCheckedChange = { onRoutine(routine.copy(askOffDay = it)) })
    }
}

/** "6 h" / "10,5 h". */
private fun hoursText(h: Double): String =
    if (h >= 9.95 || h % 1.0 < 0.05) "${Math.round(h)} h" else "%.1f h".format(h).replace('.', ',')

/** Calendário do mês para marcar as folgas: toque = marca/desmarca; ‹ › troca o mês. */
@Composable
private fun OffDaysCalendar(routine: Routine, today: LocalDate, onToggle: (LocalDate) -> Unit) {
    var shown by remember { mutableStateOf(YearMonth.from(today)) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { shown = shown.minusMonths(1) }) { Text("‹") }
            Text(
                shown.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.forLanguageTag("pt-BR"))
                    .replaceFirstChar { it.uppercase() } + " ${shown.year}",
                Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(onClick = { shown = shown.plusMonths(1) }) { Text("›") }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("S", "T", "Q", "Q", "S", "S", "D").forEach {
                Text(
                    it,
                    Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = MappColors.TextDim,
                )
            }
        }
        val first = shown.atDay(1)
        val cells: List<LocalDate?> = List(first.dayOfWeek.value - 1) { null } +
            (1..shown.lengthOfMonth()).map { shown.atDay(it) }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { d ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(36.dp)
                            .padding(2.dp)
                            .then(
                                if (d == null) Modifier else Modifier
                                    .background(
                                        if (d in routine.offDays) MappColors.Teal else Color.Transparent,
                                        androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                                    )
                                    .clickable { onToggle(d) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (d != null) {
                            Text(
                                d.dayOfMonth.toString(),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (d == today) FontWeight.Bold else FontWeight.Normal,
                                color = when {
                                    d in routine.offDays -> MappColors.Navy
                                    d == today -> MappColors.Teal
                                    else -> MappColors.Text
                                },
                            )
                        }
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * Embaixo da meta mensal no 🚩 Metas (pedido do dono, 06/12/2026): o dia normal dele (média dos últimos 30
 * dias sem os dias fora da curva) e se a meta digitada cabe nele, para não pôr uma meta inviável.
 */
private const val OUTLIER_HELP = "outlierHelp"

/**
 * Botão (?) dos dias fora da curva: toque abre um balão com cada dia (data e bruto) e se ficou acima do
 * normal — talvez folga do outro emprego não marcada — ou abaixo (dia curto). Toque fora fecha.
 * Dia acima com outro emprego tem o link **Marcar no calendário** (pedido do dono, 14/12/2026): marca a
 * folga na hora ([onToggleOff]), sem abrir o calendário; marcado, vira "✓ Folga marcada (desfazer)".
 */
@Composable
private fun OutlierHelp(
    typical: TypicalDay,
    otherJob: Boolean,
    markedOff: Set<LocalDate> = emptySet(),
    onToggleOff: ((LocalDate) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    // Lista tirada na hora de abrir: marcada como folga, o dia sai da média dos dias comuns, mas continua
    // no balão com o "✓ Folga marcada" até fechar.
    val shown = remember(open) { typical.outlierDays.sortedBy { it.date }.map { it to typical.isHigh(it) } }
    val linkStyle = TextLinkStyles(
        SpanStyle(color = MappColors.DeepTeal, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline),
    )
    Box(
        Modifier
            .size(18.dp)
            .clip(CircleShape)
            .border(1.dp, MappColors.Teal, CircleShape)
            .clickable { open = !open },
        contentAlignment = Alignment.Center,
    ) {
        Text("?", fontSize = 11.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, color = MappColors.Teal)
        if (open) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, 64),
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shadowElevation = 8.dp,
                    modifier = Modifier.widthIn(max = 300.dp).clickable { open = false },
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Dias fora da curva", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Ficam fora da média: bruto abaixo de ${Format.brlWhole(typical.low)} ou acima de " +
                                "${Format.brlWhole(typical.high)} (metade e 1,5× do seu dia típico).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        shown.forEach { (d, high) ->
                            Text(
                                buildAnnotatedString {
                                    append(
                                        "• ${shortDate(d.date)}: ${Format.brlWhole(d.gross)}" +
                                            (if (d.hours > 0) " em ${hoursText(d.hours)}" else "") + " — ",
                                    )
                                    when {
                                        high && otherJob && onToggleOff != null -> {
                                            append("bem acima: folga do outro emprego? ")
                                            val marked = d.date in markedOff
                                            withLink(
                                                LinkAnnotation.Clickable(
                                                    tag = "off-${d.date}",
                                                    styles = linkStyle,
                                                    linkInteractionListener = { onToggleOff(d.date) },
                                                ),
                                            ) {
                                                append(if (marked) "✓ Folga marcada (desfazer)" else "Marcar no calendário")
                                            }
                                        }
                                        high && otherJob -> append("bem acima: folga do outro emprego? Marque no calendário")
                                        high -> append("bem acima do normal")
                                        else -> append("bem abaixo: dia curto")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthGoalCheckText(
    goal: Double?,
    typical: TypicalDay?,
    workDays: Double,
    fixedTotal: Double,
    off: TypicalDay? = null,
    offDays: Double = 0.0,
    expensePerDay: Double = 0.0,
    monthLabel: String = "o mês",
    onUse: ((Double) -> Unit)? = null,
    markedOff: Set<LocalDate> = emptySet(),
    onToggleOff: ((LocalDate) -> Unit)? = null,
) {
    if (typical == null) {
        IconText(
            "Para conferir se a meta cabe no seu dia normal, o MApp precisa de pelo menos " +
                "${TypicalDays.MIN_DAYS} dias rodados nos últimos ${TypicalDays.WINDOW_DAYS}.",
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    val days = Math.round(workDays).toInt()
    val outliers = when (typical.outliers) {
        0 -> ""
        1 -> "; 1 dia fora da curva não entra"
        else -> "; ${typical.outliers} dias fora da curva não entram"
    }
    val withOff = off != null && offDays > 0
    val c0 = TypicalDays.check(0.0, typical, workDays, fixedTotal, off, offDays, expensePerDay)
    val possible = c0.possible
    // Meta que cabe no histórico, em dezenas redondas para baixo (243 → 240).
    val realistic = Math.floor(possible / 10.0) * 10.0
    val dayName = if (withOff) "dia comum" else "dia normal"
    val offText = if (withOff && off != null) {
        "; folga: ${Format.brlWhole(off.gross)} de bruto (média de ${off.days} folgas)"
    } else {
        ""
    }
    val daysText = if (withOff) "~$days dias comuns e ~${Math.round(offDays)} folgas" else "~$days dias"
    // Mês típico, do zero (pedido do dono, 07/12/2026): o card Mês prevê o mês atual somando o que já entrou,
    // por isso pode mostrar mais (ou menos) que aqui.
    val pays = listOfNotNull(
        fixedTotal.takeIf { it > 0 }?.let { "${Format.brlWhole(it)} de custo fixo" },
        c0.expenses.takeIf { it >= 0.5 }?.let {
            "~${Format.brlWhole(it)} de gastos lançados (~${Format.brlWhole(expensePerDay)} por dia rodado)"
        },
    )
    val rest = ")$offText. Num mês típico, começando do zero, rodando $daysText" +
        (if (pays.isEmpty()) "" else ", pagando " + pays.joinToString(" e ")) +
        ", sobra ~${Format.brlWhole(possible.coerceAtLeast(0.0))} de lucro. " +
        "(A previsão do card Mês soma o que você já fez em $monthLabel.)"
    // (?) logo depois de "fora da curva não entram": toque mostra quais dias foram e por quê.
    val help = typical.outlierDays.isNotEmpty()
    // Ícone no lugar do emoji (tarefa 18); texto com o (?) por dentro, por isso não usa o IconText.
    Row(verticalAlignment = Alignment.Top) {
    Icon(Icons.Outlined.BarChart, contentDescription = null, modifier = Modifier.padding(top = 1.dp).size(16.dp))
    Spacer(Modifier.width(6.dp))
    Text(
        buildAnnotatedString {
            append(
                "Seu $dayName: ${Format.brlWhole(typical.gross)} de bruto, ${Format.brlWhole(typical.margin)} depois do " +
                    "desgaste (média de ${typical.days} dias$outliers",
            )
            if (help) {
                append(" ")
                appendInlineContent(OUTLIER_HELP, "(?)")
            }
            append(rest)
        },
        style = MaterialTheme.typography.bodySmall,
        inlineContent = if (help) {
            mapOf(
                OUTLIER_HELP to InlineTextContent(Placeholder(18.sp, 18.sp, PlaceholderVerticalAlign.TextCenter)) {
                    OutlierHelp(typical, withOff || onToggleOff != null, markedOff, onToggleOff)
                },
            )
        } else {
            emptyMap()
        },
    )
    }
    // Meta que dá para bater num mês típico: sempre à vista, também com o campo vazio, com o botão que
    // preenche o campo (pedido do dono, 07/12/2026).
    val suggestion = if (realistic > 0) {
        "💡 Meta que dá para bater num mês típico: até ${Format.brlWhole(realistic)} por mês."
    } else {
        "💡 Num mês típico só dá para cobrir as contas: nenhuma meta de lucro cabe." +
            (if (c0.neededGross.isFinite()) {
                " Só para pagar as contas precisa de ~${Format.brlWhole(c0.neededGross)} de bruto por $dayName."
            } else {
                ""
            })
    }
    if (goal != null) {
        val c = TypicalDays.check(goal, typical, workDays, fixedTotal, off, offDays, expensePerDay)
        val need = "~${Format.brlWhole(c.neededGross)} de bruto por $dayName" +
            (c.neededGrossOff?.let { " e ~${Format.brlWhole(it)} por folga" } ?: "")
        val normal = "seu normal: ${Format.brlWhole(typical.gross)}" + (if (withOff && off != null) " e ${Format.brlWhole(off.gross)}" else "")
        IconText(
            if (c.fits) {
                "✅ A meta de ${Format.brlWhole(goal)} cabe num mês típico: pede $need ($normal)."
            } else {
                "⚠️ A meta de ${Format.brlWhole(goal)} passa de um mês típico: pede $need ($normal)."
            },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (c.fits) MappColors.Profit else MappColors.Loss,
        )
    }
    IconText(suggestion, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    // Botão some quando o campo já está com a meta sugerida.
    if (realistic > 0 && onUse != null && (goal == null || Math.abs(goal - realistic) >= 0.005)) {
        TextButton(onClick = { onUse(realistic) }) { IconText("Usar ${Format.brlWhole(realistic)} como meta mensal") }
    }
}

@Composable
private fun GoalsDialog(
    goals: Goals,
    month: YearMonth,
    monthLabel: String,
    typical: TypicalDay?,
    workDays: Double,
    fixedTotal: Double,
    expensePerDay: Double,
    routine: Routine,
    profile: RoutineProfile,
    offDays: Double,
    factor: (LocalDate) -> Double,
    chance: (LocalDate) -> Double,
    today: LocalDate,
    onRoutine: (Routine) -> Unit,
    onDismiss: () -> Unit,
    onSave: (Goals) -> Unit,
) {
    var monthly by remember { mutableStateOf(Format.input(goals.monthly)) }
    val valid = isBlankOrNumber(monthly)
    // Só a meta mensal: o MApp divide sozinho pelos dias (folga do outro emprego pesa mais).
    val monthlyPreview = Goals(monthly = Format.parse(monthly)?.takeIf { it > 0 })
    val slices = remember(monthlyPreview, month, factor, chance) { GoalPlan.monthWeeks(monthlyPreview, month, factor, chance) }
    val unit = remember(monthlyPreview, month, factor, chance) { GoalPlan.unitGoal(monthlyPreview, month, factor, chance) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Metas de lucro") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "A meta é do lucro líquido: o que sobra depois de descontar o custo do carro " +
                        "(desgaste por km e custo fixo do dia, pagos primeiro — de Custos fixos) e os gastos lançados.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                MoneyField("Meta mensal", monthly, { monthly = it })
                MonthGoalCheckText(
                    Format.parse(monthly)?.takeIf { it > 0 }, typical, workDays, fixedTotal,
                    off = profile.off.takeIf { routine.otherJob }, offDays = offDays,
                    expensePerDay = expensePerDay, monthLabel = monthLabel,
                    onUse = { monthly = Format.input(it) },
                    markedOff = routine.offDays,
                    onToggleOff = if (routine.otherJob) { d -> onRoutine(routine.toggle(d)) } else null,
                )
                if (slices.isNotEmpty()) {
                    Text(
                        "Por semana em $monthLabel (seg a dom, como a Uber):",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    slices.forEach { w ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (w.from == w.to) shortDate(w.from) else "${shortDate(w.from)} a ${shortDate(w.to)}",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                Format.brl(w.amount),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MappColors.Teal,
                            )
                        }
                    }
                    Text(
                        "O MApp divide sozinho só pelos dias que você costuma rodar (pelas últimas 8 semanas)" +
                            (if (routine.otherJob) " e pelas folgas marcadas, pela chance de rodar nelas" else "") +
                            ". " +
                            (unit?.let { u ->
                                "Meta de cada dia rodado: ~${Format.brlWhole(u)}" +
                                    (if (routine.otherJob && profile.offFactor > 1.0) {
                                        " no dia comum e ~${Format.brlWhole(u * profile.offFactor)} na folga do outro emprego"
                                    } else {
                                        ""
                                    }) + ". "
                            } ?: "") +
                            "Semana que vira o mês soma a parte de cada mês. A meta de cada dia (seção Hoje " +
                            "e anel do ícone M) sai daqui do mesmo jeito.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                RoutineSection(routine, profile, today, onRoutine)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                // Salvar limpa as metas do dia antigas (geral e por dia da semana): tudo sai da mensal.
                onSave(Goals(monthly = Format.parse(monthly)?.takeIf { it > 0 }))
            }) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/**
 * " + custo fixo R$ 45,00 + R$ 30,00 do lucro acima das metas" — vazio sem custos fixos no período. O
 * custo fixo do dia é pago primeiro (`FixedPlan.fill`); o lucro acima das metas do dia e da semana que
 * abateu o custo fixo do mês vem à parte (`GoalAdvance`).
 */
internal fun fixedCostText(t: PeriodTotals): String {
    val byShare = t.fixedShare?.let { " + custo fixo ${Format.brl(t.fixedCost - t.goalExtra)}" } ?: ""
    val extra = if (t.goalExtra >= 0.005) " + ${Format.brl(t.goalExtra)} do lucro acima das metas (adiantados para os fixos do mês)" else ""
    return byShare + extra
}
