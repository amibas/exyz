package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.PopularScale
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val MILLIS_PER_DAY = 86_400_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PopularCalendar(period: PopularPeriod, select: (PopularPeriod) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val today = PopularPeriod.siteToday()
    val locale = LocalConfiguration.current.locales[0]
    val label = remember(period, locale) {
        val chinese = locale.language == "zh"
        val day = DateTimeFormatter.ofPattern(if (chinese) "yyyy年M月d日" else "MMM d, yyyy", locale)
        when (period.scale) {
            PopularScale.DAY -> period.date.format(day)
            PopularScale.WEEK -> {
                val short = DateTimeFormatter.ofPattern(if (chinese) "M月d日" else "MMM d", locale)
                val end = period.start.plusDays(6)
                val last = if (end.year == period.start.year) short else day
                period.start.format(day) + " – " + end.format(last)
            }
            PopularScale.MONTH -> period.date.format(DateTimeFormatter.ofPattern(if (chinese) "yyyy年M月" else "MMMM yyyy", locale))
        }
    }
    PrimaryTabRow(selectedTabIndex = period.scale.ordinal) {
        PopularScale.entries.forEach { scale ->
            val title = when (scale) {
                PopularScale.DAY -> R.string.popular_day
                PopularScale.WEEK -> R.string.popular_week
                PopularScale.MONTH -> R.string.popular_month
            }
            Tab(selected = scale == period.scale, onClick = {
                if (scale != period.scale) select(period.copy(scale = scale))
            }, text = { Text(stringResource(title)) })
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ select(period.shift(-1)) }, enabled = period.shift(-1).date.year >= 1900) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.popular_previous))
        }
        TextButton({ choosing = true }, Modifier.weight(1f)) { Text(label) }
        val next = period.shift(1)
        IconButton({ select(next.copy(date = minOf(today, next.date))) }, enabled = next.start <= today) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.popular_next))
        }
    }
    if (choosing) {
        val bounds = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.toEpochDay() * MILLIS_PER_DAY
            }
        }
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = period.date.toEpochDay() * MILLIS_PER_DAY,
            yearRange = 1900..today.year,
            selectableDates = bounds,
        )
        DatePickerDialog(
            onDismissRequest = { choosing = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { select(period.copy(date = LocalDate.ofEpochDay(it / MILLIS_PER_DAY))) }
                    choosing = false
                }, enabled = picker.selectedDateMillis != null) { Text(stringResource(R.string.popular_select)) }
            },
            dismissButton = { TextButton({ choosing = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}
