package io.github.mrhieu2598.sochitieu

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebView
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.Identity
import java.io.IOException

class MainActivity : FragmentActivity() {

    companion object {
        @Volatile
        var inForeground = false
    }

    private lateinit var web: WebView
    private lateinit var bridge: Bridge
    private lateinit var lockView: View
    private var unlocked = false
    private var lastTouch = SystemClock.elapsedRealtime()
    private var lockText: TextView? = null
    private var lockSub: TextView? = null
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (AppLock.session(this@MainActivity) && lockView.visibility != View.VISIBLE &&
                SystemClock.elapsedRealtime() - lastTouch > AppLock.SESSION_MS
            ) endSession()
            ticker.postDelayed(this, 5_000)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastTouch = SystemClock.elapsedRealtime()
    }

    /** No touch for 1 minute: hide amounts, go back to the overview and ask for the fingerprint again. */
    private fun endSession() {
        lastTouch = SystemClock.elapsedRealtime()
        web.evaluateJavascript("window.__sessionEnd&&window.__sessionEnd()", null)
        if (!AppLock.available(this)) return
        unlocked = false
        lockText?.text = "Hết phiên làm việc"
        lockSub?.text = "Không có thao tác trong 1 phút. Xác nhận lại để tiếp tục."
        showLock(true)
    }
    private var stoppedAt = 0L
    private var prompting = false
    private var startView = ""
    private var pageReady = false
    private var voicePending = false
    private var pendingVoiceText: String? = null

    /** Google's own speech dialog: no microphone permission needed by this app. */
    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val text = res.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (res.resultCode != RESULT_OK || text.isNullOrEmpty()) return@registerForActivityResult
            deliverVoice(text)
        }

    private var lockedVoiceText: String? = null

    private fun deliverVoice(text: String) {
        when {
            lockView.visibility == View.VISIBLE -> lockedVoiceText = text
            pageReady -> web.evaluateJavascript("window.__voiceCmd&&window.__voiceCmd(${org.json.JSONObject.quote(text)})", null)
            else -> pendingVoiceText = text
        }
    }

    private var listener: SpeechListen? = null
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listenInApp() else dialogVoice()
    }

    private fun js(code: String) { if (pageReady) web.evaluateJavascript(code, null) }

    /** Listen inside the app (stops on its own after a pause); live text is shown in the assistant tab. */
    private fun listenInApp() {
        listener?.cancel()
        js("window.__voiceLive&&window.__voiceLive('')")
        val l = SpeechListen(this,
            onPartial = { t -> js("window.__voiceLive&&window.__voiceLive(${org.json.JSONObject.quote(t)})") },
            onDone = { t ->
                listener = null
                js("window.__voiceLive&&window.__voiceLive(null)")
                if (!t.isNullOrBlank()) deliverVoice(t)
            },
            onFail = { why ->
                listener = null
                js("window.__voiceLive&&window.__voiceLive(null)")
                if (why == "perm") dialogVoice()
                else js("window.toast&&toast('Không nghe được, thử lại nhé')")
            })
        listener = l
        l.start()
    }

    private fun stopVoice() { listener?.stop() }
    private fun cancelVoice() { listener?.cancel(); listener = null; js("window.__voiceLive&&window.__voiceLive(null)") }

    private fun askVoice() {
        if (lockView.visibility == View.VISIBLE) { voicePending = true; return }
        if (SpeechListen.available(this)) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listenInApp()
            else micPerm.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        dialogVoice()
    }

    private fun dialogVoice() {
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Nói lệnh, ví dụ: ăn sáng 35 nghìn")
            putExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        try {
            voiceLauncher.launch(i)
        } catch (e: android.content.ActivityNotFoundException) {
            web.evaluateJavascript("window.toast&&toast('Máy chưa có nhận dạng giọng nói của Google')", null)
        }
    }

    private fun handleVoiceIntent(intent: Intent?): Boolean {
        val v = intent?.getStringExtra("view")
        if (v == "voice-text") { // sent on from the widget's quick sheet
            intent.removeExtra("view")
            if (pageReady) web.evaluateJavascript("window.__go&&window.__go('ai')", null) else startView = "ai"
            intent.getStringExtra("text")?.let { deliverVoice(it) }
            return true
        }
        if (v != "voice") return false
        intent.removeExtra("view")
        if (pageReady) web.evaluateJavascript("window.__go&&window.__go('ai')", null) else startView = "ai"
        lockView.post { askVoice() }
        return true
    }
    private var pendingNotifId: String? = null

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            val id = pendingNotifId ?: return@registerForActivityResult
            pendingNotifId = null
            if (ok) bridge.reply(id, true, "") else bridge.reply(id, false, "denied")
        }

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

        override fun setLock(id: String, on: Boolean) {
            if (!on) {
                AppLock.setEnabled(this@MainActivity, false)
                applySecureFlag()
                bridge.reply(id, true, "")
                return
            }
            if (!AppLock.available(this@MainActivity)) {
                bridge.reply(id, false, "no_biometric")
                return
            }
            AppLock.prompt(this@MainActivity, "Xác nhận bật khoá") { ok ->
                if (ok) {
                    AppLock.setEnabled(this@MainActivity, true)
                    unlocked = true
                    applySecureFlag()
                    bridge.reply(id, true, "")
                } else bridge.reply(id, false, "canceled")
            }
        }

        override fun requestNotifications(id: String) {
            if (Reminders.canNotify(this@MainActivity) || Build.VERSION.SDK_INT < 33) {
                bridge.reply(id, true, "")
                return
            }
            pendingNotifId = id
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        override fun consumeStartView(): String {
            pageReady = true
            return startView.also { startView = "" }
        }

        override fun askVoice() = this@MainActivity.askVoice()

        override fun takeVoice(): String = (pendingVoiceText ?: "").also { pendingVoiceText = null }
        override fun stopVoice() = this@MainActivity.stopVoice()
        override fun cancelVoice() = this@MainActivity.cancelVoice()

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
        lockView = buildLockView()
        setContentView(FrameLayout(this).apply {
            addView(web, FrameLayout.LayoutParams(-1, -1))
            addView(lockView, FrameLayout.LayoutParams(-1, -1))
        })
        showLock(AppLock.enabled(this))
        applySecureFlag()
        startView = intent?.getStringExtra("view") ?: ""
        if (startView == "voice") { startView = "ai"; lockView.post { askVoice() } }
        if (startView == "voice-text") { startView = "ai"; intent?.getStringExtra("text")?.let { t -> lockView.post { deliverVoice(t) } } }
        Reminders.schedule(applicationContext)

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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (handleVoiceIntent(intent)) return
        val v = intent.getStringExtra("view") ?: return
        web.evaluateJavascript("window.__go&&window.__go(${org.json.JSONObject.quote(v)})", null)
    }

    override fun onStart() {
        super.onStart()
        // some phones drop the notification listener after an app update until it is asked to bind again
        try {
            if (androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName) &&
                android.os.Build.VERSION.SDK_INT >= 24
            ) android.service.notification.NotificationListenerService.requestRebind(
                android.content.ComponentName(this, BankNotifService::class.java),
            )
        } catch (_: Exception) {
        }
        if (AppLock.session(this) && stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt > AppLock.SESSION_MS &&
            lockView.visibility != View.VISIBLE
        ) {
            endSession()
            if (lockView.visibility == View.VISIBLE) lockView.post { askUnlock() }
        }
        // ask again after the app was in the background for more than 30 seconds
        if (AppLock.enabled(this) && (!unlocked || SystemClock.elapsedRealtime() - stoppedAt > 30_000)) {
            unlocked = false
            showLock(true)
            lockView.post { askUnlock() }
        }
    }

    override fun onStop() {
        cancelVoice()
        stoppedAt = SystemClock.elapsedRealtime()
        super.onStop()
    }

    private fun askUnlock() {
        if (prompting) return
        if (!AppLock.available(this)) { // lock set but screen lock removed: do not lock the person out
            unlocked = true
            showLock(false)
            return
        }
        prompting = true
        AppLock.prompt(this, "Mở khoá Sổ chi tiêu") { ok ->
            prompting = false
            if (ok) {
                unlocked = true
                lastTouch = SystemClock.elapsedRealtime()
                showLock(false)
                lockText?.text = "Sổ chi tiêu đang khoá"
                lockSub?.text = "Dùng vân tay, khuôn mặt hoặc mã khoá màn hình để mở."
                if (voicePending) { voicePending = false; askVoice() }
                lockedVoiceText?.let { lockedVoiceText = null; deliverVoice(it) }
            }
        }
    }

    /** Screenshots stay allowed; with the lock on, the recent-apps thumbnail is hidden instead (Android 13+). */
    private fun applySecureFlag() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!AppLock.enabled(this))
    }

    /** Lock on top of the app: the app stays visible behind, blurred too strongly to read (Android 12+). */
    private fun showLock(on: Boolean) {
        lockView.visibility = if (on) View.VISIBLE else View.GONE
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            web.setRenderEffect(
                if (on) android.graphics.RenderEffect.createBlurEffect(60f, 60f, android.graphics.Shader.TileMode.CLAMP) else null
            )
        }
    }

    private fun buildLockView(): View {
        val bg = ContextCompat.getColor(this, R.color.bg)
        val dark = (Color.red(bg) + Color.green(bg) + Color.blue(bg)) < 384
        val d = resources.displayMetrics.density
        val blur = android.os.Build.VERSION.SDK_INT >= 31
        val ink = if (dark) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A")
        val mute = if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * d).toInt(), (28 * d).toInt(), (24 * d).toInt(), (22 * d).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (dark) Color.parseColor("#F2111827") else Color.parseColor("#F7FFFFFF")); cornerRadius = 28 * d
            }
            elevation = 18 * d
            isClickable = true
        }
        val icon = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_lock)
            val p = (16 * d).toInt(); setPadding(p, p, p, p)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#10B981"), Color.parseColor("#0EA5E9")),
            ).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
        }
        card.addView(icon, LinearLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()))
        card.addView(TextView(this).apply {
            lockText = this
            text = "Sổ chi tiêu đang khoá"; textSize = 20f; setTextColor(ink); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (16 * d).toInt() })
        card.addView(TextView(this).apply {
            lockSub = this
            text = "Dùng vân tay, khuôn mặt hoặc mã khoá màn hình để mở."; textSize = 14f; setTextColor(mute); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (6 * d).toInt() })
        card.addView(TextView(this).apply {
            text = "Mở khoá"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#10B981"), Color.parseColor("#0EA5E9")),
            ).apply { cornerRadius = 16 * d }
            isClickable = true
            setOnClickListener { askUnlock() }
        }, LinearLayout.LayoutParams(-1, (52 * d).toInt()).apply { topMargin = (22 * d).toInt() })
        return FrameLayout(this).apply {
            // with blur the app shows through a light scrim; without it (older Android) the scrim is solid
            setBackgroundColor(if (blur) (if (dark) Color.parseColor("#99000000") else Color.parseColor("#66F8FAFC")) else bg)
            isClickable = true
            addView(card, FrameLayout.LayoutParams((320 * d).toInt(), -2, Gravity.CENTER))
        }
    }

    override fun onResume() {
        super.onResume()
        inForeground = true
        ticker.removeCallbacks(tick)
        ticker.postDelayed(tick, 5_000)
    }

    override fun onPause() {
        inForeground = false
        ticker.removeCallbacks(tick)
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
