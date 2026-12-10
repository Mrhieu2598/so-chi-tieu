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
import android.widget.Button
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
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var buttons: LinearLayout
    private var heard = ""

    private val CATS = linkedMapOf(
        "an" to "Ăn uống", "dc" to "Di chuyển", "ms" to "Mua sắm", "hd" to "Hoá đơn", "gt" to "Giải trí",
        "sk" to "Sức khoẻ", "gd" to "Gia đình", "ck" to "Chuyển tiền", "kh" to "Khác",
        "lu" to "Lương", "th" to "Thưởng", "nt" to "Nhận tiền", "ho" to "Hoàn tiền", "tk" to "Thu khác",
        "nb" to "Chuyển nội bộ", "tt" to "Trả thẻ tín dụng",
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val ink = if (dark) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A")
        val mute = if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f).toInt(); setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(if (dark) Color.parseColor("#111827") else Color.WHITE); cornerRadius = dp(26f)
            }
            elevation = dp(12f)
        }
        title = TextView(this).apply { textSize = 13f; setTextColor(mute); text = "Sổ chi tiêu · nói để thêm" }
        body = TextView(this).apply { textSize = 18f; setTextColor(ink); setPadding(0, dp(10f).toInt(), 0, dp(14f).toInt()); text = "Đang mở micro…" }
        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        card.addView(title); card.addView(body); card.addView(buttons)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            setOnClickListener { finish() }
            addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                val m = dp(12f).toInt(); setMargins(m, m, m, m + dp(12f).toInt())
            })
        }
        card.isClickable = true
        setContentView(root)
        if (savedInstanceState == null) listen()
    }

    private fun listen() {
        body.text = "Đang nghe…"
        buttons.removeAllViews()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Ví dụ: ăn sáng 35 nghìn")
        }
        try { speech.launch(i) } catch (_: Exception) {
            show("Máy chưa có nhận dạng giọng nói của Google.", listOf("Đóng" to { finish() }))
        }
    }

    private fun show(text: CharSequence, acts: List<Pair<String, () -> Unit>>) {
        body.text = text
        buttons.removeAllViews()
        for ((k, pair) in acts.withIndex()) {
            buttons.addView(Button(this).apply {
                this.text = pair.first; isAllCaps = false
                setOnClickListener { pair.second() }
            }, LinearLayout.LayoutParams(-2, -2).apply { if (k > 0) marginStart = dp(8f).toInt() })
        }
    }

    private fun understand(t: String) {
        val quick = local(t)
        // clear amount and a known category: no need to ask Gemini
        if (quick.optString("action") == "add" && quick.optString("category") != "kh") { present(quick); return }
        show("“$t”\n\nĐang hiểu…", emptyList())
        io.execute {
            val r = (try { gemini(t) } catch (_: Exception) { null })?.takeIf { it.optString("action").isNotEmpty() } ?: quick
            main.post { if (!isFinishing) present(r) }
        }
    }

    private fun present(r: JSONObject) {
        if (r.optString("action") != "add" || r.optDouble("amount", 0.0) <= 0) {
            show("“$heard”\n\nKhông thấy số tiền. Nếu là câu hỏi, sửa hoặc xoá thì cần mở app.", listOf(
                "Nói lại" to { listen() },
                "Đóng" to { finish() },
                "Mở app" to {
                    startActivity(Intent(this, MainActivity::class.java).putExtra("view", "voice-text").putExtra("text", heard)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                },
            ))
            return
        }
        var cat = r.optString("category").takeIf { CATS.containsKey(it) } ?: "kh"
        var type = r.optString("type").takeIf { it in setOf("expense", "income", "transfer") } ?: "expense"
        if (cat in INCOME) type = "income" else if (cat in TRANSFER) type = "transfer" else if (type != "expense") cat = if (type == "income") "nt" else "nb"
        val amount = Math.round(r.optDouble("amount"))
        val name = r.optString("name").ifBlank { CATS[cat]!! }.take(80)
        val acc = r.optString("account").ifBlank { "Tiền mặt" }
        val ts = parseDate(r.optString("date")) ?: System.currentTimeMillis()
        val money = NumberFormat.getInstance(Locale("vi", "VN")).format(amount) + " ₫"
        val kind = mapOf("expense" to "Chi", "income" to "Thu", "transfer" to "Chuyển")[type]
        val whenTxt = java.text.SimpleDateFormat("HH:mm dd/MM", Locale("vi", "VN")).format(java.util.Date(ts))
        val qid = System.currentTimeMillis().toString(36)
        QuickStore.add(applicationContext, JSONObject().put("qid", qid).put("type", type).put("cat", cat).put("amount", amount)
            .put("name", name).put("acc", acc).put("ts", ts).put("note", "Nói: $heard"))
        SyncWorker.ingestSoon(applicationContext)
        val close = Runnable { if (!isFinishing) finish() }
        title.text = "✓ Đã thêm"
        show("$kind $money\n${CATS[cat]} · $name\n$acc · $whenTxt", listOf(
            "Hoàn tác" to {
                main.removeCallbacks(close)
                QuickStore.remove(applicationContext, qid)
                title.text = "Đã hoàn tác"
                show("Không thêm khoản này.", listOf("Nói lại" to { title.text = "Sổ chi tiêu · nói để thêm"; listen() }, "Đóng" to { finish() }))
            },
            "Xong" to { finish() },
        ))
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
        io.shutdownNow()
        super.onDestroy()
    }
}
