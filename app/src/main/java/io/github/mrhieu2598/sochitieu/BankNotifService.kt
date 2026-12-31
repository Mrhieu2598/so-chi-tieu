package io.github.mrhieu2598.sochitieu

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads balance-change notifications from the Vietcombank app (or SMS from Vietcombank).
 * Only notifications that mention VCB/Vietcombank and a signed VND amount are kept;
 * everything else is ignored and never stored.
 */
class BankNotifService : NotificationListenerService() {

    companion object {
        private val BANK = Regex("\\bVCB\\b|Vietcombank", RegexOption.IGNORE_CASE)
        private val AMOUNT = Regex("[+-]\\s?\\d[\\d.,]*\\s*(VND|VNĐ|đ)", RegexOption.IGNORE_CASE)
    }

    /** After a reconnect (app update, phone restart) pick up bank notifications still in the shade. */
    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            activeNotifications?.forEach { handle(it) }
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handle(sbn)
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val ex = sbn.notification?.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString() ?: ""
        val lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() } ?: emptyList()
        val all = "$title $text ${lines.joinToString(" ")}"
        val fromVcbApp = sbn.packageName.startsWith("com.VCB", ignoreCase = true)
        if (!fromVcbApp && !BANK.containsMatchIn(all)) return
        // grouped (inbox-style) notifications keep each transaction on its own line
        val items = if (AMOUNT.containsMatchIn(text)) listOf(text) else lines.filter { AMOUNT.containsMatchIn(it) }
        var added = false
        for (body in items) if (NotifStore.add(this, sbn.packageName, title, body, sbn.postTime)) added = true
        if (added) SyncWorker.ingestSoon(applicationContext)
    }
}

/** Small queue of bank notifications waiting for the page to turn them into transactions. */
object NotifStore {
    private const val PREFS = "bank_notifs"
    private val lock = Any()

    fun add(ctx: Context, pkg: String, title: String, text: String, ts: Long): Boolean = synchronized(lock) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sig = (title + "|" + text).hashCode().toString()
        val seen = JSONArray(p.getString("seen", "[]"))
        for (i in 0 until seen.length()) if (seen.optString(i) == sig) return false // same notification updated
        seen.put(sig)
        val trimmed = JSONArray()
        for (i in maxOf(0, seen.length() - 300) until seen.length()) trimmed.put(seen.get(i))
        val q = JSONArray(p.getString("q", "[]"))
        q.put(JSONObject().put("pkg", pkg).put("title", title).put("text", text).put("ts", ts))
        val qt = JSONArray()
        for (i in maxOf(0, q.length() - 500) until q.length()) qt.put(q.get(i))
        p.edit().putString("seen", trimmed.toString()).putString("q", qt.toString()).apply()
        true
    }

    fun take(ctx: Context): String = synchronized(lock) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val q = p.getString("q", "[]") ?: "[]"
        p.edit().putString("q", "[]").apply()
        q
    }
}
