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
 * One check a day at about 4:00 (plan 4.6; inexact, so it costs no battery),
 * posting a notification for each paper on a reminder day, and once a month a
 * "check challans" reminder. Before 7:00 they arrive without sound. A tap opens
 * the Papers page. Scheduled again after a restart. Nothing leaves the device.
 */
object Reminders {
    private const val CHANNEL = "papers"
    private const val QUIET_CHANNEL = "papers_quiet"
    private const val REQUEST = 42
    private const val STATE = "reminders"

    /** Extra on the notification's intent: the screen to open. */
    const val OPEN = "kite_open"

    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val now = LocalDateTime.now()
        var first = now.toLocalDate().atTime(CarPapers.CHECK_HOUR, 0)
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
        val state = context.getSharedPreferences(STATE, Context.MODE_PRIVATE)
        val lastNudge = state.getString("challan", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val plate = Drive.profile.plate ?: runCatching { carPlate(context) }.getOrNull()
        val setUp = plate != null || PapersStore.dates.values.any { it != null }
        val challan = CarPapers.challanNudgeToday(today, lastNudge, setUp)
        if ((due.isEmpty() && !challan) || !canNotify(context)) return 0
        val nm = context.getSystemService(NotificationManager::class.java) ?: return 0
        val quiet = LocalDateTime.now().hour < CarPapers.QUIET_UNTIL_HOUR
        val channel = if (quiet) QUIET_CHANNEL else CHANNEL
        nm.createNotificationChannel(
            if (quiet) NotificationChannel(QUIET_CHANNEL, "Car papers (early morning, no sound)", NotificationManager.IMPORTANCE_LOW)
            else NotificationChannel(CHANNEL, "Car papers", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).putExtra(OPEN, "PAPERS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        for (d in due) {
            val n = android.app.Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_app)
                .setContentTitle("${d.kind.label}: ${CarPapers.text(d.daysLeft)}")
                .setContentText(if ((d.daysLeft ?: 0) < 0) "Renew it, then update the date in ${context.getString(R.string.app_name)}." else "Due on ${d.due}.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(1000 + d.kind.ordinal, n)
        }
        if (challan) {
            val n = android.app.Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_app)
                .setContentTitle("Monthly check: traffic fines")
                .setContentText(if (plate != null) "Open e-Challan in Papers; $plate is copied for you to paste." else "Open e-Challan in Papers to check for fines.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(1999, n)
            state.edit().putString("challan", today.toString()).apply()
        }
        AppLog.i("papers", "Reminded (${if (quiet) "quiet" else "with sound"}): " + due.joinToString { "${it.kind.label} ${CarPapers.text(it.daysLeft)}" } + if (challan) " + challan check" else "")
        return due.size + if (challan) 1 else 0
    }

    /** The plate from the saved car profile, read straight from disk (the receiver may run before the app starts). */
    private fun carPlate(context: Context): String? {
        val f = java.io.File(context.applicationContext.filesDir, "car_profile.json")
        if (!f.exists()) return null
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(f.readText()) as? kotlinx.serialization.json.JsonObject ?: return null
        return (obj["plate"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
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
