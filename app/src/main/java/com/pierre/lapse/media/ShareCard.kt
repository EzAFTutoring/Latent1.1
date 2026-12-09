package com.pierre.lapse.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.pierre.lapse.data.Session
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Renders a session as a transparent PNG sticker to drop into stories or chats. */
object ShareCard {

    fun render(context: Context, session: Session, streakDays: Int): File {
        val w = 1080
        val h = 640
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val card = RectF(40f, 40f, w - 40f, h - 40f)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                Color.rgb(10, 10, 12), Color.rgb(32, 32, 36), Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(card, 64f, 64f, bg)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.argb(60, 255, 255, 255)
        }
        c.drawRoundRect(card, 64f, 64f, border)

        val amber = Color.rgb(200, 200, 205)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = amber
            textSize = 40f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.15f
        }
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 190f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 255, 255, 255)
            textSize = 44f
        }

        val left = 110f
        c.drawText("LAPSE · FOCUS SESSION", left, 150f, label)
        c.drawText(formatDuration(session.focusMs), left, 360f, big)

        val date = SimpleDateFormat("EEE MMM d · h:mm a", Locale.getDefault()).format(Date(session.startedAt))
        val parts = buildList {
            session.tag?.let { add(it) }
            add(session.mode.label)
            if (session.mode == com.pierre.lapse.data.SessionMode.POMODORO && session.pomodoroRounds > 0) {
                add("${session.pomodoroRounds} rounds")
            }
            if (session.goalReached) add("Goal hit")
        }
        c.drawText(parts.joinToString("  ·  "), left, 450f, body)
        c.drawText(date, left, 520f, body)

        if (streakDays > 0) {
            val streak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = amber
                textSize = 64f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            c.drawText("🔥 $streakDays", w - 110f, 150f, streak)
        }

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val out = File(dir, "lapse_card_${session.id.take(8)}.png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return out
    }
}
