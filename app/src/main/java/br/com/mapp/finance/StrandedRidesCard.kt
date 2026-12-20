package br.com.mapp.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.MappApp
import br.com.mapp.core.shift.Shift
import br.com.mapp.core.shift.StrandedRide
import br.com.mapp.core.shift.StrandedRides
import br.com.mapp.overlay.ShiftTracker
import br.com.mapp.overlay.TripLog
import br.com.mapp.ui.GlassCard
import br.com.mapp.ui.IconText
import br.com.mapp.ui.MappColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * **Corrida presa numa jornada encerrada** (pedido do dono, 20/12/2026): a jornada foi encerrada com a
 * corrida em andamento e ela ficou no "1 em andamento · soma no ganho ao finalizar" para sempre. Mostra
 * cada uma com *✓ Finalizada* (entra no ganho daquela jornada) e *✕ Não aconteceu* (sai da jornada e
 * perde a marca de aceita, como o ✕ das Atividades). Sem corrida presa, não aparece.
 */
@Composable
fun StrandedRidesCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val history by remember { ShiftTracker.history(ctx) }.collectAsStateWithLifecycle()
    val stranded = remember(history) { StrandedRides.of(history) }
    if (stranded.isEmpty()) return
    var ask by remember { mutableStateOf<Pair<StrandedRide, Boolean>?>(null) }

    GlassCard(modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            IconText(
                if (stranded.size == 1) "⚠️ Corrida em aberto numa jornada encerrada"
                else "⚠️ ${stranded.size} corridas em aberto em jornadas encerradas",
                style = MaterialTheme.typography.titleSmall,
                color = MappColors.Text,
            )
            Text(
                "A jornada foi encerrada com a corrida em andamento, e ela ficou fora do ganho. Diga como terminou:",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
            stranded.forEach { ride ->
                Text(
                    "${ride.label} · ${whenText(ride.trip.atMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MappColors.Text,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { ask = ride to true }, modifier = Modifier.weight(1f)) {
                        IconText("✓ Finalizada")
                    }
                    OutlinedButton(onClick = { ask = ride to false }, modifier = Modifier.weight(1f)) {
                        Text("✕ Não aconteceu")
                    }
                }
            }
        }
    }

    ask?.let { (ride, finished) ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(if (finished) "Corrida finalizada?" else "Corrida não aconteceu?") },
            text = {
                Text(
                    if (finished) "${ride.label} entra no ganho da jornada de ${whenText(ride.trip.atMillis)}."
                    else "${ride.label} sai da jornada e da aba Aceitas (cancelada ou contada por engano).",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ask = null
                    closeStranded(ctx, ride, finished)
                }) { Text(if (finished) "Finalizada" else "Tirar") }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Voltar") } },
        )
    }
}

private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private fun closeStranded(ctx: android.content.Context, ride: StrandedRide, finished: Boolean) {
    val app = ctx.applicationContext
    ShiftTracker.closeStranded(app, ride, finished)
    TripLog.add(app, "Financeiro: corrida presa na jornada encerrada ${if (finished) "finalizada" else "tirada"} à mão (${ride.label})")
    // Bruto da jornada mudou: o rateio dos custos fixos é refeito.
    FixedCostsSync.refresh(app)
    if (finished) return
    // Fora da jornada, a oferta ainda aceita voltaria a contar como corrida solta (PeriodMath.looseOffers).
    closeScope.launch {
        runCatching {
            val at = ride.trip.atMillis
            val offers = MappApp.repos.offers.acceptedBetween(at - Shift.MATCH_AFTER_MS, at + Shift.MATCH_BEFORE_MS).first()
            StrandedRides.offerFor(ride, offers)?.let { MappApp.repos.offers.setAcceptedById(it.id, null) }
        }
    }
}

private val WHEN = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")

private fun whenText(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(WHEN)
