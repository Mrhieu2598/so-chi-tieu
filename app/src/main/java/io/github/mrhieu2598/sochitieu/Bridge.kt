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
import java.net.HttpURLConnection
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
    }

    companion object {
        const val GMAIL_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
    }

    private val main = Handler(Looper.getMainLooper())
    val io: ExecutorService = Executors.newFixedThreadPool(5)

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
