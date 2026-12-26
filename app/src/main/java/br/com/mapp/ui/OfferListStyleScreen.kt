@file:OptIn(ExperimentalLayoutApi::class)

package br.com.mapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.MappApp
import br.com.mapp.core.card.AddressItem
import br.com.mapp.core.card.OfferListAddress
import br.com.mapp.core.card.OfferListItem
import br.com.mapp.core.card.OfferListLayout
import br.com.mapp.core.card.OfferListLine
import br.com.mapp.core.engine.OfferEvaluator
import br.com.mapp.core.model.FilterProfile
import br.com.mapp.core.model.VehicleCostConfig
import br.com.mapp.core.repo.OfferRecord
import br.com.mapp.finance.BackTopBar
import br.com.mapp.finance.OfferCard
import br.com.mapp.overlay.OverlayPrefs

/**
 * Ofertas → ⚙ (pedido do dono, 26/12/2026): o que aparece em cada oferta da lista — linhas 1, 2 e 3 (tocar
 * ou segurar e arrastar, como no menu Card) e os endereços 1 (coleta) e 2 (destino). Prévia com a última
 * oferta gravada. Salva na hora.
 */
@Composable
fun OfferListStyleScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var layout by remember { mutableStateOf(OverlayPrefs.offerListLayout(ctx)) }
    var selected by remember { mutableStateOf<Any?>(null) }
    val slotBounds = remember { mutableStateMapOf<Slot, Rect>() }
    val chipOrigins = remember { mutableStateMapOf<Any, Offset>() }
    var availableBounds by remember { mutableStateOf(Rect.Zero) }
    var rootOffset by remember { mutableStateOf(Offset.Zero) }
    val ctl = remember { DragController() }

    val recent by remember { MappApp.repos.offers.recent(1) }.collectAsStateWithLifecycle(emptyList())
    val sample = remember {
        val raw = CARD_SAMPLES.first().second.copy(category = "UberX")
        OfferRecord(0, OfferEvaluator.evaluate(raw, FilterProfile(), VehicleCostConfig()), true)
    }
    // Sempre "aceita" na prévia, para a tag aparecer.
    val preview = remember(recent) { (recent.firstOrNull() ?: sample).copy(accepted = true) }

    fun update(l: OfferListLayout) {
        layout = l
        OverlayPrefs.setOfferListLayout(ctx, l)
    }
    fun slotAt(pos: Offset): Slot? = slotBounds.entries.firstOrNull { it.value.contains(pos) }?.key
    ctl.onDrop = { d ->
        val item = d.item as OfferListItem
        val target = slotAt(d.pos)
        when {
            target != null -> update(layout.place(item, target.line as OfferListLine, target.index))
            d.from != null && availableBounds.contains(d.pos) -> update(layout.remove(item))
        }
        selected = null
    }
    fun tapSlot(slot: Slot) {
        val line = slot.line as OfferListLine
        val sel = selected as? OfferListItem
        val occupant = layout.line(line).getOrNull(slot.index)
        if (sel != null) {
            update(layout.place(sel, line, slot.index))
            selected = null
        } else if (occupant != null) {
            update(layout.remove(occupant))
        }
    }

    Scaffold(topBar = { BackTopBar("Lista de ofertas", onBack) }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).onGloballyPositioned { rootOffset = it.positionInRoot() }) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OfferCard(preview, layout, onToggleAccepted = null)
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Toque num item disponível e depois num espaço. Toque num item colocado para tirar. " +
                            "Ou segure e arraste para mover ou trocar de lugar. Linha vazia não aparece.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OfferListLine.entries.forEach { line ->
                        SlotRow(
                            line = line,
                            title = line.label,
                            slots = line.slots,
                            items = layout.line(line),
                            labelOf = { (it as OfferListItem).label },
                            ctl = ctl,
                            slotBounds = slotBounds,
                            hasSelection = selected != null,
                            slotAt = ::slotAt,
                            onTap = ::tapSlot,
                            boxHeight = 76.dp,
                        )
                    }
                    AvailableCard(
                        items = layout.available,
                        labelOf = { (it as OfferListItem).label },
                        selected = selected,
                        onSelect = { selected = if (selected == it) null else it },
                        emptyText = "Todos os itens já estão na lista.",
                        ctl = ctl,
                        chipOrigins = chipOrigins,
                        onBounds = { availableBounds = it },
                    )
                    GlassSurface(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OfferListAddress.entries.forEach { which ->
                                Text(which.label, fontWeight = FontWeight.SemiBold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AddressItem.entries.forEach { item ->
                                        FilterChip(
                                            selected = item in layout.address(which),
                                            onClick = { update(layout.toggleAddress(which, item)) },
                                            label = { Text(addressLabel(item)) },
                                        )
                                    }
                                }
                            }
                            Text(
                                "Distância e tempo: na coleta são os da busca, no destino os da viagem. Tudo desligado = a linha " +
                                    "não aparece (tocar na oferta ainda mostra os dois endereços inteiros).",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    TextButton(
                        onClick = { update(OfferListLayout.DEFAULT); selected = null },
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) { IconText("↺ Restaurar padrão") }
                }
            }
            DragGhost(ctl, rootOffset)
        }
    }
}

private fun addressLabel(item: AddressItem): String = when (item) {
    AddressItem.ADDRESS -> "Endereço"
    AddressItem.DISTANCE -> "Distância"
    AddressItem.TIME -> "Tempo"
}
