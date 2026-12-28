@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package br.com.mapp.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.MappApp
import br.com.mapp.core.calendar.MonthRevenue
import br.com.mapp.core.model.CostUnit
import br.com.mapp.core.model.ExtraKmCost
import br.com.mapp.core.model.FixedLedger
import br.com.mapp.core.model.FuelType
import br.com.mapp.core.model.KmBase
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.shift.BreakEven
import br.com.mapp.core.shift.CostSplit
import br.com.mapp.core.goal.GoalAdvance
import br.com.mapp.core.shift.FixedPlan
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.FixedToday
import br.com.mapp.core.shift.KmAverage
import br.com.mapp.core.shift.KmAverages
import br.com.mapp.overlay.GoalAdvanceStore
import br.com.mapp.overlay.ShiftTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToLong
import br.com.mapp.ui.GlassSurface
import br.com.mapp.ui.IconText

/** Linha em edição de um custo extra. [key] só identifica a linha na tela. */
private data class ExtraRow(val key: Int, val name: String, val value: String, val unit: CostUnit)

/**
 * Salvamento fora da tela: termina mesmo se o motorista voltar logo depois de digitar (o escopo da
 * tela seria cancelado ao sair).
 */
private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** Espera depois da última tecla antes de salvar sozinho. */
private const val AUTOSAVE_MS = 600L

/**
 * Aba Custos fixos da tela Financeiro: **desgaste** (combustível, manutenção, pneus... — conta a cada km)
 * e **custos fixos do mês** (seguro, financiamento... — pagos primeiro a cada dia, até a meta de custo
 * fixo do dia; no Card, uma % média do valor da oferta).
 */
@Composable
internal fun FixedCostsTab() {
    val repos = MappApp.repos
    val ctx = LocalContext.current.applicationContext
    val saved by remember { repos.vehicle.config() }
        .collectAsStateWithLifecycle<VehicleCostConfig?>(initialValue = null)
    // Valores de quando a tela abriu: o formulário não é recarregado a cada salvamento automático.
    val opened = remember(saved != null) { saved }

    val initial = opened
    val current = saved
    if (initial == null || current == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else {
        VehicleForm(
            initial = initial,
            saved = current,
            modifier = Modifier,
            onSave = { cfg ->
                saveScope.launch {
                    repos.vehicle.save(cfg)
                    // Refaz o rateio dos fixos; jornadas de hoje já encerradas passam a usar os custos novos.
                    FixedCostsSync.sync(ctx)
                }
            },
        )
    }
}

/**
 * Mantém em dia o que depende das jornadas em *Custos fixos*, fora da tela:
 * - base do mês automática (média de km e de faturamento) — só com os dias **antes** do dia de
 *   trabalho ([KmAverages.before]): a jornada de hoje entra na média a partir de amanhã, para a % dos
 *   fixos (e o lucro do dia) não mudar ao encerrar a jornada;
 * - **rateio dos custos fixos** ([FixedPlan]): fecha o mês que acabou (o último dia rodado completa o
 *   total) e as jornadas encerradas do dia guardam a fração do bruto do dia que pagou a meta de custo
 *   fixo do dia ([FixedToday.dayShare] — custos do dia pagos primeiro);
 * - **% do Card** ([MonthRevenue]): custos fixos do mês ÷ faturamento médio do mês, gravada em
 *   [VehicleCostConfig.ledger].
 * Chamado ao abrir o app, ao ligar o copiloto, quando uma corrida termina ou a jornada abre/encerra, e
 * ao salvar os custos.
 */
object FixedCostsSync {
    private val lock = Mutex()

    /** Jornada encerrada: o rateio é refeito (os km e o faturamento dela entram na média amanhã). */
    fun afterShiftEnded(ctx: android.content.Context) = refresh(ctx)

    fun refresh(ctx: android.content.Context) {
        val app = ctx.applicationContext
        saveScope.launch { sync(app) }
    }

    suspend fun sync(ctx: android.content.Context) {
        val app = ctx.applicationContext
        lock.withLock {
            runCatching { syncNow(app) }
        }
    }

    private suspend fun syncNow(app: android.content.Context) {
        val repos = MappApp.repos
        val zone = ZoneId.systemDefault()
        var cfg = repos.vehicle.config().first()
        val now = System.currentTimeMillis()
        val current = ShiftTracker.current(app).value
        val day = FixedPlan.workDate(current, now, zone)
        if (cfg.kmBase.auto) {
            // Média sem o dia de trabalho: a base (e a % dos fixos) fica a mesma o dia inteiro.
            val avg = KmAverages.before(ShiftTracker.history(app).value, day, zone)
            val base = KmAverages.applied(cfg.kmBase, avg)
            if (base != cfg.kmBase) {
                cfg = cfg.copy(kmBase = base)
                repos.vehicle.save(cfg)
            }
        }
        convertLegacyAdvance(app, cfg, current, now, zone, day)
        if (!cfg.hasFixed) {
            if (cfg.ledger != FixedLedger()) repos.vehicle.saveLedger(FixedLedger())
            ShiftTracker.applyCostToday(app, cfg.costPerKm, CostSplit.parts(cfg), 0.0, now, day)
            return
        }
        val since = cfg.ledger.since ?: FixedPlan.startDate(ShiftTracker.history(app).value, current, now, zone)
        // Fecha os meses que acabaram (normalmente só o anterior): a soma de cada um bate com o total.
        val month = YearMonth.from(day)
        var settled = cfg.ledger.settled
        var m = maxOf(YearMonth.from(since), settled?.plusMonths(1) ?: YearMonth.from(since))
        var guard = 0
        while (m < month && guard++ < 24) {
            val closing = m
            ShiftTracker.updateHistory(app) { FixedPlan.settle(it, cfg.fixedMonthTotal, closing, zone, since) }
            settled = closing
            m = m.plusMonths(1)
        }
        val plan = FixedPlan.today(
            cfg.fixedMonthTotal, cfg.kmBase, ShiftTracker.history(app).value, current, now, zone, since, cfg.costPerKm,
        )
        val revenue = MonthRevenue.of(HolidayAlerts.bookBefore(app, day).days.values, month, cfg.kmBase)
        val ledger = FixedLedger(share = revenue.share(cfg.fixedMonthTotal), since = since, settled = settled)
        if (ledger != cfg.ledger) repos.vehicle.saveLedger(ledger)
        // Jornadas encerradas do dia: a fração do bruto do dia que pagou o custo fixo do dia (pago primeiro).
        ShiftTracker.applyCostToday(app, cfg.costPerKm, CostSplit.parts(cfg), plan.dayShare, now, plan.day)
    }

    /**
     * Saldo da versão anterior da meta batida (lucro adiantado para os dias seguintes): as corridas
     * adiantadas no mês em aberto passam a **abater o custo fixo do mês** (`ShiftTrip.fixedExtra`), até o
     * que falta pagar; as de meses já fechados voltam a ser só lucro. Uma vez só: o saldo é apagado.
     */
    private fun convertLegacyAdvance(
        app: android.content.Context,
        cfg: VehicleCostConfig,
        current: Shift?,
        now: Long,
        zone: ZoneId,
        day: java.time.LocalDate,
    ) {
        val book = GoalAdvanceStore.book(app).value
        if (book.diversions.isEmpty()) return
        if (cfg.hasFixed) {
            val history = ShiftTracker.history(app).value
            val since = cfg.ledger.since ?: FixedPlan.startDate(history, current, now, zone)
            val plan = FixedPlan.today(cfg.fixedMonthTotal, cfg.kmBase, history, current, now, zone, since, cfg.costPerKm)
            val first = maxOf(YearMonth.from(day).atDay(1), since).toEpochDay()
            GoalAdvance.fromLegacy(book.diversions, first, day.toEpochDay(), plan.leftNow()).forEach { d ->
                val platform = Platform.entries.firstOrNull { it.name == d.platform } ?: return@forEach
                ShiftTracker.setFixedExtra(app, d.rideAt, platform, d.amount)
            }
        }
        GoalAdvanceStore.update(app) { it.copy(diversions = emptyList()) }
    }
}

@Composable
private fun VehicleForm(
    initial: VehicleCostConfig,
    saved: VehicleCostConfig,
    modifier: Modifier,
    onSave: (VehicleCostConfig) -> Unit,
) {
    val ctx = LocalContext.current.applicationContext
    var fuelType by remember(initial) { mutableStateOf(initial.fuelType) }
    var fuel by remember(initial) { mutableStateOf(Format.input(initial.fuelPricePerUnit)) }
    var kmPerLiter by remember(initial) { mutableStateOf(Format.input(initial.kmPerUnit)) }

    // Trocar o tipo preenche preço/consumo típicos; voltar ao tipo salvo restaura os valores salvos.
    fun selectType(type: FuelType) {
        if (type == fuelType) return
        fuelType = type
        val price = if (type == initial.fuelType) initial.fuelPricePerUnit else type.suggestedPrice
        val km = if (type == initial.fuelType) initial.kmPerUnit else type.suggestedKmPerUnit
        fuel = Format.input(price)
        kmPerLiter = Format.input(km)
    }
    var maintenance by remember(initial) { mutableStateOf(costText(initial.maintenance, initial.maintenanceUnit)) }
    var maintenanceUnit by remember(initial) { mutableStateOf(initial.maintenanceUnit) }
    var depreciation by remember(initial) { mutableStateOf(costText(initial.depreciation, initial.depreciationUnit)) }
    var depreciationUnit by remember(initial) { mutableStateOf(initial.depreciationUnit) }
    val extras = remember(initial) {
        mutableStateListOf<ExtraRow>().apply {
            initial.extraCosts.forEachIndexed { i, c -> add(ExtraRow(i, c.name, costText(c.amount, c.unit), c.unit)) }
        }
    }
    var nextKey by remember(initial) { mutableStateOf(initial.extraCosts.size) }
    // Diálogo do nome: null = fechado, NEW_WEAR/NEW_FIXED = custo novo, outro = key da linha a renomear.
    var naming by remember { mutableStateOf<Int?>(null) }
    naming?.let { target ->
        val index = extras.indexOfFirst { it.key == target }
        val isNew = target == NEW_WEAR || target == NEW_FIXED
        CostNameDialog(
            title = when (target) {
                NEW_WEAR -> "Novo custo por km"
                NEW_FIXED -> "Novo custo fixo"
                else -> "Renomear custo"
            },
            confirm = if (isNew) "Adicionar" else "Salvar",
            initial = extras.getOrNull(index)?.name.orEmpty(),
            placeholder = if (target == NEW_WEAR) "Ex.: pneus, troca de óleo" else "Ex.: seguro, IPVA, financiamento",
            onConfirm = { name ->
                if (isNew) {
                    // Novo custo já vem pelo total do mês (desgaste: dividido pelos km; fixo: pelo faturamento).
                    val unit = if (target == NEW_FIXED) CostUnit.FIXED_MONTH else CostUnit.PER_MONTH
                    extras.add(ExtraRow(nextKey++, name, "", unit))
                } else if (index >= 0) {
                    extras[index] = extras[index].copy(name = name)
                }
                naming = null
            },
            onDismiss = { naming = null },
        )
    }

    // Base dos custos do mês: média das jornadas encerradas (atualizada sozinha) ou digitada.
    var baseAuto by remember(initial) { mutableStateOf(initial.kmBase.auto) }
    var kmPerDay by remember(initial) { mutableStateOf(Format.input(initial.kmBase.kmPerDay)) }
    var daysPerMonth by remember(initial) { mutableStateOf(Format.input(initial.kmBase.daysPerMonth)) }
    var grossPerDay by remember(initial) { mutableStateOf(Format.input(initial.kmBase.grossPerDay)) }
    val history by remember { ShiftTracker.history(ctx) }.collectAsStateWithLifecycle()
    val openShift by remember { ShiftTracker.current(ctx) }.collectAsStateWithLifecycle()
    val book by remember { HolidayAlerts.book(ctx) }.collectAsStateWithLifecycle()
    val workDay = FixedPlan.workDate(openShift, System.currentTimeMillis(), ZoneId.systemDefault())
    // A mesma média que vai para a base: sem o dia de trabalho (ele entra amanhã).
    val average = remember(history, workDay) { KmAverages.before(history, workDay, ZoneId.systemDefault()) }
    // Faturamento por dia só importa com custo fixo (é por ele que o fixo vira % do valor das corridas).
    val hasFixedRows = extras.any { it.unit.isFixed }
    val needKm = !(baseAuto && average != null)
    val needDays = !(baseAuto && average?.daysPerMonth != null)
    val needGross = hasFixedRows && !(baseAuto && average?.grossPerDay != null)
    val typedKm = Format.parse(kmPerDay)?.takeIf { it > 0 }
    val typedDays = Format.parse(daysPerMonth)?.takeIf { it >= 1 && it <= 31 }
    val typedGross = Format.parse(grossPerDay)?.takeIf { it > 0 }
    val base: KmBase? = if ((needKm && typedKm == null) || (needDays && typedDays == null) ||
        (needGross && typedGross == null)
    ) {
        null
    } else {
        KmAverages.applied(
            KmBase(
                kmPerDay = typedKm ?: initial.kmBase.kmPerDay,
                daysPerMonth = typedDays ?: initial.kmBase.daysPerMonth,
                auto = baseAuto,
                grossPerDay = typedGross ?: initial.kmBase.grossPerDay,
            ),
            average,
        )
    }
    // Para as contas na tela enquanto a base está sendo corrigida.
    val shownBase = base ?: saved.kmBase
    // Faturamento médio do mês: a base da % de custos fixos do Card (a mesma conta do FixedCostsSync).
    val revenue = remember(book, workDay, shownBase) { MonthRevenue.of(book.days.values, YearMonth.from(workDay), shownBase) }

    /** Troca a unidade mantendo o custo: R$/km × km do mês = R$/mês (e o contrário). */
    fun convert(text: String, from: CostUnit, to: CostUnit): String {
        val v = Format.parse(text) ?: return text
        val fromKm = from == CostUnit.PER_KM
        val toKm = to == CostUnit.PER_KM
        if (fromKm == toKm || shownBase.monthKm <= 0) return text
        return if (toKm) {
            Format.inputPrecise(v / shownBase.monthKm)
        } else {
            Format.input((v * shownBase.monthKm * 100).roundToLong() / 100.0)
        }
    }

    // Linha toda vazia é ignorada; sem nome vira "Outro custo"; valor inválido bloqueia o Salvar.
    val extraCosts: List<ExtraKmCost>? = extras
        .filterNot { it.name.isBlank() && it.value.isBlank() }
        .map { row ->
            val v = Format.parse(row.value)?.takeIf { it >= 0 } ?: return@map null
            ExtraKmCost(row.name.trim().ifEmpty { CostSplit.EXTRA }, v, row.unit)
        }
        .let { list -> if (list.any { it == null }) null else list.filterNotNull() }

    val fuelV = Format.parse(fuel)
    val kmlV = Format.parse(kmPerLiter)
    val maintV = Format.parse(maintenance)
    val depV = Format.parse(depreciation)
    val config = if (fuelV != null && kmlV != null && kmlV > 0 && maintV != null && depV != null &&
        fuelV >= 0 && maintV >= 0 && depV >= 0 && extraCosts != null && base != null
    ) {
        VehicleCostConfig(
            fuelType = fuelType,
            fuelPricePerUnit = fuelV,
            kmPerUnit = kmlV,
            maintenance = maintV,
            depreciation = depV,
            extraCosts = extraCosts,
            maintenanceUnit = maintenanceUnit,
            depreciationUnit = depreciationUnit,
            kmBase = base,
            // O rateio não é editado aqui: sem ele a tela acharia que sempre há o que salvar.
            ledger = saved.ledger,
        )
    } else {
        null
    }
    // Rateio dos custos fixos com os valores da tela (o mesmo que o FixedCostsSync grava ao salvar).
    val fixedPlan: FixedToday? = config?.takeIf { it.hasFixed }?.let { c ->
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        FixedPlan.today(
            c.fixedMonthTotal, c.kmBase, history, openShift, now, zone,
            saved.ledger.since ?: FixedPlan.startDate(history, openShift, now, zone), c.costPerKm,
        )
    }

    // Salva sozinho a cada mudança válida: vale na hora para as ofertas, a jornada e os totais do dia.
    LaunchedEffect(config) {
        if (config == null || config == saved) return@LaunchedEffect
        delay(AUTOSAVE_MS)
        onSave(config)
    }
    // Saiu da tela antes do salvamento automático: salva assim mesmo.
    val unsaved by rememberUpdatedState(config?.takeIf { it != saved })
    DisposableEffect(Unit) { onDispose { unsaved?.let(onSave) } }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Custos por km (desgaste)", style = MaterialTheme.typography.labelLarge)
        Text(
            "Gastam com a rodagem: combustível, manutenção, pneus. Contam a cada km rodado, com ou sem passageiro.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Combustível", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FuelType.entries.forEach { t ->
                FilterChip(selected = fuelType == t, onClick = { selectType(t) }, label = { Text(t.label) })
            }
        }
        if (fuelType.isElectric) {
            MoneyField("Preço da energia (recarga)", fuel, { fuel = it }, suffix = fuelType.priceSuffix)
            NumberField("Consumo", kmPerLiter, { kmPerLiter = it }, suffix = fuelType.consumptionSuffix)
            Text(
                "Use o preço do kWh da sua recarga (conta de luz em casa ou eletroposto) e a eficiência do carro em km/kWh.",
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            MoneyField("Preço do ${fuelType.label.lowercase()}", fuel, { fuel = it }, suffix = fuelType.priceSuffix)
            NumberField("Consumo", kmPerLiter, { kmPerLiter = it }, suffix = fuelType.consumptionSuffix)
        }
        CostInput(
            "Manutenção", maintenance, { maintenance = it }, maintenanceUnit,
            { u -> maintenance = convert(maintenance, maintenanceUnit, u); maintenanceUnit = u }, shownBase,
        )
        CostInput(
            "Depreciação", depreciation, { depreciation = it }, depreciationUnit,
            { u -> depreciation = convert(depreciation, depreciationUnit, u); depreciationUnit = u }, shownBase,
        )
        // O nome fica no rótulo do campo, como Manutenção e Depreciação; ⋮ renomeia, muda o tipo ou remove.
        extras.forEachIndexed { i, row ->
            if (!row.unit.isFixed) {
                key(row.key) {
                    CostInput(
                        row.name.trim().ifEmpty { CostSplit.EXTRA }, row.value, { extras[i] = row.copy(value = it) }, row.unit,
                        { u -> extras[i] = row.copy(value = convert(row.value, row.unit, u), unit = u) }, shownBase,
                        trailingIcon = {
                            ExtraCostMenu(
                                fixed = false,
                                onRename = { naming = row.key },
                                // Passa a fixo pelo total do mês (R$/km × km do mês).
                                onMove = {
                                    extras[i] = row.copy(
                                        value = convert(row.value, row.unit, CostUnit.FIXED_MONTH),
                                        unit = CostUnit.FIXED_MONTH,
                                    )
                                },
                                onRemove = { extras.removeAt(i) },
                            )
                        },
                    )
                }
            }
        }
        OutlinedButton(onClick = { naming = NEW_WEAR }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text("Adicionar custo por km", Modifier.padding(start = 8.dp))
        }

        Text("Custos fixos do mês", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
        Text(
            "Seguro, financiamento, IPVA, aluguel do carro — não dependem de quanto você roda. Cada dia paga um " +
                "pouco do total do mês (o custo fixo de hoje). No lucro de cada oferta do Card entra uma % do valor " +
                "dela: o total do mês ÷ o seu faturamento médio nesse mês. O MApp calcula tudo sozinho.",
            style = MaterialTheme.typography.bodySmall,
        )
        extras.forEachIndexed { i, row ->
            if (row.unit.isFixed) {
                key(row.key) {
                    FixedCostInput(
                        row.name.trim().ifEmpty { CostSplit.EXTRA }, row.value, { extras[i] = row.copy(value = it) }, revenue,
                        trailingIcon = {
                            ExtraCostMenu(
                                fixed = true,
                                onRename = { naming = row.key },
                                onMove = { extras[i] = row.copy(unit = CostUnit.PER_MONTH) },
                                onRemove = { extras.removeAt(i) },
                            )
                        },
                    )
                }
            }
        }
        OutlinedButton(onClick = { naming = NEW_FIXED }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text("Adicionar custo fixo", Modifier.padding(start = 8.dp))
        }

        KmBaseCard(
            auto = baseAuto,
            onAuto = { auto ->
                if (!auto && baseAuto) {
                    // Passa a digitar a partir do que estava valendo.
                    kmPerDay = Format.input(shownBase.kmPerDay)
                    daysPerMonth = Format.input(shownBase.daysPerMonth)
                    grossPerDay = Format.input(shownBase.grossPerDay)
                }
                baseAuto = auto
            },
            kmPerDay = kmPerDay,
            onKmPerDay = { kmPerDay = it },
            daysPerMonth = daysPerMonth,
            onDaysPerMonth = { daysPerMonth = it },
            grossPerDay = grossPerDay,
            onGrossPerDay = { grossPerDay = it },
            average = average,
            base = base,
            needKm = needKm,
            needDays = needDays,
            needGross = needGross,
            showGross = hasFixedRows,
        )

        GlassSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Custo por km (desgaste)", style = MaterialTheme.typography.labelLarge)
                if (config == null) {
                    Text(
                        "Preencha todos os campos (consumo, km e faturamento por dia e dias no mês maiores que zero).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        Format.costPerKm(config.costPerKm),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "${if (fuelType.isElectric) "Energia" else fuelType.label} ${Format.costPerKm(config.energyCostPerKm)} + " +
                            "manutenção ${Format.costPerKm(config.maintenancePerKm)} + " +
                            "depreciação ${Format.costPerKm(config.depreciationPerKm)}" +
                            config.extraCosts.filterNot { it.unit.isFixed }
                                .joinToString("") { " + ${it.name} ${Format.costPerKm(config.perKmOf(it))}" },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (config.usesMonthly) {
                        val monthTotal = listOf(
                            config.maintenance to config.maintenanceUnit,
                            config.depreciation to config.depreciationUnit,
                        ).plus(config.extraCosts.map { it.amount to it.unit })
                            .filter { it.second == CostUnit.PER_MONTH }
                            .sumOf { it.first }
                        Text(
                            "Desgaste do mês: ${Format.brl(monthTotal)} ÷ ${Format.kmWhole(config.kmBase.monthKm)} = " +
                                Format.costPerKm(config.kmBase.perKm(monthTotal, CostUnit.PER_MONTH)) + ".",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (config.hasFixed) {
                        Text(
                            "Custo fixo de hoje",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Text(
                            fixedPlan?.dayGoal?.let { Format.brl(it) } ?: "Mês pago ✓",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            fixedPlan?.let { fixedPlanText(it, config.fixedMonthTotal) }
                                ?: "Custos fixos: ${Format.brl(config.fixedMonthTotal)} por mês, pagos primeiro a cada dia.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            cardShareText(config.fixedMonthTotal, revenue),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    val wear = config.costPerKm * EXAMPLE_KM
                    val example = if (config.hasFixed) {
                        val fixed = EXAMPLE_PRICE * revenue.share(config.fixedMonthTotal)
                        "Ex. no Card: corrida de ${Format.brl(EXAMPLE_PRICE)} com ${EXAMPLE_KM.toInt()} km custa " +
                            "${Format.brl(wear + fixed)} (${Format.brl(wear)} de desgaste + ${Format.brl(fixed)} de fixos)"
                    } else {
                        "Ex.: corrida de ${EXAMPLE_KM.toInt()} km custa ${Format.brl(wear)}"
                    }
                    Text(
                        "$example · 100 km rodados gastam ${Format.brl(config.costPerKm * 100)} de desgaste.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (config != null) BreakEvenCard(config, average)

        IconText(
            when {
                config == null -> "⚠️ Corrija os campos para salvar."
                config == saved -> "✓ Salvo — já vale para as ofertas, a jornada e os totais do dia."
                else -> "Salvando…"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (config == null) RedSignal else GreenSignal,
        )
        Text(
            "O desgaste conta a cada km rodado. O custo fixo é pago primeiro a cada dia, até o custo fixo de hoje " +
                "(jornada, ícone M e Ganhos e gastos); no lucro de cada oferta do Card entra a % do mês. Jornadas de " +
                "dias anteriores ficam com os custos daquele dia.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * **Mínimo por km para não ter prejuízo** ([BreakEven]): custo de um dia rodado (desgaste dos km do dia +
 * fixos do mês ÷ dias rodados) ÷ média de corridas por dia rodado ÷ km médio da corrida (busca + viagem).
 */
@Composable
private fun BreakEvenCard(config: VehicleCostConfig, average: KmAverage?) {
    val b = BreakEven.of(
        config.costPerKm, config.kmBase.kmPerDay, if (config.hasFixed) config.fixedMonthTotal else 0.0,
        config.kmBase.daysPerMonth, average?.ridesPerDay, average?.kmPerRide,
    )
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Mínimo por km em cada corrida", style = MaterialTheme.typography.labelLarge)
            if (b == null) {
                Text(
                    "Aparece quando houver corridas finalizadas nas jornadas dos últimos 30 dias (média de corridas " +
                        "por dia rodado e km de cada uma).",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    Format.perKm(b.perKm),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                val rides = "%.1f".format(Format.PT_BR, b.ridesPerDay)
                val fixed = if (b.fixedDay > 0) {
                    " + ${Format.brl(b.fixedDay)} de fixos (${Format.brl(config.fixedMonthTotal)} ÷ " +
                        "${config.kmBase.daysPerMonth.toInt()} dias)"
                } else {
                    ""
                }
                Text(
                    "Você faz ~$rides corridas por dia rodado, de ~${Format.km(b.kmPerRide)} (busca + viagem). Custo do dia: " +
                        "${Format.brl(b.wearDay)} de desgaste (${Format.kmWhole(b.dayKm)})$fixed = ${Format.brl(b.dayCost)} " +
                        "→ ${Format.brl(b.perRide)} por corrida.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Corrida com R$/km abaixo disso no Card não paga a parte dela nos custos do dia.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Texto do campo: R$/km com até 3 casas, R$/mês com 2. */
private fun costText(amount: Double, unit: CostUnit): String =
    if (unit == CostUnit.PER_KM) Format.inputPrecise(amount) else Format.input(amount)

/** Campo de custo com a escolha mês/km e, embaixo, o equivalente (R$/km do custo do mês). */
@Composable
private fun CostInput(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    unit: CostUnit,
    onUnit: (CostUnit) -> Unit,
    base: KmBase,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // R$/km é taxa (até 3 casas: 0,068) e continua livre; custo do mês é dinheiro (maquininha).
            if (unit == CostUnit.PER_KM) {
                NumberField(label, value, onValue, Modifier.weight(1f), suffix = unit.suffix, trailingIcon = trailingIcon)
            } else {
                MoneyField(label, value, onValue, Modifier.weight(1f), suffix = unit.suffix, trailingIcon = trailingIcon)
            }
            FilterChip(
                selected = unit == CostUnit.PER_MONTH,
                onClick = { onUnit(CostUnit.PER_MONTH) },
                label = { Text("mês") },
            )
            FilterChip(
                selected = unit == CostUnit.PER_KM,
                onClick = { onUnit(CostUnit.PER_KM) },
                label = { Text("km") },
            )
        }
        val amount = Format.parse(value)?.takeIf { it >= 0 }
        val equivalent = when {
            amount == null -> null
            unit == CostUnit.PER_MONTH && base.monthKm <= 0 -> "Informe os km do mês abaixo para calcular o R$/km."
            unit == CostUnit.PER_MONTH -> "= ${Format.costPerKm(base.perKm(amount, unit))}"
            base.monthKm > 0 -> "≈ ${Format.brl(base.perMonth(amount, unit))} por mês"
            else -> null
        }
        if (equivalent != null) {
            Text(
                equivalent,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (unit == CostUnit.PER_MONTH) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.padding(start = 16.dp, top = 2.dp),
            )
        }
    }
}

/** Campo de um custo fixo (R$ do mês) e, embaixo, quanto ele pesa no Card (% do faturamento médio do mês). */
@Composable
private fun FixedCostInput(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    revenue: MonthRevenue,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    Column {
        MoneyField(label, value, onValue, Modifier.fillMaxWidth(), suffix = CostUnit.FIXED_MONTH.suffix, trailingIcon = trailingIcon)
        val amount = Format.parse(value)?.takeIf { it >= 0 }
        val equivalent = when {
            amount == null -> null
            revenue.amount <= 0 -> "Informe o faturamento por dia abaixo para calcular a %."
            else -> "= ${Format.share(revenue.share(amount))} do valor das corridas"
        }
        if (equivalent != null) {
            Text(
                equivalent,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, top = 2.dp),
            )
        }
    }
}

/** Corrida do exemplo do cartão de custos: R$ 15 com 10 km. */
private const val EXAMPLE_PRICE = 15.0
private const val EXAMPLE_KM = 10.0

/**
 * O custo fixo de hoje em palavras ([FixedPlan], custos do dia pagos primeiro): "Falta pagar R$ 3.733,94 de
 * R$ 5.145,00 ÷ ~20 dias rodados até 31/12 = R$ 183,50 por dia (anel de fora do M). Hoje: R$ 120,00
 * pagos…" + a ordem (desgaste e fixo do dia → meta do dia → metas do dia e da semana batidas: adianta o
 * mês, com a regra dos 10%). [total] = custos fixos do mês inteiro.
 */
internal fun fixedPlanText(p: FixedToday, total: Double): String {
    val ddMm = DateTimeFormatter.ofPattern("dd/MM")
    val start = p.startedOn?.let {
        "Este mês o rateio começou em ${it.format(ddMm)}: ele paga a parte de ${it.format(ddMm)} a " +
            "${p.monthEnd.format(ddMm)} dos ${Format.brl(total)} (${Format.brl(p.monthTotal)}). "
    } ?: ""
    val goal = p.dayGoal
    val left = if (goal == null) {
        "Os custos fixos do mês (${Format.brl(p.monthTotal)}) já foram pagos: o lucro do dia não desconta mais nada até o mês virar."
    } else {
        val days = kotlin.math.round(p.workDaysLeft).toInt()
        val today = if (p.fillToday >= goal - 0.005) {
            "Hoje: pago ✓."
        } else {
            "Hoje: ${Format.brl(p.fillToday)} pagos, faltam ${Format.brl(goal - p.fillToday)}."
        }
        "Falta pagar ${Format.brl(p.remaining)} de ${Format.brl(p.monthTotal)} ÷ ~$days dias rodados até " +
            "${p.monthEnd.format(ddMm)} = ${Format.brl(goal)} por dia (anel de fora do M). $today " +
            "As corridas pagam primeiro o desgaste dos km e esse custo fixo — até ele encher, o lucro do dia fica " +
            "em zero, sem ficar negativo. Depois, o lucro vai para a meta do dia; com as metas do dia e da semana " +
            "batidas, o que passar adianta o custo fixo do mês (se o lucro cair abaixo da meta, as corridas voltam " +
            "a somar no dia até meta + 10%). Dia fraco deixa a diferença para os próximos dias."
    }
    val extra = when {
        p.extraMonth < 0.005 -> ""
        p.extraToday < 0.005 ->
            " O lucro acima das metas já adiantou ${Format.brl(p.extraBefore)} dos custos fixos deste mês."
        else ->
            " O lucro acima das metas adiantou ${Format.brl(p.extraMonth)} dos custos fixos deste mês; os " +
                "${Format.brl(p.extraToday)} de hoje baixam o custo fixo dos próximos dias."
    }
    return start + left + extra
}

/**
 * A % dos custos fixos [total] que o Card desconta do lucro de cada oferta: "No Card: 68,5% do valor de cada
 * oferta (R$ 5.145,00 ÷ R$ 7.512,00, sua média de dezembro em 2024 e 2025)…".
 */
internal fun cardShareText(total: Double, revenue: MonthRevenue): String {
    if (revenue.amount <= 0) return "Informe o faturamento por dia para o Card descontar os fixos do lucro de cada oferta."
    return "No Card: ${Format.share(revenue.share(total))} do valor de cada oferta (${Format.brl(total)} ÷ " +
        "${Format.brl(revenue.amount)}, ${revenue.describe()}). Serve para comparar as corridas e não sobe no fim do " +
        "mês; quem paga as contas é o custo fixo de hoje."
}

/** Marcas do diálogo de nome para custo novo (as linhas usam key ≥ 0). */
private const val NEW_WEAR = -1
private const val NEW_FIXED = -2

/** ⋮ dentro do campo de um custo extra: renomear, passar para fixo/desgaste ou remover. */
@Composable
private fun ExtraCostMenu(fixed: Boolean, onRename: () -> Unit, onMove: () -> Unit, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Opções do custo")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Renomear") },
                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                onClick = { open = false; onRename() },
            )
            DropdownMenuItem(
                text = { Text(if (fixed) "Passar para custo por km" else "Passar para custo fixo") },
                leadingIcon = { Icon(Icons.Filled.SwapVert, contentDescription = null) },
                onClick = { open = false; onMove() },
            )
            DropdownMenuItem(
                text = { Text("Remover") },
                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                onClick = { open = false; onRemove() },
            )
        }
    }
}

/** Nome do custo extra (vira o rótulo do campo de valor). */
@Composable
private fun CostNameDialog(
    title: String,
    confirm: String,
    initial: String,
    placeholder: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    val ok = name.text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nome") },
                placeholder = { Text(placeholder) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ok) onConfirm(name.text.trim()) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.text.trim()) }, enabled = ok) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/**
 * Base do mês: km rodados (desgaste digitado pelo mês → R$/km) e, com custo fixo, faturamento das
 * corridas (fixos → % do valor de cada corrida). Média das jornadas (padrão, atualizada sozinha) ou digitada.
 */
@Composable
private fun KmBaseCard(
    auto: Boolean,
    onAuto: (Boolean) -> Unit,
    kmPerDay: String,
    onKmPerDay: (String) -> Unit,
    daysPerMonth: String,
    onDaysPerMonth: (String) -> Unit,
    grossPerDay: String,
    onGrossPerDay: (String) -> Unit,
    average: KmAverage?,
    base: KmBase?,
    needKm: Boolean,
    needDays: Boolean,
    needGross: Boolean,
    showGross: Boolean,
) {
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (showGross) "Km e faturamento no mês" else "Km rodados no mês", style = MaterialTheme.typography.labelLarge)
            Text(
                if (showGross) {
                    "Os custos do mês são divididos por eles: desgaste pelos km (R$/km), fixos pelo faturamento (% do " +
                        "valor no Card). Com meses completos no histórico, a % usa a média deles."
                } else {
                    "É por eles que o MApp divide os custos do mês para achar o R$/km."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = auto, onClick = { onAuto(true) }, label = { Text("Média das jornadas") })
                FilterChip(selected = !auto, onClick = { onAuto(false) }, label = { Text("Digitar") })
            }
            if (auto && average != null) {
                Text(
                    "Média de ${Format.kmWhole(average.kmPerDay)}" +
                        (if (showGross && average.grossPerDay != null) " e ${Format.brl(average.grossPerDay)}" else "") +
                        " por dia rodado — ${average.workedDays} " +
                        "${if (average.workedDays == 1) "dia" else "dias"} com jornada nos últimos ${average.windowDays} " +
                        "${if (average.windowDays == 1) "dia" else "dias"}.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (average.daysPerMonth != null) {
                    Text(
                        "Nesse ritmo: ${average.daysPerMonth.toInt()} dias rodados no mês. Atualiza sozinho ao encerrar cada jornada.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            } else if (auto) {
                Text(
                    "Ainda sem jornadas com km nos últimos 30 dias: informe uma estimativa. A média entra sozinha depois.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (needKm || needDays) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (needKm) {
                        NumberField("Km por dia", kmPerDay, onKmPerDay, Modifier.weight(1f), suffix = "km")
                    }
                    if (needDays) {
                        NumberField("Dias rodados no mês", daysPerMonth, onDaysPerMonth, Modifier.weight(1f), suffix = "dias")
                    }
                }
                if (auto && average != null && needDays) {
                    Text(
                        "Com menos de ${KmAverages.MIN_WINDOW_FOR_DAYS} dias de jornadas ainda não dá para saber as folgas: " +
                            "informe quantos dias você roda no mês.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (needGross) {
                MoneyField("Faturamento por dia", grossPerDay, onGrossPerDay, Modifier.fillMaxWidth())
                Text(
                    if (auto) {
                        "Ainda sem corridas finalizadas nas jornadas: informe uma estimativa do bruto das corridas " +
                            "por dia rodado. A média entra sozinha depois."
                    } else {
                        "Quanto as corridas somam num dia rodado (valor bruto, antes dos custos)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                when {
                    base == null -> "Informe km${if (showGross) " e faturamento" else ""} por dia e dias no mês (1 a 31)."
                    showGross -> "= ${Format.kmWhole(base.monthKm)} e ${Format.brl(base.monthGross)} por mês"
                    else -> "= ${Format.kmWhole(base.monthKm)} por mês"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
