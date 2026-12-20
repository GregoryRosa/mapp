package br.com.mapp.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import br.com.mapp.finance.StrandedRidesCard
import br.com.mapp.MappApp
import br.com.mapp.core.goal.GoalPlan
import br.com.mapp.core.goal.Routines
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.repo.Goals
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.status.ReaderCheck
import br.com.mapp.core.status.ReaderProblem
import br.com.mapp.finance.Format
import br.com.mapp.finance.ReportMath
import br.com.mapp.finance.RoutineStore
import br.com.mapp.finance.rememberNow
import br.com.mapp.finance.rememberPeriodTotals
import br.com.mapp.overlay.OverlayPrefs
import br.com.mapp.overlay.OverlayService
import br.com.mapp.overlay.ShiftTracker
import br.com.mapp.reader.ReaderStatus
import java.time.ZoneId

/**
 * Tela inicial: só o **Hoje** (tarefa 14, 08/12/2026) — ligar/parar o copiloto, status da jornada, lucro
 * líquido, meta do dia, bruto, R$/h e corridas. Ligar sozinho, pausa offline, permissões, navegação e
 * diagnóstico ficam em **Ajustes** (⚙ no topo, ao lado do suporte); permissão faltando aparece aqui só
 * como um aviso.
 */
@Composable
fun HomeScreen(onNavigate: (String) -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refresh by remember { mutableIntStateOf(0) }
    // Reavalia permissões sempre que o usuário volta das Configurações ou dos Ajustes.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh++ }
    }
    // Corridas sem tipo (UberX, Comfort...) nas jornadas recebem o tipo do histórico de ofertas.
    LaunchedEffect(Unit) { fillShiftCategories(ctx) }

    val p = remember(refresh) { Perms.check(ctx) }
    // Leitor de verdade: "ligado nas Configurações" não basta, o Android precisa ter conectado o serviço
    // (é isso que o ícone "M" mostra; sem conexão ele fica cinza com "!").
    val reader by ReaderStatus.state.collectAsStateWithLifecycle()
    val problem = ReaderCheck.problem(p.accessibility, reader.connected)
    val missing = p.missing(problem)
    val running by OverlayService.running.collectAsState()
    val autoStart = remember(refresh) { OverlayPrefs.isAutoStartOn(ctx) }
    // Versão instalada, sempre à vista: muda a cada APK novo.
    val version = remember { ReaderStatus.versionOf(ctx) }
    val updatedFrom = remember { versionChange(ctx, version) }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = { BottomMenu(onNavigate) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .statusBarsPadding().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Cabeçalho: logo + nome + versão + selo de status + Ajustes
            Row(verticalAlignment = Alignment.CenterVertically) {
                MappLogo(48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("MApp", style = MaterialTheme.typography.titleLarge, color = MappColors.Text)
                    // Curto: o cabeçalho ainda tem o selo, o suporte e os Ajustes.
                    Text("versão $version", style = MaterialTheme.typography.labelMedium, color = MappColors.Teal, maxLines = 1)
                }
                StatusPill(running)
                SupportTopButton()
                IconButton(onClick = { onNavigate(Routes.SETTINGS) }) {
                    Icon(Icons.Outlined.Settings, contentDescription = "Ajustes", tint = MappColors.Teal)
                }
            }

            if (updatedFrom != null) {
                GlassCard(glow = true) {
                    IconText(
                        "✅ Atualização instalada: versão $version" +
                            if (updatedFrom.isNotEmpty()) " (antes era a $updatedFrom)" else "",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }

            // Falta algo para o copiloto funcionar: um aviso só, que leva aos Ajustes.
            if (missing.isNotEmpty()) {
                GlassCard(onClick = { onNavigate(Routes.SETTINGS) }) {
                    IconText(
                        "⚠️ Falta ativar: ${missing.joinToString(", ")}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MappColors.Warn,
                    )
                    if (problem != ReaderProblem.NONE) {
                        Spacer(Modifier.height(4.dp))
                        Text(ReaderCheck.message(problem), style = MaterialTheme.typography.bodySmall, color = MappColors.TextDim)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("Toque para resolver em Ajustes →", style = MaterialTheme.typography.labelMedium, color = MappColors.Teal)
                }
            }

            // Copiloto: ligar/parar
            GlassCard(glow = true, padding = PaddingValues(20.dp)) {
                Text(
                    if (running) "Copiloto ativo" else "Pronto para rodar",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MappColors.Text,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (running) "Toque no ícone \"M\" por cima da Uber/99/inDrive para abrir o menu; segure 3 s para desligar."
                    else if (autoStart) "Liga sozinho quando a Uber ficar online, ou toque abaixo."
                    else "Analise cada oferta, controle a jornada e o lucro.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MappColors.TextDim,
                )
                Spacer(Modifier.height(16.dp))
                if (running) {
                    OutlinedButton(
                        onClick = {
                            OverlayService.stop(ctx)
                            Toast.makeText(ctx, OverlayService.stoppedMessage(ctx), Toast.LENGTH_LONG).show()
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MappColors.Border),
                    ) { Text("Parar copiloto", color = MappColors.Text) }
                } else {
                    GradientButton("Iniciar copiloto") {
                        val needed = buildList {
                            if (!p.overlay) add("Sobrepor outros apps")
                            if (!p.location) add("Localização")
                        }
                        if (needed.isNotEmpty()) {
                            Toast.makeText(ctx, "Ative antes em Ajustes: " + needed.joinToString(" e "), Toast.LENGTH_LONG).show()
                            onNavigate(Routes.SETTINGS)
                        } else {
                            OverlayService.start(ctx)
                            if (problem != ReaderProblem.NONE) {
                                Toast.makeText(ctx, "Copiloto iniciado, mas o leitor está sem conexão: " + ReaderCheck.message(problem), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }

            TodayCard(running, onOpen = { onNavigate(Routes.FINANCE) })
            // Corrida que ficou aberta numa jornada encerrada (some quando não há nenhuma).
            StrandedRidesCard()

            Text(
                "O MApp só lê as ofertas. Ele nunca aceita ou recusa corridas por você.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

/**
 * O **Hoje** da tela inicial: status da jornada, lucro líquido, meta do dia, bruto, R$/h líquido e corridas.
 * Dia de trabalho (o da jornada aberta, mesmo que tenha começado ontem; senão hoje) e a mesma conta do
 * ícone "M" e de Ganhos e gastos ([rememberPeriodTotals]); meta do dia = `GoalPlan.dayGoal` com a rotina,
 * igual ao anel do "M". Tocar abre o Financeiro, com o detalhe de tudo.
 */
@Composable
private fun TodayCard(copilotRunning: Boolean, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val repos = MappApp.repos
    val current by remember { ShiftTracker.current(ctx) }.collectAsStateWithLifecycle()
    val history by remember { ShiftTracker.history(ctx) }.collectAsStateWithLifecycle()
    val cost by remember { repos.vehicle.config() }.collectAsStateWithLifecycle(VehicleCostConfig())
    val goals by remember { repos.finance.goals() }.collectAsStateWithLifecycle(initialValue = Goals())
    val routine by remember { RoutineStore.routine(ctx) }.collectAsStateWithLifecycle()
    val now = rememberNow()
    val zone = ZoneId.systemDefault()
    val cur = current
    val period = ReportMath.workDay(cur?.startedAt, now, zone)
    val t = rememberPeriodTotals(period, now)
    val date = ReportMath.dateOf(period.from, zone)
    val profile = remember(history, cost, routine, date) {
        RoutineStore.profile(history, cost.costPerKm, routine, date, zone, now)
    }
    val dayGoal = GoalPlan.dayGoal(goals, date, Routines.factor(routine, profile), Routines.chance(routine, profile))
    val goal = ReportMath.goalProgress(t.net, dayGoal)
    val today = ReportMath.dayOf(now, zone)

    val (status, statusColor) = when {
        cur == null -> "Sem jornada aberta" to MappColors.TextDim
        cur.paused && cur.kmWhilePaused -> "⏸ Tempo pausado · km contando" to MappColors.Warn
        cur.paused -> "⏸ Jornada pausada" to MappColors.Warn
        else -> "● Jornada rodando" to MappColors.Teal
    }

    GlassCard(glow = true, onClick = onOpen, padding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Hoje" + if (period != today) " · ${Format.day(period.from)}" else "",
                    style = MaterialTheme.typography.titleMedium,
                    color = MappColors.Text,
                )
                IconText(status, style = MaterialTheme.typography.labelMedium, color = statusColor)
            }
            Text("Detalhes →", style = MaterialTheme.typography.labelMedium, color = MappColors.Teal)
        }

        Spacer(Modifier.height(14.dp))
        Text("Lucro líquido", style = MaterialTheme.typography.labelMedium, color = MappColors.TextDim)
        Text(
            ShiftMath.money(t.net),
            style = MaterialTheme.typography.headlineMedium,
            color = if (t.net >= 0) MappColors.Profit else MappColors.Loss,
        )

        Spacer(Modifier.height(12.dp))
        if (goal != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Meta do dia ${ShiftMath.money(goal.goal)}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MappColors.Text,
                )
                IconText(
                    if (goal.reached) "✅ batida" else "${goal.percent}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (goal.reached) MappColors.Lilac else MappColors.Teal,
                )
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { goal.fraction.toFloat() },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                color = if (goal.reached) MappColors.Lilac else MappColors.Teal,
                trackColor = Color(0x22FFFFFF),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (goal.reached) "Passou da meta: com a da semana também batida, o que vier abate o custo fixo do mês."
                else "Faltam ${ShiftMath.money(goal.remaining)} de lucro líquido",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
        } else {
            Text(
                "Sem meta do dia: defina em Financeiro → 🚩 Metas.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MiniStat("Bruto", ShiftMath.money(t.gross), Modifier.weight(1f))
            MiniStat("R$/h líquido", t.netPerHour?.let { ShiftMath.money(it) } ?: "—", Modifier.weight(1f))
            MiniStat("Corridas", t.rides.toString(), Modifier.weight(1f))
        }

        val dim = MaterialTheme.typography.bodySmall
        if (t.pendingRides > 0) {
            Spacer(Modifier.height(8.dp))
            IconText("🚕 ${t.pendingRides} em andamento · soma ao finalizar", style = dim, color = MappColors.Teal)
        }
        if (t.isEmpty) {
            Spacer(Modifier.height(8.dp))
            Text(
                "A jornada abre sozinha quando a primeira corrida começa; o MApp soma os km pelo GPS e conta as corridas.",
                style = dim,
                color = MappColors.TextDim,
            )
        }
        if (cur != null && cur.countsKm && !copilotRunning) {
            Spacer(Modifier.height(8.dp))
            IconText("⚠️ Copiloto parado: os km não estão sendo contados.", style = dim, color = MappColors.Warn)
        }
    }
}

/** Número pequeno do Hoje: rótulo em cima, valor embaixo (sem cartão próprio, dentro do cartão do Hoje). */
@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color(0x14FFFFFF))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MappColors.TextDim, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.titleSmall, color = MappColors.Text, maxLines = 1)
    }
}

@Composable
private fun StatusPill(running: Boolean) {
    val color = if (running) MappColors.Teal else MappColors.TextDim
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(if (running) "Ativo" else "Parado", style = MaterialTheme.typography.labelMedium, color = color)
    }
}

private data class MenuItem(val label: String, val icon: ImageVector, val route: String)

private val MENU = listOf(
    MenuItem("Financeiro", Icons.Outlined.AccountBalanceWallet, Routes.FINANCE),
    MenuItem("Jornadas", Icons.Outlined.Timer, Routes.SHIFTS),
    MenuItem("Ofertas", Icons.Outlined.History, Routes.HISTORY),
    MenuItem("Perfis", Icons.Outlined.Tune, Routes.PROFILES),
    MenuItem("Card", Icons.Outlined.Style, Routes.CARD_STYLE),
    MenuItem("Zonas", Icons.Outlined.Map, Routes.ZONES),
)

/** Menu de baixo em vidro escuro, duas linhas de 3 botões. */
@Composable
private fun BottomMenu(onNavigate: (String) -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(shape).background(Color(0xE60B161D))
            .border(1.dp, Brush.linearGradient(listOf(MappColors.Border, Color(0x33B59CFF))), shape)
            .padding(vertical = 6.dp, horizontal = 6.dp),
    ) {
        MENU.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { item ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                            .clickable { onNavigate(item.route) }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(12.dp))
                                .background(Brush.linearGradient(listOf(Color(0x335EE6D8), Color(0x22B59CFF)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(item.icon, contentDescription = null, tint = MappColors.Teal, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(item.label, style = MaterialTheme.typography.labelSmall, color = MappColors.TextDim, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * Compara a versão instalada com a vista na última abertura (e guarda a atual). Devolve a versão
 * anterior se mudou ("" na primeira vez), ou null se é a mesma — aí não há aviso de atualização.
 */
private fun versionChange(ctx: Context, current: String): String? {
    val prefs = ctx.getSharedPreferences("mapp_ui", Context.MODE_PRIVATE)
    val last = prefs.getString("last_version", null)
    if (last == current) return null
    prefs.edit().putString("last_version", current).apply()
    return last ?: ""
}
