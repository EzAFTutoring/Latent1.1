package com.pierre.lapse.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.data.Stats
import com.pierre.lapse.media.formatDuration
import com.pierre.lapse.ui.SectionCard
import com.pierre.lapse.ui.theme.Accent
import com.pierre.lapse.ui.theme.OnAccent
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

@Composable
fun StatsScreen() {
    val sessions by SessionStore.sessions.collectAsState()
    val settings by AppSettings.state.collectAsState()

    val streak = remember(sessions) { Stats.currentStreak(sessions) }
    val longestStreak = remember(sessions) { Stats.longestStreak(sessions) }
    val week = remember(sessions) { Stats.lastNDays(sessions, 7) }
    val heat = remember(sessions) { Stats.heatmap(sessions) }
    val cumulative = remember(sessions) { Stats.cumulative(sessions, 30) }
    val byDay = remember(sessions) { Stats.focusByDay(sessions) }
    val tags = remember(sessions) { Stats.byTag(sessions) }
    val total = remember(sessions) { Stats.totalFocus(sessions) }
    val longest = remember(sessions) { Stats.longestSession(sessions) }
    val mom = remember(sessions) { Stats.monthOverMonth(sessions) }
    val todayMs = byDay[LocalDate.now()] ?: 0L

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Progress",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(top = 12.dp),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigStat("$streak", if (streak == 1) "day streak" else "days in a row", Modifier.weight(1f))
            BigStat("$longestStreak", "longest streak", Modifier.weight(1f))
        }

        SectionCard("Today") {
            Column {
                val goal = settings.dailyGoalMin * 60_000f
                Text(
                    "${formatDuration(todayMs)} of ${formatDuration((goal).toLong())}",
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { if (goal > 0f) (todayMs / goal).coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SectionCard("Last 7 days") { WeekBars(week) }

        SectionCard("Profile") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniStat(formatDuration(total), "total focus", Modifier.weight(1f))
                    MiniStat("${sessions.size}", "sessions", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniStat(formatDuration(longest), "longest session", Modifier.weight(1f))
                    MiniStat(
                        if (sessions.isEmpty()) "0m" else formatDuration(total / sessions.size),
                        "average session",
                        Modifier.weight(1f),
                    )
                }
                Text(
                    when {
                        mom == null -> "Not enough history yet to compare months."
                        mom >= 0 -> "Up $mom% on last month"
                        else -> "Down ${-mom}% on last month"
                    },
                    color = if (mom != null && mom >= 0) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        SectionCard("When you focus") { Heatmap(heat) }

        SectionCard("Calendar") { MonthCalendar(byDay) }

        SectionCard("Total focus, last 30 days") { CumulativeChart(cumulative) }

        if (tags.isNotEmpty()) {
            SectionCard("By tag") { TagBars(tags) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun BigStat(value: String, label: String, modifier: Modifier) {
    Column(modifier.padding(vertical = 8.dp)) {
        Text(value, fontSize = 44.sp, fontWeight = FontWeight.Thin)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MiniStat(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun WeekBars(days: List<Pair<LocalDate, Long>>) {
    val max = (days.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(60_000L)
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .height(140.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            days.forEach { (_, ms) ->
                Canvas(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                ) {
                    drawRoundRect(track, size = size, cornerRadius = CornerRadius(12f, 12f))
                    val h = size.height * (ms.toFloat() / max)
                    if (h > 0f) {
                        drawRoundRect(
                            Accent,
                            topLeft = Offset(0f, size.height - h),
                            size = Size(size.width, h),
                            cornerRadius = CornerRadius(12f, 12f),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            days.forEach { (d, ms) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        d.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (ms >= 3_600_000) "${ms / 3_600_000}h" else "${ms / 60_000}m",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun Heatmap(grid: Array<LongArray>) {
    val max = grid.maxOf { row -> row.max() }.coerceAtLeast(1L)
    val empty = MaterialTheme.colorScheme.surfaceVariant
    val labels = listOf("M", "T", "W", "T", "F", "S", "S")
    Column {
        grid.forEachIndexed { r, row ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    labels[r],
                    modifier = Modifier.width(18.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Canvas(
                    Modifier
                        .weight(1f)
                        .height(14.dp)
                ) {
                    val cell = size.width / 24f
                    row.forEachIndexed { hIdx, v ->
                        val a = (v.toFloat() / max)
                        val color = if (v <= 0L) empty else Accent.copy(alpha = 0.2f + 0.8f * a)
                        drawRoundRect(
                            color,
                            topLeft = Offset(hIdx * cell + 1f, 1f),
                            size = Size(cell - 2f, size.height - 2f),
                            cornerRadius = CornerRadius(3f, 3f),
                        )
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
        }
        Row(Modifier.padding(start = 18.dp)) {
            listOf("12a", "6a", "12p", "6p").forEach {
                Text(
                    it,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MonthCalendar(byDay: Map<LocalDate, Long>) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    val first = month.atDay(1)
    val offset = first.dayOfWeek.value - 1
    val days = month.lengthOfMonth()
    val maxMs = (1..days).maxOfOrNull { byDay[month.atDay(it)] ?: 0L }?.coerceAtLeast(1L) ?: 1L
    val today = LocalDate.now()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { month = month.minusMonths(1) }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
            }
            Text(
                "${month.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${month.year}",
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold,
            )
            IconButton(onClick = { month = month.plusMonths(1) }, enabled = month < YearMonth.now()) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
            }
        }
        val cells = offset + days
        val rows = (cells + 6) / 7
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth()) {
                for (c in 0 until 7) {
                    val idx = r * 7 + c
                    val day = idx - offset + 1
                    Box(
                        Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .padding(3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (day in 1..days) {
                            val date = month.atDay(day)
                            val ms = byDay[date] ?: 0L
                            val bg = if (ms > 0) Accent.copy(alpha = 0.25f + 0.75f * (ms.toFloat() / maxMs)) else Color.Transparent
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(bg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "$day",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (date == today) FontWeight.Bold else FontWeight.Normal,
                                    color = if (ms > 0) OnAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        Text(
            "Focus this month: ${formatDuration((1..days).sumOf { byDay[month.atDay(it)] ?: 0L })}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun CumulativeChart(points: List<Pair<LocalDate, Long>>) {
    val max = (points.lastOrNull()?.second ?: 0L).coerceAtLeast(60_000L)
    val grid = MaterialTheme.colorScheme.surfaceVariant
    Column {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
        ) {
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 2f)
            if (points.size >= 2) {
                val path = Path()
                val fill = Path()
                points.forEachIndexed { i, (_, v) ->
                    val x = size.width * i / (points.size - 1)
                    val y = size.height - size.height * (v.toFloat() / max)
                    if (i == 0) {
                        path.moveTo(x, y)
                        fill.moveTo(x, size.height)
                        fill.lineTo(x, y)
                    } else {
                        path.lineTo(x, y)
                        fill.lineTo(x, y)
                    }
                }
                fill.lineTo(size.width, size.height)
                fill.close()
                drawPath(fill, Accent.copy(alpha = 0.18f))
                drawPath(path, Accent, style = Stroke(width = 5f))
            }
        }
        Text(
            "${formatDuration(points.lastOrNull()?.second ?: 0L)} in the last 30 days",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun TagBars(tags: List<Pair<String, Long>>) {
    val max = (tags.maxOfOrNull { it.second } ?: 1L).coerceAtLeast(1L)
    val track = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tags.forEach { (tag, ms) ->
            Column {
                Row {
                    Text(tag, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text(formatDuration(ms), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                ) {
                    drawRoundRect(track, size = size, cornerRadius = CornerRadius(8f, 8f))
                    drawRoundRect(
                        Accent,
                        size = Size(size.width * (ms.toFloat() / max), size.height),
                        cornerRadius = CornerRadius(8f, 8f),
                    )
                }
            }
        }
    }
}
