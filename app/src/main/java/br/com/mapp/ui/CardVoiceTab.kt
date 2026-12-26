@file:OptIn(ExperimentalLayoutApi::class)

package br.com.mapp.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.MappApp
import br.com.mapp.core.card.CardFilters
import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.Platform
import br.com.mapp.core.model.RawOffer
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.voice.VoiceItem
import br.com.mapp.core.voice.VoiceLayout
import br.com.mapp.core.voice.VoicePhrase
import br.com.mapp.overlay.OverlayPrefs
import br.com.mapp.overlay.VoiceAnnouncer

/**
 * Submenu "Voz" do menu Card (pedido do dono, 26/12/2026): liga/desliga a voz (a mesma chave do 🔊 do "M"),
 * escolhe **o que ela fala** de cada oferta e **em que ordem**, e ouve a frase com a corrida de exemplo ou
 * com a última oferta gravada. Salva na hora; regras em `core/voice`.
 */
@Composable
internal fun CardVoiceTab() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(OverlayPrefs.isVoiceEnabled(ctx)) }
    var layout by remember { mutableStateOf(OverlayPrefs.voiceLayout(ctx)) }
    var useLast by remember { mutableStateOf(false) }
    val voice = remember { VoiceAnnouncer(ctx) }
    DisposableEffect(voice) { onDispose { voice.shutdown() } }

    val profile by remember { MappApp.repos.profiles.active() }.collectAsStateWithLifecycle(FilterProfile())
    val cost by remember { MappApp.repos.vehicle.config() }.collectAsStateWithLifecycle(VehicleCostConfig())
    val recent by remember { MappApp.repos.offers.recent(1) }.collectAsStateWithLifecycle(emptyList())
    val filters = remember { OverlayPrefs.cardFilters(ctx) }
    val sample = remember(profile, cost) { OfferEvaluator.evaluate(VOICE_SAMPLE, profile, cost) }
    val offer = recent.firstOrNull()?.evaluated?.takeIf { useLast } ?: sample
    val phrase = remember(offer, layout) {
        VoicePhrase.first(offer, layout, CardFilters.spoken(CardFilters.matching(filters, offer))).text
    }

    fun update(l: VoiceLayout) {
        layout = l
        OverlayPrefs.setVoiceLayout(ctx, l)
    }

    Column(Modifier.fillMaxSize()) {
        // Frase fixa no topo: muda junto com a lista.
        GlassSurface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (phrase.isEmpty()) "Nada para falar nesta corrida." else "“$phrase”",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !useLast, onClick = { useLast = false }, label = { Text("Exemplo") })
                        if (recent.isNotEmpty()) {
                            FilterChip(selected = useLast, onClick = { useLast = true }, label = { Text("Última oferta") })
                        }
                    }
                    Button(
                        onClick = {
                            if (!voice.say(phrase)) {
                                Toast.makeText(ctx, "Este celular está sem voz instalada (Conversão de texto em voz)", Toast.LENGTH_LONG).show()
                            }
                        },
                        enabled = phrase.isNotEmpty(),
                    ) { IconText("▶ Ouvir") }
                }
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassSurface(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Falar a oferta em voz alta", fontWeight = FontWeight.SemiBold)
                        Text("O mesmo que o botão de som no menu do \"M\".", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = on, onCheckedChange = { on = it; OverlayPrefs.setVoiceEnabled(ctx, it) })
                }
            }
            GlassSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("O que fala, nesta ordem", fontWeight = FontWeight.SemiBold)
                    if (layout.items.isEmpty()) {
                        Text("Nada escolhido: a voz fica calada.", style = MaterialTheme.typography.bodySmall)
                    }
                    layout.items.forEachIndexed { i, item ->
                        VoiceRow(
                            number = i + 1,
                            label = item.label,
                            first = i == 0,
                            last = i == layout.items.lastIndex,
                            onMove = { update(layout.move(item, it)) },
                            onRemove = { update(layout.remove(item)) },
                        )
                    }
                }
            }
            GlassSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("DISPONÍVEIS — TOQUE PARA A VOZ FALAR", style = MaterialTheme.typography.labelMedium)
                    if (layout.available.isEmpty()) {
                        Text("A voz já fala todos os itens.", style = MaterialTheme.typography.bodySmall)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        layout.available.forEach { item ->
                            FilterChip(selected = false, onClick = { update(layout.add(item)) }, label = { Text(item.label) })
                        }
                    }
                }
            }
            Text(
                "Quanto menos itens, mais rápido você ouve tudo antes de a oferta sumir. Item que a tela ainda não " +
                    "mostrou é pulado e falado depois, se for lido. Sem \"${VoiceItem.ZONES.label}\" na lista, zona perigosa " +
                    "não é avisada por voz (o Card continua mostrando).",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = { update(VoiceLayout.DEFAULT) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) { IconText("↺ Restaurar padrão") }
        }
    }
}

@Composable
private fun VoiceRow(number: Int, label: String, first: Boolean, last: Boolean, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("$number", Modifier.width(28.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Text(label, Modifier.weight(1f))
        IconButton(onClick = { onMove(-1) }, enabled = !first, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Falar antes: $label")
        }
        IconButton(onClick = { onMove(1) }, enabled = !last, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Falar depois: $label")
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.Close, contentDescription = "Não falar: $label")
        }
    }
}

/** Exemplo com tudo o que a voz sabe dizer: exclusiva, com parada e com bairro nos dois endereços. */
private val VOICE_SAMPLE = RawOffer(
    Platform.UBER, 18.43, tripKm = 7.2, tripMin = 14, pickupKm = 1.6, pickupMin = 4, passengerRating = 4.92,
    pickupAddress = "Av. Paulista, 900, Bela Vista, São Paulo", dropoffAddress = "Rua Augusta, 1200, Consolação, São Paulo",
    category = "UberX", rawText = "UberX Exclusivo", stopCount = 1,
)
