package br.com.mapp.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.core.shift.OfflinePause
import br.com.mapp.core.shift.ShiftMath
import br.com.mapp.core.goal.GoalAdvance
import br.com.mapp.finance.Format
import br.com.mapp.finance.NetToggle
import br.com.mapp.finance.ReportMath
import br.com.mapp.finance.rememberNow
import br.com.mapp.finance.rememberAdvanceDay
import br.com.mapp.finance.rememberPeriodTotals
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavHold
import br.com.mapp.core.nav.NavLinkState
import br.com.mapp.overlay.NavLinkActivity
import br.com.mapp.overlay.NavRelay
import br.com.mapp.overlay.OverlayPrefs
import br.com.mapp.core.status.PhoneSetup
import br.com.mapp.overlay.OverlayService
import br.com.mapp.overlay.ShiftTracker
import br.com.mapp.core.status.ReaderCheck
import br.com.mapp.core.status.ReaderProblem
import br.com.mapp.reader.ReaderStatus

@Composable
fun HomeScreen(onNavigate: (String) -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refresh by remember { mutableIntStateOf(0) }
    // Reavalia permissões sempre que o usuário volta das Configurações.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh++ }
    }
    // Corridas sem tipo (UberX, Comfort...) nas jornadas recebem o tipo do histórico de ofertas.
    LaunchedEffect(Unit) { fillShiftCategories(ctx) }
    val runtimePerms = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh++ }

    val p = remember(refresh) { Perms.check(ctx) }
    // Leitor de verdade: "ligado nas Configurações" não basta, o Android precisa ter conectado o serviço
    // (é isso que o ícone "M" mostra; sem conexão ele fica cinza com "!").
    val reader by ReaderStatus.state.collectAsStateWithLifecycle()
    val problem = ReaderCheck.problem(p.accessibility, reader.connected)
    val running by OverlayService.running.collectAsState()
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
            // Cabeçalho: logo + nome + versão + selo de status
            Row(verticalAlignment = Alignment.CenterVertically) {
                MappLogo(48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("MApp", style = MaterialTheme.typography.titleLarge, color = MappColors.Text)
                    Text("Copiloto · versão $version", style = MaterialTheme.typography.labelMedium, color = MappColors.Teal)
                }
                StatusPill(running)
            }

            if (updatedFrom != null) {
                GlassCard(glow = true) {
                    Text(
                        "✅ Atualização instalada: versão $version" +
                            if (updatedFrom.isNotEmpty()) " (antes era a $updatedFrom)" else "",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }

            // Cartão principal do copiloto
            GlassCard(glow = true, padding = PaddingValues(20.dp)) {
                Text(
                    if (running) "Copiloto ativo" else "Pronto para rodar",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MappColors.Text,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (running) "O ícone flutuante fica por cima da Uber/99/inDrive: toque nele para abrir o menu (jornada, 📋 atividades, 📍, voz e ajustes do botão); segure 3 s para desligar o copiloto."
                    else "Analise cada oferta, controle a jornada e o lucro — tudo num só app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MappColors.TextDim,
                )
                if (problem != ReaderProblem.NONE) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "⚠️ ${ReaderCheck.message(problem)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MappColors.Warn,
                    )
                }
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
                        val missing = buildList {
                            if (!p.overlay) add("Sobrepor outros apps")
                            if (!p.location) add("Localização")
                        }
                        if (missing.isNotEmpty()) {
                            Toast.makeText(ctx, "Ative antes: " + missing.joinToString(" e "), Toast.LENGTH_LONG).show()
                        } else {
                            OverlayService.start(ctx)
                            if (problem != ReaderProblem.NONE) {
                                Toast.makeText(ctx, "Copiloto iniciado, mas o leitor está sem conexão: " + ReaderCheck.message(problem), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                AutoStartRow()
                Spacer(Modifier.height(12.dp))
                OfflinePauseRow()
            }

            ShiftCard(running)

            // Permissões: completas = uma linha; faltando = lista com "Ativar"
            val allOk = p.location && p.overlay && problem == ReaderProblem.NONE && p.battery &&
                (!p.autoLaunchNeeded || p.autoLaunch) && p.unusedPauseOff
            GlassCard {
                Text("Permissões", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                if (allOk) {
                    Text("✅ Tudo ativado", style = MaterialTheme.typography.bodyMedium, color = MappColors.Profit)
                } else {
                    PermRow("Localização", p.location) {
                        val list = buildList {
                            add(Manifest.permission.ACCESS_FINE_LOCATION)
                            add(Manifest.permission.ACCESS_COARSE_LOCATION)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        runtimePerms.launch(list.toTypedArray())
                    }
                    PermRow("Sobrepor outros apps", p.overlay) {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                    }
                    PermRow(
                        if (problem == ReaderProblem.NOT_CONNECTED) "Acessibilidade (leitor): ligada, mas sem conexão"
                        else "Acessibilidade (leitor)",
                        problem == ReaderProblem.NONE,
                    ) {
                        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    if (problem == ReaderProblem.NOT_CONNECTED) {
                        Text(
                            ReaderCheck.message(problem),
                            style = MaterialTheme.typography.bodySmall,
                            color = MappColors.Warn,
                        )
                    }
                    if (problem == ReaderProblem.ACCESSIBILITY_OFF) {
                        Text(
                            "Se a Acessibilidade aparecer bloqueada (\"Configuração restrita\"): Configurações → Apps → MApp → " +
                                "menu ⋮ → \"Permitir configurações restritas\" e ative de novo o leitor MApp.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MappColors.Warn,
                        )
                    }
                    PermRow("Sem otimização de bateria", p.battery) {
                        ctx.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        )
                    }
                    // O Android não diz se estes estão feitos (início automático nunca; "Pausar…" às vezes):
                    // o botão abre a tela certa e o motorista confirma com "Já fiz".
                    if (p.autoLaunchNeeded) {
                        ManualPermRow(
                            label = "Início automático em segundo plano",
                            ok = p.autoLaunch,
                            hint = PhoneSetup.autoLaunchPath(PhoneSettings.brand) + " " + PhoneSetup.AUTO_LAUNCH_WHY,
                            onOpen = { PhoneSettings.openAutoLaunch(ctx) },
                            onDone = {
                                PhoneSettings.setAutoLaunchConfirmed(ctx, true)
                                refresh++
                            },
                        )
                    }
                    if (PhoneSettings.hasUnusedPause) {
                        ManualPermRow(
                            label = "Desmarcar \"Pausar atividade do app quando sem uso\"",
                            ok = p.unusedPauseOff,
                            hint = PhoneSetup.UNUSED_PATH,
                            onOpen = { PhoneSettings.openAppInfo(ctx) },
                            onDone = {
                                PhoneSettings.setUnusedPauseConfirmed(ctx, true)
                                refresh++
                            },
                        )
                    }
                }
            }

            NavHoldCard(refresh)

            // Diagnóstico do leitor. O cartão da oferta da Uber só é lido pela IMAGEM da tela (OCR):
            // quando essa leitura falha, nada aparece e o resto do app parece normal (as telas de
            // corrida aceita/finalizada continuam vindo pelo texto). Estas linhas dizem em que passo
            // parou e o botão copia o relatório completo (`ReaderStatus.report`) para colar na conversa.
            GlassCard {
                Text("Leitor de ofertas", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                ReaderStatus.lines(reader, running).forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MappColors.TextDim)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val report = ReaderStatus.report(ctx)
                        ctx.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("MApp", report))
                        Toast.makeText(ctx, "Diagnóstico do leitor copiado: é só colar", Toast.LENGTH_LONG).show()
                    },
                ) { Text("Copiar diagnóstico") }
            }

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
 * Atraso da navegação ([NavHold]): liga/desliga, app que abre a rota (Waze ou Google Maps), situação dos
 * links de cada app no Android com o botão Testar (faz o Android perguntar quem abre os links), espera
 * máxima e trazer a Uber. [refresh] muda ao voltar das Configurações/da navegação.
 */
/** Copiloto automático: Uber aberta e online liga o copiloto sozinho (`overlay/CopilotAutoStart`). */
@Composable
private fun AutoStartRow() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(OverlayPrefs.isAutoStartOn(ctx)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Ligar sozinho com a Uber online", style = MaterialTheme.typography.titleSmall, color = MappColors.Text)
            Text(
                if (on) "Abriu a Uber em \"Você está online\" (ou ficou online): o copiloto liga sozinho. " +
                    "Parado à mão, só volta depois de ficar offline e online de novo."
                else "Desligado: o copiloto só liga pelo botão acima.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = on,
            onCheckedChange = {
                on = it
                OverlayPrefs.setAutoStartOn(ctx, it)
            },
        )
    }
}

/** Pausa a jornada depois de X minutos offline na Uber (`overlay/OfflineShiftPause`, regras em `core/shift/OfflinePause`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflinePauseRow() {
    val ctx = LocalContext.current
    var minutes by remember { mutableIntStateOf(OverlayPrefs.offlinePauseMinutes(ctx)) }
    Text("Pausar a jornada offline", style = MaterialTheme.typography.titleSmall, color = MappColors.Text)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OfflinePause.CHOICES.forEach { m ->
            FilterChip(
                selected = m == minutes,
                onClick = {
                    minutes = m
                    OverlayPrefs.setOfflinePauseMinutes(ctx, m)
                },
                label = { Text(OfflinePause.label(m)) },
            )
        }
    }
    Text(
        if (minutes > OfflinePause.OFF) {
            "Ficou offline na Uber por mais de $minutes min: o tempo da jornada pausa sozinho desde a hora em que " +
                "você ficou offline. Os km e os custos continuam contando. Volta sozinha quando você ficar online " +
                "ou começar uma corrida."
        } else {
            "Desligado: a jornada só pausa pelo ⏸ do ícone \"M\"."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MappColors.TextDim,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NavHoldCard(refresh: Int) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(OverlayPrefs.isNavHoldOn(ctx)) }
    var delay by remember { mutableLongStateOf(OverlayPrefs.navHoldMs(ctx)) }
    var bring by remember { mutableStateOf(OverlayPrefs.isNavBringOn(ctx)) }
    var navApp by remember { mutableStateOf(OverlayPrefs.navApp(ctx)) }
    val installed = remember(refresh) { NavRelay.installedApps(ctx) }
    val states = remember(on, refresh) {
        NavLinkActivity.sync(ctx)
        NavApp.entries.associateWith { NavLinkActivity.state(ctx, it) }
    }
    val opens = NavHold.resolveApp(navApp, installed, navApp)
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("🧭 Segurar a navegação", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Para não perder a corrida aceita na fila",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.TextDim,
                )
            }
            Switch(
                checked = on,
                onCheckedChange = {
                    on = it
                    OverlayPrefs.setNavHoldOn(ctx, it)
                    NavLinkActivity.setEnabled(ctx, it)
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            NavHold.message(states, delay, opens),
            style = MaterialTheme.typography.bodySmall,
            color = when {
                states.values.any { it == NavLinkState.READY } -> MappColors.Profit
                on && installed.isNotEmpty() -> MappColors.Warn
                else -> MappColors.TextDim
            },
        )
        if (on && installed.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("Abrir a rota no", style = MaterialTheme.typography.labelMedium, color = MappColors.Text)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NavApp.entries.forEach { app ->
                    FilterChip(
                        selected = app == navApp,
                        onClick = {
                            navApp = app
                            OverlayPrefs.setNavApp(ctx, app)
                        },
                        label = { Text(app.label) },
                    )
                }
            }
            Text(
                if (navApp !in installed) {
                    "⚠️ ${navApp.label} não instalado: a rota vai para o ${opens.label}."
                } else {
                    "Vale com a Uber no Waze ou no Google Maps: o MApp recebe a rota e abre no ${navApp.label}, " +
                        "no mesmo destino."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (navApp !in installed) MappColors.Warn else MappColors.TextDim,
            )
            Spacer(Modifier.height(10.dp))
            Text("Links que passam pelo MApp", style = MaterialTheme.typography.labelMedium, color = MappColors.Text)
            NavApp.entries.forEach { app ->
                val st = states[app] ?: NavLinkState.OFF
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            NavHold.linkMessage(st, app),
                            style = MaterialTheme.typography.bodySmall,
                            color = when (st) {
                                NavLinkState.READY -> MappColors.Profit
                                NavLinkState.ASK, NavLinkState.APP_DEFAULT -> MappColors.Warn
                                else -> MappColors.TextDim
                            },
                        )
                    }
                    if (st == NavLinkState.APP_DEFAULT) {
                        TextButton(onClick = { NavLinkActivity.openAppSettings(ctx, app) }) { Text("Ajustar", color = MappColors.Teal) }
                    }
                    if (st != NavLinkState.NOT_INSTALLED) {
                        OutlinedButton(onClick = { NavLinkActivity.test(ctx, app) }) { Text("Testar") }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Esperar no máximo", style = MaterialTheme.typography.labelMedium, color = MappColors.Text)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NavHold.DELAYS_MS.forEach { ms ->
                    FilterChip(
                        selected = ms == delay,
                        onClick = {
                            delay = ms
                            OverlayPrefs.setNavHoldMs(ctx, ms)
                        },
                        label = { Text(NavHold.label(ms)) },
                    )
                }
            }
            Text(
                "Normalmente abre antes: assim que o MApp lê a tela da corrida. Só segura com o copiloto ligado; " +
                    "cada vez fica no Registro (Jornadas → Registro) como \"🧭 Waze\" ou \"🧭 Google Maps\".",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Trazer a Uber quando eu estiver na navegação", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Se a chamada chegar com o Waze ou o Google Maps na frente, a Uber manda a rota direto e a " +
                            "tela dela nem aparece. Ligado, o MApp abre a Uber por um instante (como tocar no ícone " +
                            "dela), lê a corrida e então abre a rota no ${opens.label}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MappColors.TextDim,
                    )
                }
                Switch(
                    checked = bring,
                    onCheckedChange = {
                        bring = it
                        OverlayPrefs.setNavBringOn(ctx, it)
                    },
                )
            }
        }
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

/**
 * Jornada e números do dia (o da jornada aberta, mesmo que tenha começado ontem; senão hoje). Mesma
 * conta de Ganhos e gastos e do histórico ([rememberPeriodTotals]). Valor bruto sempre à vista; o botão
 * ao lado do título troca para o líquido (tirando o custo do carro e os gastos lançados).
 */
@Composable
private fun ShiftCard(copilotRunning: Boolean) {
    val ctx = LocalContext.current
    val current by remember { ShiftTracker.current(ctx) }.collectAsStateWithLifecycle()
    val now = rememberNow()
    val cur = current
    val period = ReportMath.workDay(cur?.startedAt, now)
    val t = rememberPeriodTotals(period, now)
    // Meta batida: o lucro das corridas seguintes vai para as despesas dos próximos dias.
    val advance = rememberAdvanceDay(ReportMath.dateOf(period.from), t)
    val dayNet = GoalAdvance.net(t.net, advance)
    val today = ReportMath.dayOf(now)
    var net by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(
                when {
                    cur == null -> "Hoje"
                    cur.paused && cur.kmWhilePaused -> "⏸ Tempo pausado · km contando"
                    cur.paused -> "⏸ Jornada pausada"
                    else -> "● Jornada rodando"
                } + if (period != today) " · ${Format.day(period.from)}" else "",
            )
            Spacer(Modifier.width(10.dp))
            NetToggle(
                net, onToggle = { net = !net },
                modifier = Modifier.padding(top = 4.dp),
                activeColor = MappColors.Profit, idleColor = MappColors.TextDim,
            )
        }
        if (t.isEmpty) {
            GlassCard {
                Text(
                    "Ao começar a rodar, toque no ícone flutuante e em ▶ Iniciar jornada. O MApp soma os km pelo GPS e " +
                        "conta as corridas sozinho.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.TextDim,
                )
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Tempo", ShiftMath.duration(t.hours), Modifier.weight(1f))
                StatTile("Corridas", t.rides.toString(), Modifier.weight(1f))
                if (net) {
                    StatTile(
                        "Líquido", ShiftMath.money(dayNet), Modifier.weight(1f),
                        valueColor = if (dayNet >= 0) MappColors.Profit else MappColors.Loss,
                    )
                } else {
                    StatTile("Ganho", ShiftMath.money(t.gross), Modifier.weight(1f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Rodados", ShiftMath.km(t.km), Modifier.weight(1f))
                val perKm = if (net) t.netPerKm else t.perKm
                val perHour = if (net) t.netPerHour else t.perHour
                StatTile(if (net) "R$/km líq." else "R$/km", perKm?.let { ShiftMath.num(it, 2) } ?: "—", Modifier.weight(1f))
                StatTile(if (net) "R$/h líq." else "R$/hora", perHour?.let { ShiftMath.num(it, 2) } ?: "—", Modifier.weight(1f))
            }
            GlassCard(padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                val dim = MaterialTheme.typography.bodySmall
                Text("Ganho ${ShiftMath.money(t.gross)} · Custos ${ShiftMath.money(t.cost)}", style = MaterialTheme.typography.bodyMedium)
                if (net) {
                    Text(
                        "Desgaste ${ShiftMath.money(t.kmCost)} (${ShiftMath.km(t.km)} × R$ " +
                            "${t.kmCostPerKm?.let { ShiftMath.num(it, 2) } ?: "—"}/km)" +
                            (t.fixedShare?.let { share ->
                                " + fixos ${ShiftMath.money(t.fixedCost)} (${ShiftMath.num(share * 100, 1)}% do valor das corridas)"
                            } ?: "") +
                            if (t.expenses > 0) " + gastos lançados ${ShiftMath.money(t.expenses)}" else "",
                        style = dim, color = MappColors.TextDim,
                    )
                }
                if (t.pendingRides > 0) {
                    Text("🚕 ${t.pendingRides} em andamento · soma no ganho ao finalizar", style = dim, color = MappColors.Teal)
                }
                if (!advance.isEmpty) {
                    Text(
                        "🛡️ Adiantado para as despesas ${ShiftMath.money(advance.diverted)} · " +
                            "custos pagos pelo adiantamento ${ShiftMath.money(advance.used)} · saldo ${ShiftMath.money(advance.left)}",
                        style = dim, color = MappColors.Teal,
                    )
                }
                Text(
                    "Com passageiro ${ShiftMath.km(t.kmWithTrip)} · sem ${ShiftMath.km(t.kmWithoutTrip)}",
                    style = dim, color = MappColors.TextDim,
                )
                Text("Média por corrida ${t.avgTripKm?.let { ShiftMath.km(it) } ?: "—"}", style = dim, color = MappColors.TextDim)
                if (t.categories.isNotEmpty()) {
                    Text(
                        t.categories.joinToString(" · ") { "${it.label} ${ShiftMath.num(it.percent, 0)}%" },
                        style = dim, color = MappColors.Lilac,
                    )
                }
                if (cur != null && cur.countsKm && !copilotRunning) {
                    Text("⚠️ Copiloto parado: os km não estão sendo contados.", style = dim, color = MappColors.Warn)
                }
            }
        }
    }
}

@Composable
private fun PermRow(label: String, ok: Boolean, onFix: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            (if (ok) "✅ " else "⚠️ ") + label, Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (ok) MappColors.Text else MappColors.Warn,
        )
        if (!ok) TextButton(onClick = onFix) { Text("Ativar", color = MappColors.Teal) }
    }
}

/**
 * Itens que o MApp ainda pede depois de abrir uma tela de ajuste (como [PermRow]), mas que o Android não
 * informa: [onOpen] abre a tela do celular e "Já fiz" ([onDone]) marca como feito.
 */
@Composable
private fun ManualPermRow(label: String, ok: Boolean, hint: String, onOpen: () -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (ok) "✅ " else "⚠️ ") + label, Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (ok) MappColors.Text else MappColors.Warn,
            )
            if (!ok) TextButton(onClick = onOpen) { Text("Abrir", color = MappColors.Teal) }
        }
        if (!ok) {
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MappColors.TextDim)
            TextButton(onClick = onDone) { Text("✓ Já fiz", color = MappColors.Teal) }
        }
    }
}

data class Perms(
    val location: Boolean,
    val overlay: Boolean,
    val accessibility: Boolean,
    val battery: Boolean,
    /** O fabricante tem lista de início automático (Xiaomi, OPPO/realme/OnePlus, vivo...). */
    val autoLaunchNeeded: Boolean,
    /** Início automático confirmado pelo motorista. */
    val autoLaunch: Boolean,
    /** "Pausar atividade do app quando sem uso" desmarcado (ou não existe neste Android). */
    val unusedPauseOff: Boolean,
) {
    companion object {
        fun check(ctx: Context): Perms {
            val loc = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val overlay = Settings.canDrawOverlays(ctx)
            val enabled = ReaderStatus.settingEnabled(ctx)
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            return Perms(
                location = loc,
                overlay = overlay,
                accessibility = enabled,
                battery = pm.isIgnoringBatteryOptimizations(ctx.packageName),
                autoLaunchNeeded = PhoneSetup.needsAutoLaunch(PhoneSettings.brand),
                autoLaunch = PhoneSettings.autoLaunchConfirmed(ctx),
                unusedPauseOff = PhoneSettings.unusedPauseOff(ctx),
            )
        }
    }
}
