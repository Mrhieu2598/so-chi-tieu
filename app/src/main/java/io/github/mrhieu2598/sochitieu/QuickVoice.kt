package io.github.mrhieu2598.sochitieu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

/** Spoken entries waiting for the page to store them (the page owns the data). */
object QuickStore {
    private const val PREFS = "quick_adds"
    fun add(ctx: Context, t: JSONObject) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try { JSONArray(p.getString("q", "[]")) } catch (_: Exception) { JSONArray() }
        arr.put(t)
        p.edit().putString("q", arr.toString()).apply()
    }
    /** Undo: drop an entry the page has not picked up yet. */
    fun remove(ctx: Context, qid: String): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try { JSONArray(p.getString("q", "[]")) } catch (_: Exception) { return false }
        val out = JSONArray(); var hit = false
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); if (o.optString("qid") == qid) hit = true else out.put(o) }
        p.edit().putString("q", out.toString()).apply()
        return hit
    }
    fun take(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val s = p.getString("q", "[]") ?: "[]"
        p.edit().putString("q", "[]").apply()
        return s
    }
}

/**
 * Widget microphone: a small sheet over the home screen. It only ADDS a transaction, so it needs no
 * fingerprint and shows no stored data. Questions, edits and deletes are sent on to the app.
 */
class QuickVoiceActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var badge: TextView
    private lateinit var title: TextView
    private lateinit var big: TextView
    private lateinit var body: TextView
    private lateinit var bar: View
    private lateinit var buttons: LinearLayout
    private var heard = ""
    private var dark = false
    private val ink get() = Color.parseColor(if (dark) "#F1F5F9" else "#0F172A")
    private val mute get() = Color.parseColor(if (dark) "#94A3B8" else "#64748B")
    private val soft get() = Color.parseColor(if (dark) "#1F2937" else "#F1F5F9")
    private val green = Color.parseColor("#10B981")

    private val CATS = linkedMapOf(
        "an" to "Ăn uống", "dc" to "Di chuyển", "ms" to "Mua sắm", "hd" to "Hoá đơn", "gt" to "Giải trí",
        "sk" to "Sức khoẻ", "gd" to "Gia đình", "ck" to "Chuyển tiền", "kh" to "Khác",
        "lu" to "Lương", "th" to "Thưởng", "nt" to "Nhận tiền", "ho" to "Hoàn tiền", "tk" to "Thu khác",
        "nb" to "Chuyển nội bộ", "tt" to "Trả thẻ tín dụng",
    )
    private val CATCOL = mapOf(
        "an" to "#F97316", "dc" to "#3B82F6", "ms" to "#EC4899", "hd" to "#8B5CF6", "gt" to "#EAB308", "sk" to "#EF4444",
        "gd" to "#14B8A6", "ck" to "#6366F1", "kh" to "#94A3B8", "lu" to "#10B981", "th" to "#22C55E", "nt" to "#16A34A",
        "ho" to "#0EA5E9", "tk" to "#84CC16", "nb" to "#64748B", "tt" to "#64748B",
    )
    private val INCOME = setOf("lu", "th", "nt", "ho", "tk")
    private val TRANSFER = setOf("nb", "tt")

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val t = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (r.resultCode != Activity.RESULT_OK || t.isNullOrEmpty()) { finish(); return@registerForActivityResult }
        heard = t
        understand(t)
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun round(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f).toInt(); setPadding(pad, pad, pad, dp(16f).toInt())
            background = round(if (dark) Color.parseColor("#111827") else Color.WHITE, 28f)
            elevation = dp(16f)
            isClickable = true
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        badge = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 18f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(green) }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title = TextView(this).apply { textSize = 13f; setTextColor(mute); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        big = TextView(this).apply { textSize = 24f; setTextColor(ink); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }
        texts.addView(title); texts.addView(big)
        head.addView(badge, LinearLayout.LayoutParams(dp(46f).toInt(), dp(46f).toInt()))
        head.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14f).toInt() })
        body = TextView(this).apply { textSize = 14.5f; setTextColor(mute); setLineSpacing(0f, 1.25f) }
        bar = View(this).apply { background = round(green, 2f) }
        val track = FrameLayout(this).apply { background = round(soft, 2f); addView(bar, FrameLayout.LayoutParams(-1, -1)) }
        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        card.addView(head)
        card.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f).toInt() })
        card.addView(track, LinearLayout.LayoutParams(-1, dp(3f).toInt()).apply { topMargin = dp(14f).toInt() })
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14f).toInt() })
        track.visibility = View.GONE
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#80000000"))
            setOnClickListener { finish() }
            addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                val m = dp(12f).toInt(); setMargins(m, m, m, m + dp(16f).toInt())
            })
        }
        setContentView(root)
        if (savedInstanceState == null) listen()
    }

    private fun state(icon: String, color: Int, t: String, bigText: String, sub: CharSequence) {
        badge.text = icon
        (badge.background as GradientDrawable).setColor(color)
        title.text = t; big.text = bigText; body.text = sub
        body.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        (bar.parent as View).visibility = View.GONE
        bar.animate().cancel()
    }

    private fun btn(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else ink)
        background = if (primary) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(green, Color.parseColor("#0EA5E9"))).apply { cornerRadius = dp(16f) }
            else round(soft, 16f)
        setPadding(dp(14f).toInt(), 0, dp(14f).toInt(), 0)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun actions(vararg acts: Triple<String, Boolean, () -> Unit>) {
        buttons.removeAllViews()
        for ((k, a) in acts.withIndex()) buttons.addView(btn(a.first, a.second, a.third),
            LinearLayout.LayoutParams(0, dp(48f).toInt(), 1f).apply { if (k > 0) marginStart = dp(10f).toInt() })
        buttons.visibility = if (acts.isEmpty()) View.GONE else View.VISIBLE
    }

    private var listener: SpeechListen? = null
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listenSelf() else listenDialog()
    }

    private fun listen() {
        if (SpeechListen.available(this)) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) listenSelf()
            else micPerm.launch(android.Manifest.permission.RECORD_AUDIO)
        } else listenDialog()
    }

    /** Own recognizer: shows the words live and stops by itself after a short pause. */
    private fun listenSelf() {
        state("🎤", green, "ĐANG NGHE", "Mời nói…", "Nói xong app tự dừng. Ví dụ: “ăn sáng 35 nghìn chuyển khoản”")
        actions(Triple("Huỷ", false) { listener?.cancel(); finish() }, Triple("Xong", true) { listener?.stop() })
        listener?.cancel()
        val l = SpeechListen(this,
            onPartial = { t -> big.text = "“$t”" },
            onDone = { t ->
                listener = null
                if (t.isNullOrBlank()) {
                    state("?", Color.parseColor("#F59E0B"), "CHƯA NGHE RÕ", "Không nghe thấy gì", "Thử nói lại gần micro hơn.")
                    actions(Triple("Đóng", false) { finish() }, Triple("Nói lại", true) { listen() })
                } else { heard = t; understand(t) }
            },
            onFail = { why -> listener = null; if (why == "perm") listenDialog() else {
                state("!", Color.parseColor("#EF4444"), "KHÔNG NGHE ĐƯỢC", "Lỗi micro", "Thử lại sau giây lát.")
                actions(Triple("Đóng", false) { finish() }, Triple("Nói lại", true) { listen() })
            } })
        listener = l
        l.start()
    }

    private fun listenDialog() {
        state("🎤", green, "SỔ CHI TIÊU", "Đang nghe…", "Ví dụ: “ăn sáng 35 nghìn chuyển khoản”")
        actions()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Ví dụ: ăn sáng 35 nghìn")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        try { speech.launch(i) } catch (_: Exception) {
            state("!", Color.parseColor("#EF4444"), "KHÔNG MỞ ĐƯỢC MICRO", "Thiếu nhận dạng giọng nói", "Cài hoặc cập nhật app Google rồi thử lại.")
            actions(Triple("Đóng", true) { finish() })
        }
    }

    private fun understand(t: String) {
        val quick = local(t)
        // clear amount and a known category: no need to ask Gemini
        if (quick.optString("action") == "add" && quick.optString("category") != "kh") { present(quick); return }
        state("…", Color.parseColor("#0EA5E9"), "ĐANG HIỂU", "“$t”", "")
        actions()
        io.execute {
            val r = (try { gemini(t) } catch (_: Exception) { null })?.takeIf { it.optString("action").isNotEmpty() } ?: quick
            main.post { if (!isFinishing) present(r) }
        }
    }

    /** Words that name the money source: "chuyển khoản" → Vietcombank, "thẻ" → HSBC card... */
    private fun accountFrom(text: String): String? {
        val p = fold(text)
        return when {
            Regex("\\b(the tin dung|quet the|the hsbc|hsbc|bang the|tra the|the visa|visa|credit)\\b").containsMatchIn(p) -> "Thẻ HSBC"
            Regex("\\b(chuyen khoan|ck|vcb|vietcombank|ngan hang|banking|qr|quet ma)\\b").containsMatchIn(p) -> "Vietcombank"
            Regex("\\b(momo|zalopay|zalo pay|shopeepay|vi dien tu|vi)\\b").containsMatchIn(p) -> "Ví điện tử"
            Regex("\\b(tien mat|tm)\\b").containsMatchIn(p) -> "Tiền mặt"
            else -> null
        }
    }

    private fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace('đ', 'd')

    private fun cleanName(n: String) = n.replace(Regex("(?i)\\s*\\b(chuyển khoản|ck|vcb|vietcombank|quẹt thẻ|bằng thẻ|thẻ tín dụng|thẻ hsbc|hsbc|thẻ|tiền mặt|momo|zalopay|shopeepay|ví điện tử|bằng|qua)\\b"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun present(r: JSONObject) {
        if (r.optString("action") != "add" || r.optDouble("amount", 0.0) <= 0) {
            state("?", Color.parseColor("#F59E0B"), "CHƯA HIỂU", "“$heard”", "Không thấy số tiền. Câu hỏi, sửa hoặc xoá thì cần mở app.")
            actions(
                Triple("Nói lại", false) { listen() },
                Triple("Mở app", true) {
                    startActivity(Intent(this, MainActivity::class.java).putExtra("view", "voice-text").putExtra("text", heard)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                },
            )
            return
        }
        var cat = r.optString("category").takeIf { CATS.containsKey(it) } ?: "kh"
        var type = r.optString("type").takeIf { it in setOf("expense", "income", "transfer") } ?: "expense"
        if (cat in INCOME) type = "income" else if (cat in TRANSFER) type = "transfer" else if (type != "expense") cat = if (type == "income") "nt" else "nb"
        val amount = Math.round(r.optDouble("amount"))
        val acc = accountFrom(heard) ?: r.optString("account").takeIf { it.isNotBlank() && it != "null" } ?: "Tiền mặt"
        val name = cleanName(r.optString("name")).ifBlank { CATS[cat]!! }.replaceFirstChar { it.uppercase() }.take(80)
        val ts = parseDate(r.optString("date")) ?: System.currentTimeMillis()
        val money = NumberFormat.getInstance(Locale("vi", "VN")).format(amount) + " ₫"
        val sign = mapOf("expense" to "−", "income" to "+", "transfer" to "")[type]
        val whenTxt = java.text.SimpleDateFormat("HH:mm, dd/MM", Locale("vi", "VN")).format(java.util.Date(ts))
        val qid = System.currentTimeMillis().toString(36)
        QuickStore.add(applicationContext, JSONObject().put("qid", qid).put("type", type).put("cat", cat).put("amount", amount)
            .put("name", name).put("acc", acc).put("ts", ts).put("note", "Nói: $heard"))
        SyncWorker.ingestSoon(applicationContext)
        val col = Color.parseColor(CATCOL[cat] ?: "#10B981")
        state("✓", col, "ĐÃ THÊM · ${CATS[cat]!!.uppercase()}", "$sign$money", "$name\n$acc · $whenTxt")
        val close = Runnable { if (!isFinishing) finish() }
        actions(
            Triple("Hoàn tác", false) {
                main.removeCallbacks(close)
                QuickStore.remove(applicationContext, qid)
                state("↺", Color.parseColor("#64748B"), "ĐÃ HOÀN TÁC", "Không thêm khoản này", "“$heard”")
                actions(Triple("Đóng", false) { finish() }, Triple("Nói lại", true) { listen() })
            },
            Triple("Xong", true) { finish() },
        )
        // countdown line, then close by itself
        (bar.parent as View).visibility = View.VISIBLE
        bar.pivotX = 0f; bar.scaleX = 1f
        bar.animate().scaleX(0f).setDuration(4000).setInterpolator(android.view.animation.LinearInterpolator()).start()
        main.postDelayed(close, 4000)
    }

    private fun parseDate(s: String?): Long? {
        val m = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[ T](\\d{1,2}):(\\d{2}))?").find(s ?: "") ?: return null
        val g = m.groupValues
        return Calendar.getInstance().apply {
            set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].ifEmpty { "12" }.toInt(), g[5].ifEmpty { "0" }.toInt(), 0)
        }.timeInMillis
    }

    /** Only the spoken sentence is sent to Gemini, never stored data. */
    private fun gemini(text: String): JSONObject? {
        val key = getSharedPreferences("ai", Context.MODE_PRIVATE).getString("key", null) ?: return null
        val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale("vi", "VN")).format(java.util.Date())
        val prompt = "Bây giờ là $now (giờ Việt Nam). Câu người dùng nói: \"$text\".\n" +
            "Nếu đây là lệnh ghi một giao dịch thu/chi, trả JSON {\"action\":\"add\",\"type\":\"expense|income|transfer\"," +
            "\"amount\":số VND,\"category\":mã,\"name\":tên ngắn,\"account\":\"Vietcombank|Thẻ HSBC|Tiền mặt|Ví điện tử|Khác\" hoặc null," +
            "\"date\":\"YYYY-MM-DD HH:mm\" hoặc null nếu là bây giờ}. Nếu không phải (hỏi, sửa, xoá...), trả {\"action\":\"other\"}.\n" +
            "k = nghìn, tr/củ = triệu. Mã danh mục: " + CATS.entries.joinToString(", ") { it.key + "=" + it.value }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            .toString()
        val deadline = System.currentTimeMillis() + 7000
        for (model in listOf("gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-flash-lite-latest")) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left < 1500) return null
            val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = minOf(3000, left); conn.readTimeout = left
                conn.setRequestProperty("x-goog-api-key", key)
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code == 404) continue
                if (code != 200) return null
                val resp = JSONObject(conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                val parts = resp.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val sb = StringBuilder()
                for (i in 0 until parts.length()) { val p = parts.getJSONObject(i); if (!p.optBoolean("thought")) sb.append(p.optString("text")) }
                val j = sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                return JSONObject(j)
            } finally { conn.disconnect() }
        }
        return null
    }

    /** Without a Gemini key: amount + a rough category from keywords. */
    private fun local(text: String): JSONObject {
        val p = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('đ', 'd')
        val m = Regex("(\\d+(?:[.,]\\d+)?)\\s*(k|nghin|ngan|tr|trieu|cu|lit)?\\b").find(p) ?: return JSONObject().put("action", "other")
        var v = m.groupValues[1].replace(',', '.').toDouble()
        when (m.groupValues[2]) { "k", "nghin", "ngan", "lit" -> v *= 1000; "tr", "trieu", "cu" -> v *= 1_000_000 }
        if (m.groupValues[2].isEmpty() && v < 1000) v *= 1000
        val income = Regex("\\b(luong|nhan|thu nhap|thuong|duoc cho)\\b").containsMatchIn(p)
        val cat = when {
            Regex("luong").containsMatchIn(p) -> "lu"
            income -> "nt"
            Regex("an |com|pho|bun|cafe|ca phe|tra sua|sang|trua|toi|nuoc").containsMatchIn("$p ") -> "an"
            Regex("xang|grab|taxi|be |gui xe|ve xe").containsMatchIn("$p ") -> "dc"
            Regex("dien|nuoc|internet|wifi|dien thoai|nha").containsMatchIn(p) -> "hd"
            Regex("thuoc|kham|benh vien").containsMatchIn(p) -> "sk"
            Regex("mua|ao|quan|giay").containsMatchIn(p) -> "ms"
            else -> "kh"
        }
        val name = text.replace(Regex("\\d+(?:[.,]\\d+)?\\s*(k|nghìn|ngàn|tr|triệu|củ)?", RegexOption.IGNORE_CASE), "").trim().ifBlank { CATS[cat]!! }
        return JSONObject().put("action", "add").put("type", if (income) "income" else "expense").put("amount", v)
            .put("category", cat).put("name", name.replaceFirstChar { it.uppercase() })
    }

    override fun onDestroy() {
        listener?.cancel()
        io.shutdownNow()
        super.onDestroy()
    }
}
