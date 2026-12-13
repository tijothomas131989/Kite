package app.kite.probe.trip

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.MainActivity
import app.kite.probe.R
import app.kite.probe.core.CarPapers
import app.kite.probe.core.PaperKind
import app.kite.probe.log.AppLog
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Due dates for the car's papers, kept on the device (D38). */
object PapersStore {
    private const val PREFS = "papers"

    var dates: Map<PaperKind, LocalDate?> by mutableStateOf(emptyMap())
        private set

    fun load(context: Context) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        dates = PaperKind.entries.associateWith { k -> sp.getString(k.name, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }
    }

    fun set(context: Context, kind: PaperKind, date: LocalDate?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (date == null) remove(kind.name) else putString(kind.name, date.toString())
        }.apply()
        dates = dates + (kind to date)
        AppLog.i("papers", "${kind.label}: ${date ?: "cleared"}")
        Reminders.schedule(context)
    }
}

/**
 * One check a day at about 9:00 (inexact, so it costs no battery), posting a
 * notification for each paper on a reminder day. Scheduled again after a
 * restart. Notifications only; nothing leaves the device.
 */
object Reminders {
    private const val CHANNEL = "papers"
    private const val REQUEST = 42

    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val now = LocalDateTime.now()
        var first = now.toLocalDate().atTime(9, 0)
        if (!first.isAfter(now)) first = first.plusDays(1)
        val at = first.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, at, AlarmManager.INTERVAL_DAY, pending(context))
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST, Intent(context, ReminderReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Posts today's reminders. Returns how many. */
    fun check(context: Context): Int {
        PapersStore.load(context)
        val today = LocalDate.now()
        val due = CarPapers.overview(PapersStore.dates, today).filter { it.daysLeft != null && CarPapers.remindToday(it.daysLeft) }
        if (due.isEmpty() || !canNotify(context)) return 0
        val nm = context.getSystemService(NotificationManager::class.java) ?: return 0
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Car papers", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        for (d in due) {
            val n = android.app.Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_app)
                .setContentTitle("${d.kind.label}: ${CarPapers.text(d.daysLeft)}")
                .setContentText(if ((d.daysLeft ?: 0) < 0) "Renew it, then update the date in ${context.getString(R.string.app_name)}." else "Due on ${d.due}.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(1000 + d.kind.ordinal, n)
        }
        AppLog.i("papers", "Reminded: " + due.joinToString { "${it.kind.label} ${CarPapers.text(it.daysLeft)}" })
        return due.size
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Reminders.schedule(context)
        } else {
            runCatching { Reminders.check(context) }
        }
    }
}
