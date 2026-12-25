package io.github.mrhieu2598.sochitieu

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Card due-date and monthly-report notifications. The page computes the facts and
 * hands them over with Bridge.setReminders; this checks them a few times a day.
 */
object Reminders {
    private const val PREFS = "reminders"
    private const val CHANNEL = "reminders"
    private const val DAY = 86_400_000L

    fun save(ctx: Context, json: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("data", json).apply()
    }

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork(
            "reminders", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ReminderWorker>(4, TimeUnit.HOURS).build(),
        )
        wm.enqueueUniqueWork(
            "reminders-now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(2, TimeUnit.MINUTES).build(),
        )
    }

    fun canNotify(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** One notification per new income/expense the page recorded: [{id,title,text}]. */
    fun txnNotify(ctx: Context, json: String) {
        if (!canNotify(ctx)) return
        val arr = try { org.json.JSONArray(json) } catch (_: Exception) { return }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel("txn") == null) {
            nm.createNotificationChannel(NotificationChannel("txn", "Giao dịch mới", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Báo mỗi khoản thu, chi app vừa ghi và mục đã xếp vào"
            })
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("id")
            val nid = 50_000 + (key.hashCode() and 0x7ffff)
            val open = PendingIntent.getActivity(
                ctx, nid, Intent(ctx, MainActivity::class.java).putExtra("view", "tx:" + key).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val pub = NotificationCompat.Builder(ctx, "txn").setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Sổ chi tiêu").setContentText("Có giao dịch mới").build()
            val n = NotificationCompat.Builder(ctx, "txn")
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(o.optString("title"))
                .setContentText(o.optString("text"))
                .setStyle(NotificationCompat.BigTextStyle().bigText(o.optString("text")))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(pub)
                .setGroup("txn")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try { NotificationManagerCompat.from(ctx).notify(nid, n) } catch (_: SecurityException) {}
        }
    }

    private fun notify(ctx: Context, id: Int, title: String, text: String, view: String = "") {
        if (!canNotify(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Nhắc nhở", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            ctx, id, Intent(ctx, MainActivity::class.java).putExtra("view", view).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (_: SecurityException) {
        }
    }

    fun check(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val o = try {
            JSONObject(prefs.getString("data", null) ?: return)
        } catch (_: Exception) {
            return
        }
        if (!o.optBoolean("enabled", true)) return
        val now = System.currentTimeMillis()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

        o.optJSONObject("due")?.let { d ->
            val due = d.optLong("ts")
            val before = d.optInt("before", 3).coerceIn(0, 20)
            val key = "${d.optLong("st")}|$today"
            if (!d.optBoolean("done") && due > 0 && now >= due - before * DAY && now < due + DAY &&
                prefs.getString("dueShown", "") != key
            ) {
                val left = Math.ceil((due - now) / DAY.toDouble()).toInt()
                val title = if (left <= 0) "Hôm nay là hạn trả thẻ HSBC" else "Còn $left ngày đến hạn trả thẻ HSBC"
                notify(ctx, 1001, title, d.optString("text"))
                prefs.edit().putString("dueShown", key).apply()
            }
        }

        o.optJSONObject("report")?.let { r ->
            val month = r.optString("month")
            val dom = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (month.isNotEmpty() && dom <= 5 && hour >= 8 && prefs.getString("reportShown", "") != month) {
                notify(ctx, 1002, r.optString("title"), r.optString("text") + " Chạm để xem báo cáo.", "report")
                prefs.edit().putString("reportShown", month).apply()
            }
        }
    }
}

class ReminderWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        Reminders.check(applicationContext)
        return Result.success()
    }
}
