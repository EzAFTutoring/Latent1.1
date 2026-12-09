package com.pierre.lapse.focus

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pierre.lapse.MainActivity
import com.pierre.lapse.R
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.data.Stats
import java.util.Calendar

/** Daily nudge: a reminder at a set time if nothing has been logged that day. */
object Reminders {
    private const val CHANNEL = "daily_nudge"
    private const val REQUEST = 4201

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Daily nudge", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Reminds you to log a session if you haven't today"
                }
            )
        }
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQUEST, Intent(context, ReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Schedules (or cancels) the daily reminder from the current settings. */
    fun sync(context: Context) {
        val s = AppSettings.current
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        am.cancel(pi)
        if (!s.reminderEnabled) return
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, s.reminderHour)
            set(Calendar.MINUTE, s.reminderMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, cal.timeInMillis, AlarmManager.INTERVAL_DAY, pi)
    }

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun showNudge(context: Context) {
        SessionStore.init(context)
        AppSettings.init(context)
        val sessions = SessionStore.sessions.value
        if (Stats.loggedToday(sessions)) return
        if (!canNotify(context)) return
        ensureChannel(context)
        val streak = Stats.currentStreak(sessions)
        val text = if (streak > 0) "Your $streak-day streak ends at midnight. Log a session to keep it."
        else "Nothing logged today yet. Start a quick session?"
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Time to Lapse")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(REQUEST, n)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the post.
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Reminders.showNudge(context)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            AppSettings.init(context)
            Reminders.sync(context)
        }
    }
}
