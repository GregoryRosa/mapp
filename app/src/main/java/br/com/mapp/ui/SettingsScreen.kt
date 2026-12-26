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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import br.com.mapp.core.copilot.AutoStart
import br.com.mapp.core.copilot.OnlineState
import br.com.mapp.core.geo.PhotoPace
import br.com.mapp.core.heat.ZoneAsk
import br.com.mapp.core.nav.NavApp
import br.com.mapp.core.nav.NavHold
import br.com.mapp.core.nav.NavLinkState
import br.com.mapp.core.nav.NavReading
import br.com.mapp.core.nav.NavTurns
import br.com.mapp.core.nav.NextStreetSize
import br.com.mapp.core.shift.OfflinePause
import br.com.mapp.core.status.PhoneSetup
import br.com.mapp.core.status.ReaderCheck
import br.com.mapp.core.status.ReaderProblem
import br.com.mapp.finance.BackTopBar
import br.com.mapp.maps.LocationProvider
import br.com.mapp.overlay.CopilotAutoStart
import br.com.mapp.overlay.NavLinkActivity
import br.com.mapp.overlay.NavRelay
import br.com.mapp.overlay.NextStreetTester
import br.com.mapp.overlay.OverlayPrefs
import br.com.mapp.overlay.OverlayService
import br.com.mapp.overlay.PhotoAlert
import br.com.mapp.reader.ReaderStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * **Ajustes** (tarefa 14, 08/12/2026): tudo o que saiu da tela inicial para ela ficar só com o "Hoje" —
 * copiloto (ligar sozinho, pausa offline), permissões do Android e do celular, segurar a navegação e o
 * diagnóstico do leitor. Aberto pelo ⚙ no topo da tela inicial e pelo aviso de permissão que falta.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refresh by remember { mutableIntStateOf(0) }
    // Reavalia permissões sempre que o usuário volta das Configurações.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh++ }
    }
    val runtimePerms = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh++ }

    val p = remember(refresh) { Perms.check(ctx) }
    val reader by ReaderStatus.state.collectAsStateWithLifecycle()
    val problem = ReaderCheck.problem(p.accessibility, reader.connected)
    val running by OverlayService.running.collectAsState()

    Scaffold(topBar = { BackTopBar("Ajustes", onBack) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            GlassCard {
                Text("Copiloto", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                AutoStartRow()
                Spacer(Modifier.height(14.dp))
                OfflinePauseRow()
                Spacer(Modifier.height(14.dp))
                ZoneAskRow()
            }

            NextStreetCard(refresh)

            PermissionsCard(p, problem, onAsk = { runtimePerms.launch(runtimeList()) }, onChanged = { refresh++ })

            NavHoldCard(refresh)

            // Diagnóstico do leitor. O cartão da oferta da Uber só é lido pela IMAGEM da tela (OCR):
            // quando essa leitura falha, nada aparece e o resto do app parece normal (as telas de
            // corrida aceita/finalizada continuam vindo pelo texto). Estas linhas dizem em que passo
            // parou e o botão copia o relatório completo (`ReaderStatus.report`) para colar na conversa.
            GlassCard {
                Text("Diagnóstico do leitor", style = MaterialTheme.typography.titleMedium)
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
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
    }
}

/** Permissões pedidas na hora (localização e, no Android 13+, notificações). */
private fun runtimeList(): Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

/** Permissões: completas = uma linha; faltando = lista com "Ativar". [onChanged] = algo marcado como "Já fiz". */
@Composable
private fun PermissionsCard(p: Perms, problem: ReaderProblem, onAsk: () -> Unit, onChanged: () -> Unit) {
    GlassCard {
        Text("Permissões", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        if (p.missing(problem).isEmpty()) {
            IconText("✅ Tudo ativado", style = MaterialTheme.typography.bodyMedium, color = MappColors.Profit)
        } else {
            PermList(p, problem, onAsk, onChanged)
        }
    }
}

@Composable
private fun PermList(p: Perms, problem: ReaderProblem, onAsk: () -> Unit, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    Column {
        PermRow("Localização", p.location, onAsk)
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
            Text(ReaderCheck.message(problem), style = MaterialTheme.typography.bodySmall, color = MappColors.Warn)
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
                    onChanged()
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
                    onChanged()
                },
            )
        }
    }
}

/**
 * Copiloto automático: Uber aberta e online liga o copiloto sozinho (`overlay/CopilotAutoStart`). Embaixo,
 * o que aconteceu da última vez (`CopilotAutoStart.status`) e, com o automático pausado por ter parado à
 * mão, *Liberar agora*.
 */
@Composable
private fun AutoStartRow() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(OverlayPrefs.isAutoStartOn(ctx)) }
    val status by CopilotAutoStart.status.collectAsStateWithLifecycle()
    var snoozedAt by remember { mutableLongStateOf(OverlayPrefs.autoStartSnoozedAt(ctx)) }
    LaunchedEffect(status) { snoozedAt = OverlayPrefs.autoStartSnoozedAt(ctx) }
    val paused = on && AutoStart.snoozed(snoozedAt, System.currentTimeMillis(), lastSeenAt = status.onlineAt)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Ligar sozinho com a Uber ou a 99 online", style = MaterialTheme.typography.titleSmall, color = MappColors.Text)
            Text(
                if (on) "Abriu a Uber em \"Procurando viagens\" ou a 99 em \"Buscando\" (ou ficou online): o copiloto liga sozinho. " +
                    "Parado à mão, só volta depois de ficar offline e online de novo, ou de " +
                    "${AutoStart.AWAY_MS / 60_000} min sem abrir nenhuma das duas."
                else "Desligado: o copiloto só liga pelo botão da tela inicial.",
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
    if (!on) return
    Spacer(Modifier.height(6.dp))
    Text(
        autoStartStatusText(status),
        style = MaterialTheme.typography.bodySmall,
        color = MappColors.TextDim,
    )
    if (paused) {
        Spacer(Modifier.height(6.dp))
        IconText(
            "⏸ Pausado: você parou o copiloto à mão às ${clockOf(snoozedAt)}.",
            style = MaterialTheme.typography.bodySmall,
            color = MappColors.Warn,
        )
        OutlinedButton(onClick = {
            CopilotAutoStart.release(ctx)
            snoozedAt = 0L
            Toast.makeText(ctx, "Pronto: o copiloto liga sozinho na próxima tela online da Uber ou da 99", Toast.LENGTH_LONG).show()
        }) { Text("Liberar agora") }
    }
}

/** Última leitura da tela inicial da Uber e o que o automático fez. */
private fun autoStartStatusText(s: CopilotAutoStart.Status): String {
    if (s.onlineAt == 0L) {
        return "Ainda não li a tela inicial da Uber nem da 99 desde que o MApp abriu. Se uma delas está online e nada " +
            "aparece aqui, o leitor (Acessibilidade) não está conectado — veja em Permissões."
    }
    val state = when (s.state) {
        OnlineState.ONLINE -> "online"
        OnlineState.OFFLINE -> "offline"
        null -> "?"
    }
    return "Última tela inicial (${s.platform.label}): $state às ${clockOf(s.onlineAt)}." + (s.note?.let { " $it." } ?: "")
}

private fun clockOf(at: Long): String =
    java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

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
            "Ficou offline na Uber e na 99 por mais de $minutes min: o tempo da jornada pausa sozinho desde a hora em que " +
                "você ficou offline. Os km e os custos continuam contando. Volta sozinha quando você ficar online " +
                "ou começar uma corrida."
        } else {
            "Desligado: a jornada só pausa pelo ⏸ do ícone \"M\"."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MappColors.TextDim,
    )
}

/**
 * "Ir para lá?" (tarefas 33 e 40, `overlay/ZoneSuggestions`, regras em `core/heat/ZoneSuggest`): a zona
 * quente — ou a zona/pin de alta demanda do motorista — mais próxima quando parado sem oferta e ao terminar
 * a corrida sem outra na fila.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ZoneAskRow() {
    val ctx = LocalContext.current
    var minutes by remember { mutableIntStateOf(OverlayPrefs.zoneIdleMinutes(ctx)) }
    var afterRide by remember { mutableStateOf(OverlayPrefs.isZoneAfterRideOn(ctx)) }
    Text("Sugerir zona quente quando parado", style = MaterialTheme.typography.titleSmall, color = MappColors.Text)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ZoneAsk.CHOICES.forEach { m ->
            FilterChip(
                selected = m == minutes,
                onClick = {
                    minutes = m
                    OverlayPrefs.setZoneIdleMinutes(ctx, m)
                },
                label = { Text(ZoneAsk.label(m)) },
            )
        }
    }
    Text(
        if (minutes > ZoneAsk.OFF) {
            "Online na Uber há $minutes min sem oferta: o MApp pergunta se você quer ir para a zona quente mais " +
                "perto (pelo mapa de calor deste horário) ou para a sua zona/pin de alta demanda, o que estiver " +
                "mais perto. \"Ir\" abre a rota no app de navegação."
        } else {
            "Desligado: o MApp não sugere zona quando você fica parado."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MappColors.TextDim,
    )
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Sugerir zona ao terminar a corrida", style = MaterialTheme.typography.titleSmall, color = MappColors.Text)
            Text(
                "Sem outra corrida na fila, pergunta se você quer ir para a zona quente ou a sua zona/pin de alta demanda mais perto.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
        }
        Switch(
            checked = afterRide,
            onCheckedChange = {
                afterRide = it
                OverlayPrefs.setZoneAfterRideOn(ctx, it)
            },
        )
    }
}

/**
 * **Foto da próxima rua** (pedido do dono, 09/12/2026; `overlay/NextStreetPhoto`, regras em `core/nav/NextStreet`):
 * liga/desliga, tamanho do quadro, voltar para o canto e a última leitura da navegação (para conferir se o MApp
 * está lendo o Waze/Google Maps).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NextStreetCard(refresh: Int) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(OverlayPrefs.isNextStreetOn(ctx)) }
    // Relido ao voltar para os Ajustes: tocar na foto também troca o tamanho.
    var size by remember(refresh) { mutableStateOf(OverlayPrefs.nextStreetSize(ctx)) }
    val hasKey = remember { OverlayPrefs.streetViewKey(ctx) != null }
    val reading by NavTurns.reading.collectAsState()
    val testUntil by NextStreetTester.until.collectAsState()
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Foto da próxima rua", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Com o Waze ou o Google Maps navegando, o MApp lê a próxima rua da instrução (\"vire na R. Leme\") " +
                        "e mostra a foto dela no canto de cima, à direita, assim que a navegação mostra a próxima rua, com o " +
                        "mesmo ângulo da foto do Card — para ver antes se é asfalto " +
                        "ou terra. Toque na foto para trocar o tamanho, arraste para mudar de lugar (fica salvo), segure " +
                        "para fechar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.TextDim,
                )
            }
            Switch(
                checked = on,
                onCheckedChange = {
                    on = it
                    OverlayPrefs.setNextStreetOn(ctx, it)
                },
            )
        }
        if (on) {
            Spacer(Modifier.height(10.dp))
            Text("Tamanho da foto", style = MaterialTheme.typography.titleSmall, color = MappColors.Text)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NextStreetSize.entries.forEach { s ->
                    FilterChip(
                        selected = s == size,
                        onClick = {
                            size = s
                            OverlayPrefs.setNextStreetSize(ctx, s)
                        },
                        label = { Text("${s.label} ${s.percent}") },
                    )
                }
            }
            Text(
                "% da largura da tela. Onde você soltar a foto depois de arrastar fica salvo para as próximas.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
            TextButton(
                onClick = {
                    OverlayPrefs.clearNextStreetPosition(ctx)
                    Toast.makeText(ctx, "A foto volta para o canto de cima, à direita", Toast.LENGTH_SHORT).show()
                },
            ) { Text("Voltar a foto para o canto") }
            if (!hasKey) {
                IconText(
                    "⚠️ Precisa da chave do Google: cole em Card → Card de corridas → Fotos da rua.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.Warn,
                )
            } else {
                Text(
                    "Cada foto conta no limite de fotos da rua do mês, o mesmo das fotos do Card. Só com o copiloto ligado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.TextDim,
                )
                // Ritmo do mês (pedido do dono, 11/12/2026): a mesma estimativa do pop-up que pergunta se mantém.
                val pace = remember(refresh) { PhotoAlert.forecasts(ctx) }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (pace.isEmpty()) {
                        "Ritmo do mês: ainda poucas fotos para estimar quando acaba."
                    } else {
                        "Ritmo do mês:\n" + pace.joinToString("\n") { PhotoPace.line(it) } +
                            "\nA cada 250 fotos o MApp refaz a conta e, se for acabar antes do fim do mês, pergunta se você quer manter esta foto."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (pace.any { it.beforeMonthEnd }) MappColors.Warn else MappColors.TextDim,
                )
            }
        }
        if (on || testUntil > 0L) {
            reading?.let { r ->
                Spacer(Modifier.height(4.dp))
                Text(nextStreetStatus(r), style = MaterialTheme.typography.bodySmall, color = MappColors.TextDim)
            }
        }
        Spacer(Modifier.height(10.dp))
        NextStreetTestRow(testUntil)
    }
}

/**
 * **Teste** da foto da próxima rua (pedido do dono, 09/12/2026; `overlay/NextStreetTester`): por 5 min o MApp lê
 * o Google Maps sem copiloto nem jornada e a foto aparece assim que a manobra é lida, sem precisar andar. O botão
 * pega a posição (com o MApp aberto o GPS responde), liga o teste e abre o Google Maps.
 */
@Composable
private fun NextStreetTestRow(until: Long) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var starting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(until) {
        while (until > 0L) {
            now = System.currentTimeMillis()
            if (now >= until) break
            delay(1_000L)
        }
    }
    val left = NavTurns.testLeft(now, until)
    if (left == null) {
        OutlinedButton(
            enabled = !starting,
            onClick = {
                starting = true
                problem = null
                scope.launch {
                    val here = LocationProvider.get(ctx).current(timeoutMs = 4_000L, precise = true)
                    val why = NextStreetTester.start(ctx, here)
                    now = System.currentTimeMillis()
                    starting = false
                    problem = why ?: openNavApp(ctx, NavApp.GOOGLE_MAPS)
                }
            },
        ) { Text(if (starting) "Pegando a localização…" else "Testar com o Google Maps") }
        Text(
            "Por ${NavTurns.TEST_MS / 60_000} min o MApp lê a tela do Google Maps mesmo sem copiloto e sem jornada, e a " +
                "foto aparece assim que a próxima manobra for lida — não precisa andar (parado, mostra a rua da " +
                "instrução pelo nome, perto de você). Funciona também com o Waze.",
            style = MaterialTheme.typography.bodySmall,
            color = MappColors.TextDim,
        )
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Teste ligado · faltam $left", style = MaterialTheme.typography.titleSmall, color = MappColors.Green)
                Text(
                    "Abra uma rota no Google Maps: a foto aparece no canto de cima, à direita (com 🧪). Volte aqui " +
                        "para ver a última leitura; o que aconteceu também fica no Registro.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.TextDim,
                )
            }
            TextButton(onClick = { NextStreetTester.stop(ctx) }) { Text("Parar") }
        }
        TextButton(onClick = { problem = openNavApp(ctx, NavApp.GOOGLE_MAPS) }) { Text("Abrir o Google Maps") }
    }
    problem?.let {
        IconText("⚠️ $it", style = MaterialTheme.typography.bodySmall, color = MappColors.Warn)
    }
}

/** Abre o app de navegação [app]; devolve o problema (não instalado) ou null. */
private fun openNavApp(ctx: Context, app: NavApp): String? {
    val intent = ctx.packageManager.getLaunchIntentForPackage(app.packageName)
        ?: return "${app.label} não está instalado. O teste continua: abra o Waze com uma rota."
    return try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    } catch (e: Exception) {
        "Não consegui abrir o ${app.label}: abra ele à mão."
    }
}

/** Última leitura da navegação, para o motorista conferir: "Última leitura (20:15): Google Maps · ↱ R. Leme · 450 m". */
private fun nextStreetStatus(r: NavReading): String {
    val at = clockOf(r.at)
    val app = r.app ?: return "Última leitura ($at): nenhum app de navegação na frente."
    val i = r.instruction ?: return "Última leitura ($at): ${app.label} na frente, sem manobra lida."
    return "Última leitura ($at): ${app.label} · ${i.label} (pelo ${r.source?.label ?: "texto"})."
}

/**
 * Atraso da navegação ([NavHold]): liga/desliga, app que abre a rota (Waze ou Google Maps), situação dos
 * links de cada app no Android com o botão Testar (faz o Android perguntar quem abre os links), espera
 * máxima e trazer a Uber. [refresh] muda ao voltar das Configurações/da navegação.
 */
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
                IconText("🧭 Segurar a navegação", style = MaterialTheme.typography.titleMedium)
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
            IconText(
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
private fun PermRow(label: String, ok: Boolean, onFix: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconText(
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
            IconText(
                (if (ok) "✅ " else "⚠️ ") + label, Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (ok) MappColors.Text else MappColors.Warn,
            )
            if (!ok) TextButton(onClick = onOpen) { Text("Abrir", color = MappColors.Teal) }
        }
        if (!ok) {
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MappColors.TextDim)
            TextButton(onClick = onDone) { IconText("✓ Já fiz", color = MappColors.Teal) }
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
    /**
     * O que ainda falta, em palavras curtas (vazio = "✅ Tudo ativado"). [problem] = estado real do leitor
     * (`ReaderCheck`: marcado nas Configurações não basta, o Android precisa ter conectado o serviço).
     */
    fun missing(problem: ReaderProblem): List<String> = buildList {
        if (!location) add("Localização")
        if (!overlay) add("Sobrepor outros apps")
        if (problem != ReaderProblem.NONE) add("Acessibilidade")
        if (!battery) add("Bateria")
        if (autoLaunchNeeded && !autoLaunch) add("Início automático")
        if (!unusedPauseOff) add("Pausar atividade")
    }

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
