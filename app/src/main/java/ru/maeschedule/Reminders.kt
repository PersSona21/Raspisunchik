package ru.maeschedule

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.Instant
import java.util.concurrent.Executors

private const val ACTION_REMIND = "ru.maeschedule.REMIND"
private const val CHANNEL = "classes"

internal class Reminders(private val context: Context, private val repository: ScheduleRepository) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun createChannel() {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Напоминания о парах", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    fun notificationsAllowed(): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun exactAllowed(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    @Synchronized
    fun reschedule() {
        alarms.cancel(alarmIntent())
        val settings = repository.settings()
        if (settings.minutes == 0 || !notificationsAllowed()) return
        val group = settings.group ?: return
        val lessons = repository.cachedSchedule(settings.server, group)?.data.orEmpty()
        val reminder = nextReminder(lessons, settings.minutes, Instant.now()) ?: return
        val intent = alarmIntent(reminder, settings)
        val at = reminder.at.toEpochMilli()
        try {
            if (exactAllowed()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    @Synchronized
    fun deliver(intent: Intent) {
        val settings = repository.settings()
        val begins = intent.getLongExtra("starts", 0)
        val current = settings.minutes > 0 && settings.server == intent.getStringExtra("server") &&
            settings.group == intent.getStringExtra("group") && settings.minutes == intent.getIntExtra("minutes", 0)
        if (current && begins > System.currentTimeMillis() && notificationsAllowed()) {
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val detail = intent.getStringExtra("body").orEmpty()
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_schedule)
                .setContentTitle(intent.getStringExtra("title"))
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                notifications.notify(begins.hashCode(), notification)
            } catch (_: SecurityException) {
                // Пользователь мог отозвать разрешение после проверки.
            }
        }
        reschedule()
    }

    private fun alarmIntent(reminder: Reminder? = null, settings: Settings? = null): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_REMIND)
        if (reminder != null && settings != null) {
            intent.putExtra("starts", reminder.starts.toEpochMilli())
                .putExtra("server", settings.server)
                .putExtra("group", settings.group)
                .putExtra("minutes", settings.minutes)
                .putExtra("title", reminder.title)
                .putExtra("body", reminder.body)
        }
        return PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

internal data class Reminder(val at: Instant, val starts: Instant, val title: String, val body: String)

internal fun reminderIntervalMinutes(hours: String, minutes: String): Int? {
    val wholeHours = hours.ifBlank { "0" }.toIntOrNull()?.takeIf { it in 0..24 } ?: return null
    val additionalMinutes = minutes.ifBlank { "0" }.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    return (wholeHours * 60 + additionalMinutes).takeIf { it in 1..1440 }
}

internal fun formatReminderInterval(minutes: Int): String = buildList {
    if (minutes >= 60) add("${minutes / 60} ч")
    if (minutes % 60 > 0) add("${minutes % 60} мин")
}.joinToString(" ")

internal fun nextReminder(lessons: List<Lesson>, minutes: Int, now: Instant): Reminder? {
    if (minutes <= 0) return null
    val start = lessons.map { it.date.atTime(it.start).atZone(MOSCOW).toInstant() }
        .filter { it.minusSeconds(minutes * 60L).isAfter(now) }
        .minOrNull() ?: return null
    val simultaneous = lessons.filter { it.date.atTime(it.start).atZone(MOSCOW).toInstant() == start }
    val title = simultaneous.map(Lesson::name).distinct().joinToString(" / ")
    val rooms = simultaneous.flatMap(Lesson::rooms).distinct().joinToString(", ")
    val body = listOf(displayTime.format(start.atZone(MOSCOW)), rooms)
        .filter(String::isNotBlank).joinToString(" · ")
    return Reminder(start.minusSeconds(minutes * 60L), start, title, body)
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        executor.execute {
            try {
                val reminders = (context.applicationContext as ScheduleApplication).reminders
                reminders.createChannel()
                if (intent.action == ACTION_REMIND) reminders.deliver(intent) else reminders.reschedule()
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val executor = Executors.newSingleThreadExecutor()
    }
}
