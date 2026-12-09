package io.github.mrhieu2598.sochitieu

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.Identity
import java.io.IOException

class MainActivity : ComponentActivity() {

    companion object {
        @Volatile
        var inForeground = false
    }

    private lateinit var web: WebView
    private lateinit var bridge: Bridge

    // one pending request of each kind at a time
    private var pendingAuthId: String? = null
    private var pendingSave: Pair<String, String>? = null // callback id, content
    private var pendingOpenId: String? = null

    private val authLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res: ActivityResult ->
            val id = pendingAuthId ?: return@registerForActivityResult
            pendingAuthId = null
            if (res.resultCode != RESULT_OK || res.data == null) {
                bridge.reply(id, false, "canceled")
                return@registerForActivityResult
            }
            try {
                val r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data)
                bridge.deliverToken(id, r)
            } catch (e: Exception) {
                bridge.reply(id, false, "auth_failed: ${e.message ?: e.javaClass.simpleName}")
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
                bridge.reply(id, false, "canceled")
                return@registerForActivityResult
            }
            bridge.io.execute {
                try {
                    val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: throw IOException("không mở được file")
                    bridge.reply(id, true, text)
                } catch (e: Exception) {
                    bridge.reply(id, false, "io: ${e.message}")
                }
            }
        }

    private val host = object : Bridge.Host {
        override fun launchAuth(id: String, pi: PendingIntent): Boolean {
            if (pendingAuthId != null) return false
            pendingAuthId = id
            return try {
                authLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                true
            } catch (e: Exception) {
                pendingAuthId = null
                false
            }
        }

        override fun saveFile(id: String, name: String, mime: String, content: String) {
            if (pendingSave != null) {
                bridge.reply(id, false, "io: đang lưu file khác")
                return
            }
            pendingSave = id to content
            if (mime == "application/json") saveJsonLauncher.launch(name) else saveCsvLauncher.launch(name)
        }

        override fun openFile(id: String) {
            pendingOpenId = id
            openLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        }

        override fun openUrl(url: String) = openExternal(Uri.parse(url))

        override fun keepAwake(on: Boolean) {
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        Pages.setup(this, web) { openExternal(it) }
        bridge = Bridge(this, web, host)
        web.addJavascriptInterface(bridge, "AndroidBridge")
        setContentView(web)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.__back?window.__back():false)") { v ->
                    if (v != "true") finish()
                }
            }
        })

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl(Pages.START_URL)
    }

    override fun onResume() {
        super.onResume()
        inForeground = true
    }

    override fun onPause() {
        inForeground = false
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        bridge.io.shutdownNow()
        web.destroy()
        super.onDestroy()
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
            bridge.reply(id, false, "canceled")
            return
        }
        bridge.io.execute {
            try {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                    ?: throw IOException("không ghi được file")
                bridge.reply(id, true, uri.toString())
            } catch (e: Exception) {
                bridge.reply(id, false, "io: ${e.message}")
            }
        }
    }
}
