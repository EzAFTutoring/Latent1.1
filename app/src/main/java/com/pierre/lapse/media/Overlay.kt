package com.pierre.lapse.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale

/** A text or emoji sticker. Position is the centre, as a fraction of the frame; size is a fraction of the width. */
data class Sticker(
    val text: String,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val size: Float = 0.12f,
)

enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

enum class TimerStyle(val label: String) { CLASSIC("Classic"), PILL("Pill"), BOLD("Bold"), MINIMAL("Minimal") }

/** Bundled fonts (open licence): a soft serif for numbers and a typewriter mono for labels. */
object Fonts {
    var serif: Typeface = Typeface.SERIF
        private set
    var mono: Typeface = Typeface.MONOSPACE
        private set
    var monoMedium: Typeface = Typeface.MONOSPACE
        private set

    fun init(context: android.content.Context) {
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.pierre.lapse.R.font.instrument_serif_regular) }
            .getOrNull()?.let { serif = it }
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.pierre.lapse.R.font.plex_mono_regular) }
            .getOrNull()?.let { mono = it }
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.pierre.lapse.R.font.plex_mono_medium) }
            .getOrNull()?.let { monoMedium = it }
    }
}

data class OverlaySpec(
    val showTimer: Boolean = true,
    val corner: Corner = Corner.BOTTOM_LEFT,
    val style: TimerStyle = TimerStyle.CLASSIC,
    val tag: String? = null,
    val showTag: Boolean = true,
    val stickers: List<Sticker> = emptyList(),
    /** Classic style: count up with the video (true) or show the session's total (false). */
    val live: Boolean = true,
    /** Classic style: the session's total focus time, shown when [live] is false. */
    val totalMs: Long = 0L,
    /** Classic style: start and end time line, for example "11:41 AM - 8:27 PM". */
    val timeRange: String? = null,
)

fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

/** "8h 36m", "36m 12s" or "12s": readable time for the Classic overlay. */
fun formatElapsed(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

fun formatTimeRange(startMs: Long, endMs: Long): String {
    val f = java.text.SimpleDateFormat("h:mm a", Locale.getDefault())
    return "${f.format(java.util.Date(startMs))} - ${f.format(java.util.Date(endMs))}"
}

fun formatDuration(ms: Long): String {
    val totalMin = ms / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        totalMin > 0 -> "${m}m"
        else -> "${(ms / 1000).coerceAtLeast(0)}s"
    }
}

/** Draws frames and overlays. Shared by the encoder, the exporter and the on-screen editor preview. */
object OverlayRenderer {

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Draws [bmp] scaled to fill a w x h area, cropping what doesn't fit. */
    fun drawCover(canvas: Canvas, bmp: Bitmap, w: Int, h: Int) {
        val scale = maxOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (w - dw) / 2f
        val top = (h - dh) / 2f
        canvas.drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), RectF(left, top, left + dw, top + dh), bitmapPaint)
    }

    fun draw(canvas: Canvas, w: Float, h: Float, spec: OverlaySpec, focusMs: Long) {
        spec.stickers.forEach { drawSticker(canvas, w, h, it) }
        if (spec.showTimer) drawTimer(canvas, w, h, spec, focusMs)
    }

    private fun drawSticker(canvas: Canvas, w: Float, h: Float, s: Sticker) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (s.size * w).coerceAtLeast(8f)
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(textSize * 0.08f, 0f, textSize * 0.04f, Color.argb(160, 0, 0, 0))
        }
        val fm = paint.fontMetrics
        val baseline = s.y * h - (fm.ascent + fm.descent) / 2f
        canvas.drawText(s.text, s.x * w, baseline, paint)
    }

    /** Label, big serif time and a mono time range, stacked like an editorial caption. */
    private fun drawClassic(canvas: Canvas, w: Float, h: Float, spec: OverlaySpec, focusMs: Long) {
        val shadow = Color.argb(150, 0, 0, 0)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.monoMedium
            textSize = w * 0.034f
            letterSpacing = 0.28f
            color = Color.argb(235, 255, 255, 255)
            setShadowLayer(textSize * 0.3f, 0f, 0f, shadow)
        }
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.serif
            textSize = w * 0.15f
            color = Color.WHITE
            setShadowLayer(textSize * 0.08f, 0f, textSize * 0.02f, shadow)
        }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.mono
            textSize = w * 0.032f
            letterSpacing = 0.12f
            color = Color.argb(215, 255, 255, 255)
            setShadowLayer(textSize * 0.3f, 0f, 0f, shadow)
        }

        val labelText = (spec.tag?.takeIf { spec.showTag && it.isNotBlank() } ?: "Studying").uppercase(Locale.getDefault())
        val timeText = formatElapsed(if (spec.live) focusMs else spec.totalMs)
        val rangeText = spec.timeRange

        val lines = buildList {
            add(Triple(labelText, label, w * 0.012f))
            add(Triple(timeText, big, w * 0.004f))
            if (rangeText != null) add(Triple(rangeText, small, 0f))
        }
        val heights = lines.map { (_, p, gap) -> (p.fontMetrics.descent - p.fontMetrics.ascent) + gap }
        val blockH = heights.sum()
        val blockW = lines.maxOf { (t, p, _) -> p.measureText(t) }
        val margin = w * 0.06f
        val left = when (spec.corner) {
            Corner.TOP_LEFT, Corner.BOTTOM_LEFT -> margin
            else -> w - margin - blockW
        }
        var top = when (spec.corner) {
            Corner.TOP_LEFT, Corner.TOP_RIGHT -> margin
            else -> h - margin - blockH
        }
        lines.forEachIndexed { i, (t, p, _) ->
            canvas.drawText(t, left, top - p.fontMetrics.ascent, p)
            top += heights[i]
        }
    }

    private fun drawTimer(canvas: Canvas, w: Float, h: Float, spec: OverlaySpec, focusMs: Long) {
        if (spec.style == TimerStyle.CLASSIC) {
            drawClassic(canvas, w, h, spec, focusMs)
            return
        }
        val clock = formatClock(focusMs)
        val tagText = spec.tag?.takeIf { spec.showTag && it.isNotBlank() }
        val margin = w * 0.045f

        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = when (spec.style) {
                TimerStyle.CLASSIC, TimerStyle.PILL -> w * 0.065f
                TimerStyle.BOLD -> w * 0.11f
                TimerStyle.MINIMAL -> w * 0.055f
            }
            if (spec.style != TimerStyle.PILL) setShadowLayer(textSize * 0.12f, 0f, 0f, Color.argb(180, 0, 0, 0))
        }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 255, 255, 255)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = big.textSize * 0.45f
            if (spec.style != TimerStyle.PILL) setShadowLayer(textSize * 0.15f, 0f, 0f, Color.argb(180, 0, 0, 0))
        }

        val clockW = big.measureText(clock)
        val tagW = tagText?.let { small.measureText(it.uppercase(Locale.getDefault())) } ?: 0f
        val padX = if (spec.style == TimerStyle.PILL) big.textSize * 0.55f else 0f
        val padY = if (spec.style == TimerStyle.PILL) big.textSize * 0.35f else 0f
        val bigH = big.fontMetrics.let { it.descent - it.ascent }
        val smallH = if (tagText != null) small.fontMetrics.let { it.descent - it.ascent } else 0f
        val boxW = maxOf(clockW, tagW) + padX * 2
        val boxH = bigH + smallH + padY * 2

        val left = when (spec.corner) {
            Corner.TOP_LEFT, Corner.BOTTOM_LEFT -> margin
            else -> w - margin - boxW
        }
        val top = when (spec.corner) {
            Corner.TOP_LEFT, Corner.TOP_RIGHT -> margin
            else -> h - margin - boxH
        }

        if (spec.style == TimerStyle.PILL) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
            canvas.drawRoundRect(RectF(left, top, left + boxW, top + boxH), boxH * 0.3f, boxH * 0.3f, bg)
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 90, 78) }
            canvas.drawCircle(left + padX * 0.5f, top + padY + bigH * 0.5f, big.textSize * 0.12f, dot)
        }

        var y = top + padY - small.fontMetrics.ascent
        if (tagText != null) {
            canvas.drawText(tagText.uppercase(Locale.getDefault()), left + padX, y, small)
            y += small.fontMetrics.descent
        } else {
            y = top + padY
        }
        canvas.drawText(clock, left + padX, y - big.fontMetrics.ascent, big)
    }
}
