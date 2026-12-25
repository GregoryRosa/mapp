package br.com.mapp.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.core.calendar.DayEarning
import br.com.mapp.core.calendar.Holiday
import br.com.mapp.core.calendar.HolidayHistory
import br.com.mapp.core.calendar.Holidays
import br.com.mapp.core.goal.Routine
import br.com.mapp.ui.GlassSurface
import br.com.mapp.ui.MappColors
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle

private val DAY_SHAPE = RoundedCornerShape(10.dp)
private val HOLIDAY_COLOR = MappColors.Warn

/**
 * Calendário do mês (🚩 Metas e Relatórios): **folga** = dia preenchido, toque marca/desmarca ([onToggle];
 * null = só mostra); **data comemorativa** = borda âmbar, marcada sozinha; ‹ › troca o mês. Embaixo, as datas
 * comemorativas do mês com o texto de [note].
 */
@Composable
internal fun OffDaysCalendar(
    routine: Routine,
    today: LocalDate,
    onToggle: ((LocalDate) -> Unit)?,
    note: (LocalDate, Holiday) -> String? = { _, _ -> null },
) {
    var shown by remember { mutableStateOf(YearMonth.from(today)) }
    val holidays = remember(shown) { Holidays.inMonth(shown) }
    val holidayDays = remember(holidays) { holidays.map { it.first }.toSet() }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { shown = shown.minusMonths(1) }) { Text("‹") }
            Text(
                shown.month.getDisplayName(TextStyle.FULL, Format.PT_BR)
                    .replaceFirstChar { it.uppercase() } + " ${shown.year}",
                Modifier.weight(1f),
                textAlign = TextAlign.Center,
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
                    textAlign = TextAlign.Center,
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
                    if (d == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        DayCell(d, routine.isOff(d), d in holidayDays, d == today, Modifier.weight(1f), onToggle)
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(14.dp).background(MappColors.Teal, RoundedCornerShape(4.dp)))
            Text("Folga", style = MaterialTheme.typography.labelSmall, color = MappColors.TextDim)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(14.dp).border(2.dp, HOLIDAY_COLOR, RoundedCornerShape(4.dp)))
            Text("Data comemorativa", style = MaterialTheme.typography.labelSmall, color = MappColors.TextDim)
        }
        holidays.forEach { (d, h) ->
            Column(Modifier.padding(top = 6.dp)) {
                Text(
                    "${HolidayText.dayLabel(d)} · ${h.label}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = HOLIDAY_COLOR,
                )
                note(d, h)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun DayCell(
    d: LocalDate,
    off: Boolean,
    holiday: Boolean,
    isToday: Boolean,
    modifier: Modifier,
    onToggle: ((LocalDate) -> Unit)?,
) {
    Box(
        modifier
            .height(36.dp)
            .padding(2.dp)
            .clip(DAY_SHAPE)
            .background(if (off) MappColors.Teal else Color.Transparent)
            .then(if (holiday) Modifier.border(2.dp, HOLIDAY_COLOR, DAY_SHAPE) else Modifier)
            .then(if (onToggle != null) Modifier.clickable { onToggle(d) } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            d.dayOfMonth.toString(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
            color = when {
                off -> MappColors.Navy
                isToday -> MappColors.Teal
                else -> MappColors.Text
            },
        )
    }
}

/**
 * Relatórios → calendário (pedido do dono, 25/12/2026): as mesmas folgas do 🚩 Metas, as datas comemorativas
 * com o que renderam em cada ano e os avisos antes delas.
 */
@Composable
internal fun ReportsCalendar(today: LocalDate) {
    val ctx = LocalContext.current
    val routine by remember { RoutineStore.routine(ctx) }.collectAsStateWithLifecycle()
    val book by remember { HolidayAlerts.book(ctx) }.collectAsStateWithLifecycle()
    LaunchedEffect(today) { HolidayAlerts.sync(ctx) }

    SectionTitle("Calendário")
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (routine.otherJob) "Toque no dia para marcar ou tirar a folga. As datas comemorativas são marcadas sozinhas."
                else "As datas comemorativas são marcadas sozinhas. Para marcar folgas, escolha \"Uber + outro emprego\" em Metas.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
            OffDaysCalendar(
                routine,
                today,
                onToggle = if (routine.otherJob) { d -> RoutineStore.set(ctx, routine.toggle(d)) } else null,
                note = { d, h -> holidayNote(book.days, d, h, today) },
            )
        }
    }
    HolidayAlertCard()
}

/** Como foi a data neste ano (se já passou e ele rodou) e nos anteriores. */
private fun holidayNote(days: Map<LocalDate, DayEarning>, d: LocalDate, h: Holiday, today: LocalDate): String {
    val stats = HolidayHistory.stats(days, h, d.year, today)
    val own = HolidayHistory.year(days, d)
    val lines = listOfNotNull(own) + stats.years
    return when {
        lines.isNotEmpty() -> lines.joinToString("\n") { HolidayText.yearLine(it) }
        d < today -> "Sem ganhos registrados nesse dia"
        else -> "Ainda sem ganhos seus nessa data em anos anteriores"
    }
}

/** Avisos das datas comemorativas: na véspera e/ou no dia, cada um com a sua hora. */
@Composable
private fun HolidayAlertCard() {
    val ctx = LocalContext.current
    val config by remember { HolidayAlerts.config(ctx) }.collectAsStateWithLifecycle()
    var blocked by remember { mutableStateOf(!HolidayAlerts.canNotify(ctx)) }
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Avisar datas comemorativas", style = MaterialTheme.typography.titleSmall)
            Text(
                "Notificação com o lucro médio da data nos anos anteriores e quanto fica acima ou abaixo dos seus " +
                    "dias comuns. Chega com o MApp fechado. Lucro aqui = bruto − desgaste dos km, antes dos custos fixos.",
                style = MaterialTheme.typography.bodySmall,
                color = MappColors.TextDim,
            )
            AlertRow(
                "1 dia antes", config.dayBefore, config.dayBeforeHour,
                onOn = { HolidayAlerts.setConfig(ctx, config.copy(dayBefore = it)) },
                onHour = { HolidayAlerts.setConfig(ctx, config.copy(dayBeforeHour = it)) },
            )
            AlertRow(
                "No próprio dia", config.sameDay, config.sameDayHour,
                onOn = { HolidayAlerts.setConfig(ctx, config.copy(sameDay = it)) },
                onHour = { HolidayAlerts.setConfig(ctx, config.copy(sameDayHour = it)) },
            )
            if (blocked) {
                Text(
                    "As notificações do MApp estão desligadas. Ative em Ajustes → Permissões.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MappColors.Warn,
                )
            }
            OutlinedButton(onClick = { blocked = !HolidayAlerts.test(ctx) }) { Text("Testar aviso") }
        }
    }
}

@Composable
private fun AlertRow(label: String, on: Boolean, hour: Int, onOn: (Boolean) -> Unit, onHour: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(enabled = on, onClick = { onHour((hour + 23) % 24) }) { Text("−") }
        Text(
            "%02dh".format(hour),
            style = MaterialTheme.typography.bodyMedium,
            color = if (on) MappColors.Text else MappColors.TextDim,
        )
        TextButton(enabled = on, onClick = { onHour((hour + 1) % 24) }) { Text("+") }
        Switch(checked = on, onCheckedChange = onOn)
    }
}
