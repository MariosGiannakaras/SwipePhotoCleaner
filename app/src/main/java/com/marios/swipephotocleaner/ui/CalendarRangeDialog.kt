package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.marios.swipephotocleaner.core.CalendarRange
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun CalendarRangeDialog(
    initial: CalendarRange?,
    zone: ZoneId,
    onDismiss: () -> Unit,
    onApply: (CalendarRange) -> Unit,
    singleDay: Boolean = false
) {
    val today = LocalDate.now(zone)
    val latest = YearMonth.from(today)
    val earliest = YearMonth.of(1970, 1)
    val seed = initial?.start?.let(YearMonth::from)?.coerceIn(earliest, latest) ?: latest
    var year by rememberSaveable { mutableIntStateOf(seed.year) }
    var month by rememberSaveable { mutableIntStateOf(seed.monthValue) }
    var monthMode by rememberSaveable { mutableStateOf(!singleDay && initial == CalendarRange.month(seed)) }
    var startDay by rememberSaveable { mutableStateOf(initial?.start?.toEpochDay()) }
    var endDay by rememberSaveable { mutableStateOf(initial?.end?.toEpochDay()) }
    var choosingEnd by rememberSaveable { mutableStateOf(false) }
    var pickYear by remember { mutableStateOf(false) }
    var pickMonth by remember { mutableStateOf(false) }
    val shown = YearMonth.of(year, month).coerceIn(earliest, latest)
    fun show(value: YearMonth) {
        val bounded = value.coerceIn(earliest, latest)
        year = bounded.year; month = bounded.monthValue
    }
    val start = startDay?.let(LocalDate::ofEpochDay)
    val end = endDay?.let(LocalDate::ofEpochDay)
    val draft = if (monthMode) CalendarRange.month(shown)
        else start?.let { CalendarRange(it, end ?: it) }
    fun select(day: LocalDate) {
        if (singleDay) {
            startDay = day.toEpochDay(); endDay = day.toEpochDay(); choosingEnd = false
        } else if (choosingEnd && start != null) {
            startDay = minOf(start, day).toEpochDay()
            endDay = maxOf(start, day).toEpochDay()
            choosingEnd = false
        } else {
            startDay = day.toEpochDay(); endDay = null; choosingEnd = true
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(.94f)
            .semantics { testTagsAsResourceId = true }.testTag("calendarRangeDialog"),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (singleDay) "Choose date" else "Custom dates", style = MaterialTheme.typography.titleLarge)
                if (!singleDay) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !monthMode, onClick = { monthMode = false },
                        label = { Text("Date range") }, modifier = Modifier.testTag("dateRangeMode"))
                    FilterChip(selected = monthMode, onClick = { monthMode = true },
                        label = { Text("Full month") }, modifier = Modifier.testTag("dateMonthMode"))
                }
                Text(draft?.label() ?: "Select a start date", Modifier.testTag("dateDraftLabel"),
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(if (singleDay) "Select a date" else if (monthMode) "Choose a month" else if (choosingEnd) "Select an end date, or apply for one day" else "Select a start date",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = { show(if (monthMode) shown.minusYears(1) else shown.minusMonths(1)) },
                        enabled = if (monthMode) shown.year > earliest.year else shown > earliest) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, if (monthMode) "Previous year" else "Previous month")
                    }
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        if (!monthMode) Box {
                            TextButton(onClick = { pickMonth = true }, modifier = Modifier.testTag("dateMonthPicker"),
                                contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(shown.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
                            }
                            DropdownMenu(expanded = pickMonth, onDismissRequest = { pickMonth = false },
                                modifier = Modifier.heightIn(max = 300.dp)) {
                                Month.values().forEach { option ->
                                    val candidate = YearMonth.of(shown.year, option)
                                    CompactMenuItem(text = { Text(option.getDisplayName(TextStyle.FULL, Locale.ENGLISH)) },
                                        trailingIcon = { CompactMenuCheck(option == shown.month) },
                                        enabled = candidate <= latest && candidate >= earliest,
                                        modifier = Modifier.testTag("dateMonth:${option.value}"),
                                        onClick = { show(candidate); pickMonth = false })
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { pickYear = true }, modifier = Modifier.testTag("dateYearPicker"),
                                contentPadding = PaddingValues(horizontal = 8.dp)) { Text(shown.year.toString()) }
                            DropdownMenu(expanded = pickYear, onDismissRequest = { pickYear = false },
                                modifier = Modifier.heightIn(max = 300.dp)) {
                                (latest.year downTo earliest.year).forEach { option ->
                                    CompactMenuItem(text = { Text(option.toString()) },
                                        trailingIcon = { CompactMenuCheck(option == shown.year) },
                                        modifier = Modifier.testTag("dateYear:$option"),
                                        onClick = { show(YearMonth.of(option, shown.month)); pickYear = false })
                                }
                            }
                        }
                    }
                    IconButton(onClick = { show(if (monthMode) shown.plusYears(1) else shown.plusMonths(1)) },
                        enabled = if (monthMode) shown.year < latest.year else shown < latest) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, if (monthMode) "Next year" else "Next month")
                    }
                }
                if (monthMode) {
                    Month.values().toList().chunked(3).forEach { months ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            months.forEach { option ->
                                val candidate = YearMonth.of(shown.year, option)
                                FilterChip(selected = candidate == shown, enabled = candidate <= latest && candidate >= earliest,
                                    onClick = { show(candidate) }, modifier = Modifier.weight(1f).testTag("dateChooseMonth:${option.value}"),
                                    label = { Text(option.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)) })
                            }
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth()) {
                        listOf("M", "T", "W", "T", "F", "S", "S").forEach { label ->
                            Text(label, Modifier.weight(1f), textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    val offset = shown.atDay(1).dayOfWeek.value - 1
                    (0 until 42).chunked(7).forEach { week ->
                        Row(Modifier.fillMaxWidth()) {
                            week.forEach { index ->
                                val number = index - offset + 1
                                if (number !in 1..shown.lengthOfMonth()) Spacer(Modifier.weight(1f).height(42.dp))
                                else {
                                    val day = shown.atDay(number)
                                    val enabled = day <= today
                                    val endpoint = day == start || day == end
                                    val inside = draft?.let { day >= it.start && day <= it.end } == true
                                    val colors = MaterialTheme.colorScheme
                                    val background = if (endpoint) colors.primary else if (inside) colors.primaryContainer else Color.Transparent
                                    val foreground = if (endpoint) colors.onPrimary else if (inside) colors.onPrimaryContainer
                                        else if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .38f)
                                    Box(Modifier.weight(1f).height(42.dp).padding(2.dp).clip(CircleShape)
                                        .background(background).semantics {
                                            contentDescription = day.toString(); selected = inside
                                        }.testTag("dateCell:$day").clickable(enabled = enabled, role = Role.Button) { select(day) },
                                        contentAlignment = Alignment.Center) {
                                        Text(number.toString(), color = foreground, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(enabled = draft != null, modifier = Modifier.testTag("dateRangeApply"),
                        onClick = { draft?.let(onApply) }) { Text("Apply") }
                }
            }
        }
    }
}
