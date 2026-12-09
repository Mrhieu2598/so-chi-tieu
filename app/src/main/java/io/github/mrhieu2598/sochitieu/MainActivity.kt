package io.github.mrhieu2598.sochitieu

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewAssetLoader
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    companion object {
        private const val HOST = "appassets.androidplatform.net"
        private const val START_URL = "https://$HOST/assets/index.html"
        private const val GMAIL_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
    }

    private lateinit var web: WebView
    private val io = Executors.newFixedThreadPool(5)

    // one pending request of each kind at a time
    private var pendingAuthId: String? = null
    private var pendingSave: Pair<String, String>? = null // callback id, content
    private var pendingOpenId: String? = null

    private val authLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res: ActivityResult ->
            val id = pendingAuthId ?: return@registerForActivityResult
            pendingAuthId = null
            if (res.resultCode != RESULT_OK || res.data == null) {
                reply(id, false, "canceled")
                return@registerForActivityResult
            }
            try {
                val r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data)
                deliverToken(id, r)
            } catch (e: Exception) {
                reply(id, false, "auth_failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }

    private val saveCsvLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> onSaveTarget(uri) }
    private val saveJsonLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> onSaveTarget(uri) }

    private val openLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val id = pendingOpenId ?: return@registerForActivityResult
            pendingOpenId = null
            if (uri == null) {
                reply(id, false, "canceled")
                return@registerForActivityResult
            }
            io.execute {
                try {
                    val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: throw IOException("không mở được file")
                    reply(id, true, text)
                } catch (e: Exception) {
                    reply(id, false, "io: ${e.message}")
                }
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val loader = WebViewAssetLoader.Builder()
            .setDomain(HOST)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            textZoom = 100
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) return false
                openExternal(request.url)
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")
        setContentView(web)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.__back?window.__back():false)") { v ->
                    if (v != "true") finish()
                }
            }
        })

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl(START_URL)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    /** Sends a result back to window.__nb(id, ok, data) in the page. */
    private fun reply(id: String, ok: Boolean, data: String) {
        val js = "window.__nb&&window.__nb(${JSONObject.quote(id)},$ok,${JSONObject.quote(data)})"
        runOnUiThread { if (!isDestroyed) web.evaluateJavascript(js, null) }
    }

    private fun deliverToken(id: String, r: AuthorizationResult) {
        val t = r.accessToken
        if (t.isNullOrEmpty()) reply(id, false, "auth_failed: không nhận được access token")
        else reply(id, true, t)
    }

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun onSaveTarget(uri: Uri?) {
        val (id, content) = pendingSave ?: return
        pendingSave = null
        if (uri == null) {
            reply(id, false, "canceled")
            return
        }
        io.execute {
            try {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                    ?: throw IOException("không ghi được file")
                reply(id, true, uri.toString())
            } catch (e: Exception) {
                reply(id, false, "io: ${e.message}")
            }
        }
    }

    inner class Bridge {

        /** Gets a Gmail read-only access token. interactive=false never shows UI. */
        @JavascriptInterface
        fun getToken(id: String, interactive: Boolean) {
            runOnUiThread {
                val req = AuthorizationRequest.builder()
                    .setRequestedScopes(listOf(Scope(GMAIL_SCOPE)))
                    .build()
                Identity.getAuthorizationClient(this@MainActivity)
                    .authorize(req)
                    .addOnSuccessListener { r ->
                        val pi = r.pendingIntent
                        if (r.hasResolution() && pi != null) {
                            if (!interactive) {
                                reply(id, false, "need_consent")
                            } else if (pendingAuthId != null) {
                                reply(id, false, "auth_failed: đang chờ đăng nhập")
                            } else {
                                pendingAuthId = id
                                try {
                                    authLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                                } catch (e: Exception) {
                                    pendingAuthId = null
                                    reply(id, false, "auth_failed: ${e.message}")
                                }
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
                    GoogleAuthUtil.clearToken(applicationContext, token)
                } catch (_: Exception) {
                }
                reply(id, true, "")
            }
        }

        /** GET with a bearer token; answers JSON {status, body}. Only Google APIs. */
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

        /** Lets the person pick where to save a file (CSV export or JSON backup). */
        @JavascriptInterface
        fun saveFile(id: String, name: String, mime: String, content: String) {
            runOnUiThread {
                if (pendingSave != null) {
                    reply(id, false, "io: đang lưu file khác")
                    return@runOnUiThread
                }
                pendingSave = id to content
                if (mime == "application/json") saveJsonLauncher.launch(name) else saveCsvLauncher.launch(name)
            }
        }

        /** Lets the person pick a backup file; answers its text. */
        @JavascriptInterface
        fun openFile(id: String) {
            runOnUiThread {
                pendingOpenId = id
                openLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread { openExternal(Uri.parse(url)) }
        }

        @JavascriptInterface
        fun appVersion(): String =
            try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: ""
            } catch (_: Exception) {
                ""
            }
    }
}
