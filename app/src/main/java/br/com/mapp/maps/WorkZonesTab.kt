@file:OptIn(ExperimentalMaterial3Api::class)

package br.com.mapp.maps

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.core.model.GeoPoint
import br.com.mapp.core.model.Zone
import br.com.mapp.core.model.ZoneType
import br.com.mapp.core.zone.WorkHours
import br.com.mapp.core.zone.WorkZone
import br.com.mapp.core.zone.WorkZones
import br.com.mapp.ui.MappColors
import kotlinx.coroutines.launch
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.util.GeoPoint as OsmGeoPoint

/**
 * Aba **Zonas de atuação** (pedido do dono, 13/12/2026): desenhe onde quer terminar as corridas e,
 * se quiser, a faixa de horário de cada zona. Com alguma zona ligada, o Card só fica verde se o
 * destino cair dentro de uma delas e a chegada prevista estiver no horário dela; fora = vermelho
 * (regra em `core/zone/WorkZones`, aplicada no `OfferPipeline`). Salvas no aparelho ([WorkZoneStore]).
 */
@Composable
internal fun WorkZonesTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val zones by remember { WorkZoneStore.zones(ctx) }.collectAsStateWithLifecycle()

    val drawing = remember { mutableStateOf(false) }
    val vertices = remember { mutableStateListOf<GeoPoint>() }
    var current by remember { mutableStateOf<GeoPoint?>(null) }
    var showSave by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<WorkZone?>(null) }
    var toDelete by remember { mutableStateOf<WorkZone?>(null) }

    val mapView = remember {
        MapViews.create(ctx, interactive = true).apply { setDestroyMode(false) }
    }
    // Sempre por cima: só consome toques no modo desenho.
    val tapOverlay = remember {
        MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: OsmGeoPoint?): Boolean {
                if (!drawing.value || p == null) return false
                vertices.add(p.toCore())
                return true
            }

            override fun longPressHelper(p: OsmGeoPoint?): Boolean = false
        })
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(mapView) {
        onDispose { mapView.onDetach() }
    }

    LaunchedEffect(Unit) {
        val saved = WorkZoneStore.zones(ctx).value
        if (saved.isNotEmpty()) {
            MapViews.frame(mapView, saved.flatMap { it.polygon })
        }
        val here = LocationProvider.get(ctx).current()
        current = here
        if (saved.isEmpty() && here != null) MapViews.centerOn(mapView, here)
    }

    fun resetDrawing() {
        drawing.value = false
        vertices.clear()
    }

    val activeCount = WorkZones.active(zones).size

    Column(Modifier.fillMaxSize()) {
        Text(
            if (activeCount == 0) {
                "Desenhe onde você quer terminar as corridas. Com uma zona ligada, o Card só fica verde " +
                    "se o destino cair dentro dela, no horário dela — fora, fica vermelho."
            } else {
                "$activeCount zona(s) ligada(s): Card verde só com o destino dentro de uma delas e no " +
                    "horário dela. Destino fora ou chegada fora do horário = vermelho."
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MappColors.TextDim,
        )
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
            AndroidView(
                factory = { mapView },
                modifier = Modifier.fillMaxSize(),
                update = { map -> renderWorkZones(map, zones, vertices.toList(), current, tapOverlay) },
            )
            if (drawing.value) {
                Surface(
                    modifier = Modifier.align(Alignment.TopCenter).padding(8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    tonalElevation = 4.dp,
                ) {
                    Text(
                        "Toque no mapa para marcar os cantos da zona (${vertices.size} ponto(s))",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            SmallFloatingActionButton(
                onClick = {
                    scope.launch {
                        val here = LocationProvider.get(ctx).current()
                        if (here != null) {
                            current = here
                            MapViews.centerOn(mapView, here, zoom = mapView.zoomLevelDouble.coerceAtLeast(MapViews.CITY_ZOOM))
                        }
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
            ) {
                Icon(Icons.Filled.LocationOn, contentDescription = "Minha posição")
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .background(MappColors.Navy)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (drawing.value) {
                val canUndo = vertices.isNotEmpty()
                OutlinedButton(
                    onClick = { if (vertices.isNotEmpty()) vertices.removeAt(vertices.lastIndex) },
                    enabled = canUndo,
                    colors = editorOutlinedColors(),
                    border = editorBorder(canUndo),
                ) { Text("Desfazer") }
                OutlinedButton(
                    onClick = { resetDrawing() },
                    colors = editorOutlinedColors(),
                    border = editorBorder(true),
                ) { Text("Cancelar") }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { showSave = true },
                    enabled = vertices.size >= 3,
                    colors = editorPrimaryColors(),
                ) { Text("Salvar") }
            } else {
                Button(onClick = { resetDrawing(); drawing.value = true }, colors = editorPrimaryColors()) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Desenhar zona de atuação")
                }
            }
        }

        HorizontalDivider()
        Text(
            "Zonas de atuação (${zones.size})",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MappColors.Teal,
        )
        // Altura fixa de 3 linhas, como em Minhas zonas: o mapa não encolhe conforme as zonas aumentam.
        val density = LocalDensity.current
        var rowPx by remember { mutableIntStateOf(0) }
        val rowHeight = if (rowPx > 0) {
            with(density) { rowPx.toDp() }
        } else {
            maxOf(MIN_ROW_HEIGHT, (44f * density.fontScale + 16f).dp)
        }
        val measureRow = Modifier.onSizeChanged { if (it.height > rowPx) rowPx = it.height }
        Box(Modifier.fillMaxWidth().height(rowHeight * VISIBLE_ROWS)) {
            if (zones.isEmpty()) {
                EmptyListText("Nenhuma zona de atuação. Sem nenhuma, o Card segue o semáforo de sempre.")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(zones, key = { it.id }) { zone ->
                        ListItem(
                            modifier = measureRow.clickable { MapViews.frame(mapView, zone.polygon) },
                            leadingContent = { ColorDot(dotColor(zone)) },
                            headlineContent = { OneLine(zone.name) },
                            supportingContent = {
                                OneLine(zone.hoursLabel + if (zone.enabled) "" else " · desligada")
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(
                                        checked = zone.enabled,
                                        onCheckedChange = { WorkZoneStore.setEnabled(ctx, zone.id, it) },
                                    )
                                    IconButton(onClick = { editing = zone }) {
                                        Icon(Icons.Filled.Edit, contentDescription = "Editar nome e horário")
                                    }
                                    IconButton(onClick = { toDelete = zone }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Excluir")
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showSave) {
        WorkZoneDialog(
            title = "Salvar zona de atuação",
            initialName = "",
            initialHours = null,
            onDismiss = { showSave = false },
            onConfirm = { name, hours ->
                val polygon = vertices.toList()
                showSave = false
                resetDrawing()
                WorkZoneStore.save(ctx, WorkZone(id = System.currentTimeMillis(), name = name, polygon = polygon, hours = hours))
            },
        )
    }

    editing?.let { zone ->
        WorkZoneDialog(
            title = "Editar zona de atuação",
            initialName = zone.name,
            initialHours = zone.hours,
            onDismiss = { editing = null },
            onConfirm = { name, hours ->
                editing = null
                WorkZoneStore.save(ctx, zone.copy(name = name, hours = hours))
            },
        )
    }

    toDelete?.let { zone ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Excluir zona de atuação?") },
            text = { Text("A zona \"${zone.name}\" será removida.") },
            confirmButton = {
                TextButton(onClick = {
                    toDelete = null
                    WorkZoneStore.remove(ctx, zone.id)
                }) { Text("Excluir") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar") } },
        )
    }
}

/** Nome + faixa de horário (desligada = dia todo). Hora de início e de fim pelo relógio do Material. */
@Composable
private fun WorkZoneDialog(
    title: String,
    initialName: String,
    initialHours: WorkHours?,
    onDismiss: () -> Unit,
    onConfirm: (name: String, hours: WorkHours?) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var limited by remember { mutableStateOf(initialHours != null && !initialHours.isAllDay) }
    var from by remember { mutableIntStateOf(initialHours?.from ?: DEFAULT_FROM) }
    var to by remember { mutableIntStateOf(initialHours?.to ?: DEFAULT_TO) }
    /** Qual hora o relógio está editando: 0 = nenhuma, 1 = início, 2 = fim. */
    var picking by remember { mutableIntStateOf(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(WorkZones.MAX_NAME) },
                    label = { Text("Nome") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Só numa faixa de horário", Modifier.weight(1f))
                    Switch(checked = limited, onCheckedChange = { limited = it })
                }
                if (limited) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { picking = 1 }, modifier = Modifier.weight(1f)) {
                            Text("Das ${WorkHours.hhmm(from)}")
                        }
                        OutlinedButton(onClick = { picking = 2 }, modifier = Modifier.weight(1f)) {
                            Text("Até ${WorkHours.hhmm(to)}")
                        }
                    }
                    Text(
                        if (from == to) {
                            "Início e fim iguais = vale o dia todo."
                        } else {
                            "Chegando ao destino fora dessa faixa, o Card fica vermelho mesmo dentro da zona" +
                                if (from > to) " (a faixa passa da meia-noite)." else "."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MappColors.TextDim,
                    )
                } else {
                    Text(
                        "Vale o dia todo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MappColors.TextDim,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val hours = if (limited && from != to) WorkHours(from, to) else null
                    onConfirm(WorkZones.cleanName(name), hours)
                },
                enabled = name.isNotBlank(),
            ) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )

    if (picking != 0) {
        val start = if (picking == 1) from else to
        TimeDialog(
            title = if (picking == 1) "Começa às" else "Termina às",
            minuteOfDay = start,
            onDismiss = { picking = 0 },
            onConfirm = { minute ->
                if (picking == 1) from = minute else to = minute
                picking = 0
            },
        )
    }
}

@Composable
private fun TimeDialog(title: String, minuteOfDay: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = minuteOfDay / 60, initialMinute = minuteOfDay % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { TimePicker(state = state) },
        confirmButton = { TextButton(onClick = { onConfirm(state.hour * 60 + state.minute) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

private const val DEFAULT_FROM = 6 * 60
private const val DEFAULT_TO = 22 * 60

/** Ligada: verde-água translúcido; desligada: cinza. */
private const val WORK_ON = 0x5500BFA5L
private const val WORK_OFF = 0x339E9E9EL

private fun dotColor(zone: WorkZone): Int = (if (zone.enabled) WORK_ON else WORK_OFF).toInt() or 0xFF000000.toInt()

/** Zonas de atuação, prévia do desenho e posição; a camada de toques fica sempre por último. */
private fun renderWorkZones(
    map: MapView,
    zones: List<WorkZone>,
    draft: List<GeoPoint>,
    current: GeoPoint?,
    tapOverlay: MapEventsOverlay,
) {
    MapViews.clear(map)
    zones.forEach { z ->
        val shape = Zone(id = z.id, name = z.name, type = ZoneType.CUSTOM, polygon = z.polygon, colorArgb = if (z.enabled) WORK_ON else WORK_OFF)
        MapViews.addZone(map, shape)?.title = "${z.name} · ${z.hoursLabel}" + if (z.enabled) "" else " (desligada)"
    }
    MapViews.addDraft(map, draft)
    current?.let { MapViews.addCurrentPosition(map, it) }
    map.overlays.add(tapOverlay)
    map.invalidate()
}
