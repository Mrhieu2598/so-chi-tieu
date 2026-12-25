package io.github.mrhieu2598.sochitieu

import android.app.PendingIntent
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.nio.charset.Charset
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The page's window.AndroidBridge. Works both in the app (host != null: can show
 * Google sign-in and file pickers) and in the hourly background sync (host == null).
 */
class Bridge(
    private val ctx: Context,
    private val web: WebView,
    private val host: Host?,
    private val onBgDone: (() -> Unit)? = null,
) {
    interface Host {
        fun launchAuth(id: String, pi: PendingIntent): Boolean
        fun saveFile(id: String, name: String, mime: String, content: String)
        fun openFile(id: String)
        fun openUrl(url: String)
        fun keepAwake(on: Boolean)
        fun setLock(id: String, on: Boolean)
        fun requestNotifications(id: String)
        fun consumeStartView(): String
        fun askVoice()
        fun takeVoice(): String
        fun stopVoice()
        fun cancelVoice()
    }

    companion object {
        const val GMAIL_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
    }

    private val main = Handler(Looper.getMainLooper())
    val io: ExecutorService = Executors.newCachedThreadPool()

    /** Sends a result back to window.__nb(id, ok, data) in the page. */
    fun reply(id: String, ok: Boolean, data: String) {
        val js = "window.__nb&&window.__nb(${JSONObject.quote(id)},$ok,${JSONObject.quote(data)})"
        main.post { web.evaluateJavascript(js, null) }
    }

    fun deliverToken(id: String, r: AuthorizationResult) {
        val t = r.accessToken
        if (t.isNullOrEmpty()) reply(id, false, "auth_failed: không nhận được access token")
        else reply(id, true, t)
    }

    /** Gets a Gmail read-only access token. interactive=false never shows UI. */
    @JavascriptInterface
    fun getToken(id: String, interactive: Boolean) {
        main.post {
            val req = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(GMAIL_SCOPE)))
                .build()
            Identity.getAuthorizationClient(ctx)
                .authorize(req)
                .addOnSuccessListener { r ->
                    val pi = r.pendingIntent
                    if (r.hasResolution() && pi != null) {
                        when {
                            !interactive || host == null -> reply(id, false, "need_consent")
                            !host.launchAuth(id, pi) -> reply(id, false, "auth_failed: đang chờ đăng nhập")
                        }
                    } else {
                        deliverToken(id, r)
                    }
                }
                .addOnFailureListener { e ->
                    reply(id, false, "auth_failed: ${e.message ?: e.javaClass.simpleName}")
                }
        }
    }

    /** Drops a token Google rejected (401) so the next getToken returns a fresh one. */
    @JavascriptInterface
    fun clearToken(id: String, token: String) {
        io.execute {
            try {
                GoogleAuthUtil.clearToken(ctx.applicationContext, token)
            } catch (_: Exception) {
            }
            reply(id, true, "")
        }
    }

    private fun get(url: String, token: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to (stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
        } finally {
            conn.disconnect()
        }
    }

    private fun findPart(p: JSONObject?, mime: String): JSONObject? {
        if (p == null) return null
        val data = p.optJSONObject("body")?.optString("data", "") ?: ""
        if (p.optString("mimeType") == mime && data.isNotEmpty()) return p
        val parts = p.optJSONArray("parts") ?: return null
        for (i in 0 until parts.length()) findPart(parts.optJSONObject(i), mime)?.let { return it }
        return null
    }

    private fun partText(p: JSONObject): String {
        val bytes = Base64.decode(p.getJSONObject("body").getString("data"), Base64.URL_SAFE or Base64.NO_WRAP)
        var cs: Charset = Charsets.UTF_8
        val hs = p.optJSONArray("headers")
        if (hs != null) for (i in 0 until hs.length()) {
            val h = hs.optJSONObject(i) ?: continue
            if (h.optString("name").equals("content-type", true)) {
                Regex("charset=\"?([\\w-]+)", RegexOption.IGNORE_CASE).find(h.optString("value"))?.let {
                    try { cs = Charset.forName(it.groupValues[1]) } catch (_: Exception) {}
                }
            }
        }
        return String(bytes, cs)
    }

    /**
     * Downloads one message and turns it into small plain text here, off the page's
     * thread, so a huge email can never freeze the page. Answers JSON
     * {status, mail:{id, threadId, ts, from, subject, snippet, text}} or {status, body}.
     */
    @JavascriptInterface
    fun fetchMail(id: String, msgId: String, token: String) {
        if (!msgId.matches(Regex("[A-Za-z0-9]+"))) {
            reply(id, false, "network: mã email lạ")
            return
        }
        io.execute {
            try {
                val fields = "id,threadId,internalDate,snippet,payload(mimeType,headers,body/data,parts(mimeType,headers,body/data,parts(mimeType,headers,body/data,parts(mimeType,headers,body/data,parts(mimeType,headers,body/data)))))"
                val url = "https://gmail.googleapis.com/gmail/v1/users/me/messages/$msgId?format=full&fields=" +
                    URLEncoder.encode(fields, "UTF-8")
                val (code, body) = get(url, token)
                if (code != 200) {
                    reply(id, true, JSONObject().put("status", code).put("body", body.take(4000)).toString())
                    return@execute
                }
                val g = JSONObject(body)
                val payload = g.optJSONObject("payload")
                var from = ""
                var subject = ""
                val hs = payload?.optJSONArray("headers")
                if (hs != null) for (i in 0 until hs.length()) {
                    val h = hs.optJSONObject(i) ?: continue
                    when (h.optString("name").lowercase()) {
                        "from" -> from = h.optString("value")
                        "subject" -> subject = h.optString("value")
                    }
                }
                var text = ""
                try {
                    val html = findPart(payload, "text/html")
                    val plain = findPart(payload, "text/plain")
                    text = when {
                        html != null -> HtmlText.convert(partText(html).take(1_500_000))
                        plain != null -> partText(plain)
                        else -> ""
                    }
                } catch (_: Throwable) {
                }
                val mail = JSONObject()
                    .put("id", g.optString("id", msgId))
                    .put("threadId", g.optString("threadId", msgId))
                    .put("ts", g.optString("internalDate", "0").toLongOrNull() ?: 0L)
                    .put("from", from)
                    .put("subject", subject)
                    .put("snippet", g.optString("snippet"))
                    .put("text", text.take(60000))
                reply(id, true, JSONObject().put("status", 200).put("mail", mail).toString())
            } catch (e: Throwable) {
                reply(id, false, "network: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** GET with a bearer token; answers JSON {status, body}. Gmail API only. */
    @JavascriptInterface
    fun httpGet(id: String, url: String, token: String) {
        if (!url.startsWith("https://gmail.googleapis.com/")) {
            reply(id, false, "network: URL không được phép")
            return
        }
        io.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 20000
                    readTimeout = 30000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                reply(id, true, JSONObject().put("status", code).put("body", body).toString())
            } catch (e: Exception) {
                reply(id, false, "network: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    // ---------- AI assistant (Gemini). The API key stays in app-private storage, never in the page. ----------
    private fun aiPrefs() = ctx.getSharedPreferences("ai", android.content.Context.MODE_PRIVATE)

    @JavascriptInterface
    fun hasAiKey(): Boolean = !aiPrefs().getString("key", null).isNullOrBlank()

    @JavascriptInterface
    fun setAiKey(key: String) {
        val k = key.trim()
        if (k.isEmpty()) aiPrefs().edit().remove("key").apply() else aiPrefs().edit().putString("key", k).apply()
    }

    @JavascriptInterface
    fun gemini(id: String, model: String, body: String) {
        val key = aiPrefs().getString("key", null)
        if (key.isNullOrBlank()) return reply(id, false, "no_key: chưa có API key")
        if (!Regex("^[a-z0-9.\\-]{3,60}$").matches(model)) return reply(id, false, "bad_model")
        io.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 20000
                    readTimeout = 90000
                    setRequestProperty("x-goog-api-key", key)
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val resp = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                reply(id, true, JSONObject().put("status", code).put("body", resp).toString())
            } catch (e: Exception) {
                reply(id, false, "network: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    @JavascriptInterface
    fun saveFile(id: String, name: String, mime: String, content: String) {
        val h = host ?: return reply(id, false, "io: không có giao diện")
        main.post { h.saveFile(id, name, mime, content) }
    }

    @JavascriptInterface
    fun openFile(id: String) {
        val h = host ?: return reply(id, false, "io: không có giao diện")
        main.post { h.openFile(id) }
    }

    @JavascriptInterface
    fun openUrl(url: String) {
        val h = host ?: return
        main.post { h.openUrl(url) }
    }

    @JavascriptInterface
    fun appVersion(): String =
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }

    /** Keeps the screen on while a long sync runs, so the page is not paused. */
    @JavascriptInterface
    fun keepAwake(on: Boolean) {
        val h = host ?: return
        main.post { h.keepAwake(on) }
    }

    /** Card due date and monthly report for notifications (JSON built by the page). */
    @JavascriptInterface
    fun setReminders(json: String) {
        Reminders.save(ctx.applicationContext, json)
    }

    /** New income/expense notifications (JSON array built by the page). */
    @JavascriptInterface
    fun notifyTxns(json: String) {
        Reminders.txnNotify(ctx.applicationContext, json)
    }

    @JavascriptInterface
    fun requestNotifications(id: String) {
        val h = host ?: return reply(id, false, "io: không có giao diện")
        main.post { h.requestNotifications(id) }
    }

    @JavascriptInterface
    fun getLock(): Boolean = AppLock.enabled(ctx)

    @JavascriptInterface
    fun getSession(): Boolean = AppLock.session(ctx)

    @JavascriptInterface
    fun setSession(on: Boolean) = AppLock.setSession(ctx, on)

    @JavascriptInterface
    fun setLock(id: String, on: Boolean) {
        val h = host ?: return reply(id, false, "io: không có giao diện")
        main.post { h.setLock(id, on) }
    }

    /** Bank notifications collected since the last call (JSON array); the queue is emptied. */
    @JavascriptInterface
    fun takeNotifs(): String = NotifStore.take(ctx.applicationContext)

    @JavascriptInterface
    fun notifAccess(): Boolean =
        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    @JavascriptInterface
    fun openNotifAccess() {
        main.post {
            val cn = android.content.ComponentName(ctx, BankNotifService::class.java)
            val detail = android.content.Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS")
                .putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME", cn.flattenToString())
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            val list = android.content.Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                if (android.os.Build.VERSION.SDK_INT >= 30) ctx.startActivity(detail) else ctx.startActivity(list)
            } catch (_: Exception) {
                try { ctx.startActivity(list) } catch (_: Exception) {}
            }
        }
    }

    /** A screen the app was opened for (for example "report" from a notification). */
    @JavascriptInterface
    fun startView(): String = host?.consumeStartView() ?: ""

    /** Opens the speech dialog; the words come back through window.__voiceCmd. */
    @JavascriptInterface
    fun voiceAsk() { val h = host ?: return; main.post { h.askVoice() } }

    /** Entries added by voice from the widget while the page was closed (JSON array); emptied. */
    @JavascriptInterface
    fun takeQuick(): String = QuickStore.take(ctx.applicationContext)

    /** Words heard before the page was ready. */
    @JavascriptInterface
    fun takeVoice(): String = host?.takeVoice() ?: ""

    @JavascriptInterface
    fun voiceStop() { val h = host ?: return; main.post { h.stopVoice() } }

    @JavascriptInterface
    fun voiceCancel() { val h = host ?: return; main.post { h.cancelVoice() } }

    /** Turns the hourly background Gmail sync on or off. */
    @JavascriptInterface
    fun setAutoSync(on: Boolean) {
        SyncWorker.schedule(ctx.applicationContext, on)
    }

    /** Latest numbers for the home-screen widget (JSON built by the page). */
    @JavascriptInterface
    fun widgetUpdate(json: String) {
        SpendWidget.save(ctx.applicationContext, json)
    }

    /** Background page finished its sync. */
    @JavascriptInterface
    fun bgDone() {
        main.post { onBgDone?.invoke() }
    }
}
