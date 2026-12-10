package io.github.mrhieu2598.sochitieu

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject

/** Shared data + helpers for every home-screen widget. JS pushes one JSON blob; each widget renders a part. */
object Widgets {
    private const val PREFS = "widget"
    private const val KEY = "data"
    const val ACTION_REFRESH = "io.github.mrhieu2598.sochitieu.WIDGET_REFRESH"
    const val ACTION_EYE = "io.github.mrhieu2598.sochitieu.WIDGET_EYE"
    private const val MASK = "******"

    /** Amounts are hidden on the home screen until the eye is tapped. */
    /** Each widget kind has its own eye: tapping it shows/hides only that widget's amounts. */
    fun revealed(ctx: Context, kind: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("reveal_until_$kind", 0L) > System.currentTimeMillis()

    /** Shows the amounts for 10 seconds, then a worker redraws the widget hidden again. */
    fun toggleEye(ctx: Context, kind: String) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val show = !revealed(ctx, kind)
        p.edit().putLong("reveal_until_$kind", if (show) System.currentTimeMillis() + 10_000 else 0L).apply()
        if (show) {
            val req = androidx.work.OneTimeWorkRequestBuilder<WidgetHideWorker>()
                .setInitialDelay(11, java.util.concurrent.TimeUnit.SECONDS).build()
            androidx.work.WorkManager.getInstance(ctx)
                .enqueueUniqueWork("widget_hide_$kind", androidx.work.ExistingWorkPolicy.REPLACE, req)
        }
        refreshAll(ctx)
    }

    private val kinds = listOf("main", "today", "cats", "card")

    /** Microphone: opens the app straight into Google's speech dialog; the words go to the assistant. */
    private fun mic(ctx: Context, rv: RemoteViews, tint: Int? = null) {
        if (tint != null) rv.setInt(R.id.w_mic, "setColorFilter", tint)
        val i = Intent(ctx, QuickVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        rv.setOnClickPendingIntent(
            R.id.w_mic,
            PendingIntent.getActivity(ctx, 77, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
        )
    }

    private fun eye(ctx: Context, rv: RemoteViews, kind: String, tint: Int? = null) {
        rv.setImageViewResource(R.id.w_eye, if (revealed(ctx, kind)) R.drawable.ic_eye_off else R.drawable.ic_eye)
        if (tint != null) rv.setInt(R.id.w_eye, "setColorFilter", tint)
        rv.setOnClickPendingIntent(
            R.id.w_eye,
            PendingIntent.getBroadcast(
                ctx, 10 + kinds.indexOf(kind),
                Intent(ctx, SpendWidget::class.java).setAction(ACTION_EYE).putExtra("kind", kind),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
    }

    private val providers = listOf(
        SpendWidget::class.java, TodayWidget::class.java, CategoryWidget::class.java,
        CardWidget::class.java, RecentWidget::class.java, QuickAddWidget::class.java,
    )

    fun save(ctx: Context, json: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json).apply()
        refreshAll(ctx)
    }

    fun data(ctx: Context): JSONObject? = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { JSONObject(it) }
    } catch (_: Exception) { null }

    fun refreshAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        for (p in providers) {
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, p))
            if (ids.isEmpty()) continue
            val rv = build(ctx, p) ?: continue
            for (id in ids) mgr.updateAppWidget(id, rv)
        }
    }

    fun build(ctx: Context, p: Class<*>): RemoteViews? = try {
        val d = data(ctx)
        val rv = when (p) {
            SpendWidget::class.java -> spend(ctx, d)
            TodayWidget::class.java -> today(ctx, d)
            CategoryWidget::class.java -> cats(ctx, d)
            CardWidget::class.java -> card(ctx, d)
            RecentWidget::class.java -> recent(ctx, d)
            QuickAddWidget::class.java -> RemoteViews(ctx.packageName, R.layout.widget_add).also {
                it.setOnClickPendingIntent(R.id.w_root, open(ctx, "add"))
                it.setOnClickPendingIntent(R.id.w_add, open(ctx, "add"))
            }
            else -> null
        }
        // background opacity chosen in the app (Gmail tab › Widget), 0–100 %
        if (rv != null && p != QuickAddWidget::class.java) {
            val pct = (d?.optInt("alpha", 100) ?: 100).coerceIn(0, 100)
            rv.setInt(R.id.w_bg, "setImageAlpha", pct * 255 / 100)
        }
        rv
    } catch (_: Exception) { null }

    fun open(ctx: Context, view: String): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (view.isNotEmpty()) i.putExtra("view", view)
        return PendingIntent.getActivity(
            ctx, 100 + view.hashCode() and 0xffff, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun dp(ctx: Context) = ctx.resources.displayMetrics.density

    // ---------- main widget ----------
    private fun spend(ctx: Context, o: JSONObject?): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_spend)
        if (o == null) {
            rv.setTextViewText(R.id.w_title, ctx.getString(R.string.app_name))
            rv.setTextViewText(R.id.w_amount, "—")
            rv.setTextViewText(R.id.w_today, "Mở app để đồng bộ Gmail")
            rv.setViewVisibility(R.id.w_cmp, View.GONE)
            rv.setViewVisibility(R.id.w_chart, View.GONE)
        } else {
            rv.setTextViewText(R.id.w_title, o.optString("title"))
            val show = revealed(ctx, "main")
            rv.setTextViewText(R.id.w_amount, if (show) o.optString("spend") else "$MASK ₫")
            rv.setTextViewText(R.id.w_today, "Hôm nay " + o.optString("todayShort") + "  ·  Thu " + o.optString("inc"))
            val cmp = o.optString("cmp")
            rv.setTextViewText(R.id.w_cmp, cmp)
            rv.setViewVisibility(R.id.w_cmp, if (cmp.isEmpty()) View.GONE else View.VISIBLE)
            rv.setInt(R.id.w_cmp, "setBackgroundResource", if (o.optBoolean("cmpUp")) R.drawable.chip_up else R.drawable.chip_down)
            val bal = listOfNotNull(
                o.optString("bal").ifEmpty { null }?.let { "Số dư VCB " + (if (show) it else MASK) },
                o.optString("debt").ifEmpty { null }?.let { "Nợ thẻ " + (if (show) it else MASK) },
            ).joinToString("  ·  ")
            rv.setTextViewText(R.id.w_bal, bal)
            rv.setViewVisibility(R.id.w_bal, if (bal.isEmpty()) View.GONE else View.VISIBLE)
            val s = o.optString("synced")
            rv.setTextViewText(R.id.w_synced, if (s.isEmpty()) "" else "↻ $s")
            val d = o.optJSONArray("days")
            val l = o.optJSONArray("labels")
            if (d != null && d.length() > 0) {
                val days = DoubleArray(d.length()) { d.optDouble(it, 0.0) }
                val labels = Array(d.length()) { l?.optString(it) ?: "" }
                val ds = o.optJSONArray("daysShort")
                val vals = Array(d.length()) { ds?.optString(it) ?: "" }
                if (vals.last().isEmpty() && days.last() > 0) vals[vals.size - 1] = o.optString("todayShort")
                rv.setImageViewBitmap(R.id.w_chart, bars(ctx, days, labels, vals))
                rv.setViewVisibility(R.id.w_chart, View.VISIBLE)
            }
        }
        eye(ctx, rv, "main")
        mic(ctx, rv)
        rv.setOnClickPendingIntent(R.id.w_root, open(ctx, ""))
        val refresh = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, SpendWidget::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        rv.setOnClickPendingIntent(R.id.w_refresh, refresh)
        return rv
    }

    /** Rounded bars with a soft track; each day's compact amount sits just above its bar (today amber, bold). */
    private fun bars(ctx: Context, v: DoubleArray, labels: Array<String>, vals: Array<String>): Bitmap {
        val dp = dp(ctx)
        val w = (300 * dp).toInt()
        val h = (84 * dp).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val n = v.size
        // cap the scale so one big day doesn't flatten the rest
        val sorted = v.sorted()
        val p80 = sorted[((n - 1) * 0.8).toInt()]
        val avg = v.average()
        val max = maxOf(minOf(sorted.last(), maxOf(p80 * 1.6, avg * 1.5)), 1.0)
        val labelH = 14 * dp
        val topH = 15 * dp
        val area = h - labelH - topH - 2 * dp
        val gap = w / n.toFloat()
        val bw = minOf(gap * 0.56f, 22 * dp)
        val r = bw / 2.4f
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 26 }
        val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        val shadow = 0x80000000.toInt()
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 10 * dp; textAlign = Paint.Align.CENTER
            setShadowLayer(3 * dp, 0f, dp, shadow)
        }
        val val_ = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFDE68A.toInt(); textSize = 11 * dp; textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(3 * dp, 0f, dp, shadow)
        }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; alpha = 225; textSize = 9 * dp; textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.02f
            setShadowLayer(2.5f * dp, 0f, 0.8f * dp, shadow)
        }
        val bottom = h - labelH
        for (i in 0 until n) {
            val cx = gap * i + gap / 2
            c.drawRoundRect(RectF(cx - bw / 2, bottom - area, cx + bw / 2, bottom), r, r, track)
            val bh = if (v[i] <= 0) 0f else ((area * (v[i] / max)).toFloat()).coerceIn(5 * dp, area)
            if (bh > 0) {
                val top = bottom - bh
                bar.shader = if (i == n - 1)
                    android.graphics.LinearGradient(0f, top, 0f, bottom, 0xFFFBBF24.toInt(), 0xFFF97316.toInt(), android.graphics.Shader.TileMode.CLAMP)
                else
                    android.graphics.LinearGradient(0f, top, 0f, bottom, 0xFF5EEAD4.toInt(), 0xFF38BDF8.toInt(), android.graphics.Shader.TileMode.CLAMP)
                c.drawRoundRect(RectF(cx - bw / 2, bottom - bh, cx + bw / 2, bottom), r, r, bar)
            }
            val label = vals.getOrElse(i) { "" }
            val p = if (i == n - 1) val_ else small
            if (i == n - 1) { txt.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); txt.color = 0xFFFDE68A.toInt() }
            if (v[i] > 0 && label.isNotEmpty()) {
                // shrink to fit the column if needed
                val maxW = gap - 2 * dp
                val base = p.textSize
                while (p.measureText(label) > maxW && p.textSize > 7 * dp) p.textSize -= 0.5f * dp
                val ty = (bottom - bh - 3.5f * dp).coerceAtLeast(p.textSize)
                val half = p.measureText(label) / 2
                val tx = cx.coerceIn(half + 1 * dp, w - half - 1 * dp)
                c.drawText(label, tx, ty, p)
                p.textSize = base
            }
            c.drawText(labels.getOrElse(i) { "" }, cx, h - 2 * dp, txt)
        }
        return bmp
    }

    // ---------- today ----------
    private fun today(ctx: Context, o: JSONObject?): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_today)
        rv.setTextViewText(R.id.w_today, o?.optString("today")?.ifEmpty { null } ?: "—")
        rv.setTextViewText(R.id.w_month, if (o == null) "Mở app để đồng bộ" else o.optString("title") + ": " + (if (revealed(ctx, "today")) o.optString("monthShort") else MASK))
        eye(ctx, rv, "today")
        mic(ctx, rv)
        rv.setTextViewText(R.id.w_avg, if (o == null) "" else "TB/ngày " + o.optString("avg"))
        rv.setOnClickPendingIntent(R.id.w_root, open(ctx, ""))
        rv.setOnClickPendingIntent(R.id.w_add, open(ctx, "add"))
        return rv
    }

    // ---------- categories ----------
    private val catRows = arrayOf(
        intArrayOf(R.id.w_c1, R.id.w_c1_dot, R.id.w_c1_name, R.id.w_c1_val),
        intArrayOf(R.id.w_c2, R.id.w_c2_dot, R.id.w_c2_name, R.id.w_c2_val),
        intArrayOf(R.id.w_c3, R.id.w_c3_dot, R.id.w_c3_name, R.id.w_c3_val),
        intArrayOf(R.id.w_c4, R.id.w_c4_dot, R.id.w_c4_name, R.id.w_c4_val),
    )

    private fun col(s: String, def: Int) = try { Color.parseColor(s) } catch (_: Exception) { def }

    private fun cats(ctx: Context, o: JSONObject?): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_cats)
        rv.setTextViewText(R.id.w_title, "Danh mục · " + (o?.optString("title") ?: ""))
        val cs = o?.optJSONArray("cats")
        for ((i, ids) in catRows.withIndex()) {
            val c = cs?.optJSONObject(i)
            if (c == null) {
                rv.setViewVisibility(ids[0], if (i == 0) View.VISIBLE else View.GONE)
                if (i == 0) { rv.setTextViewText(ids[2], "Chưa có chi tiêu"); rv.setTextViewText(ids[3], "") }
                continue
            }
            rv.setViewVisibility(ids[0], View.VISIBLE)
            rv.setTextColor(ids[1], col(c.optString("c"), Color.GRAY))
            rv.setTextViewText(ids[2], c.optString("n"))
            rv.setTextViewText(ids[3], c.optString("v") + "  " + c.optInt("p") + "%")
        }
        val dn = o?.optJSONArray("donut")
        val parts = ArrayList<Pair<Double, Int>>()
        if (dn != null) for (i in 0 until dn.length()) {
            val a = dn.optJSONArray(i) ?: continue
            parts.add(a.optDouble(0, 0.0) to col(a.optString(1), Color.GRAY))
        }
        rv.setImageViewBitmap(R.id.w_donut, donut(ctx, parts, if (revealed(ctx, "cats")) o?.optString("monthShort") ?: "" else "•••"))
        eye(ctx, rv, "cats", ctx.getColor(R.color.wmute))
        mic(ctx, rv, ctx.getColor(R.color.wtitle))
        rv.setOnClickPendingIntent(R.id.w_root, open(ctx, "report"))
        return rv
    }

    private fun donut(ctx: Context, parts: List<Pair<Double, Int>>, center: String): Bitmap {
        val dp = dp(ctx)
        val s = (88 * dp).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val sw = 11 * dp
        val rect = RectF(sw / 2 + dp, sw / 2 + dp, s - sw / 2 - dp, s - sw / 2 - dp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sw }
        val total = parts.sumOf { it.first }
        if (total <= 0) {
            p.color = ctx.getColor(R.color.wline); c.drawArc(rect, 0f, 360f, false, p)
        } else {
            var a = -90f
            val gapDeg = if (parts.size > 1) 2f else 0f
            for ((v, colr) in parts) {
                val sweep = (v / total * 360).toFloat()
                if (sweep <= 0f) continue
                p.color = colr
                c.drawArc(rect, a + gapDeg / 2, (sweep - gapDeg).coerceAtLeast(0.8f), false, p)
                a += sweep
            }
        }
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ctx.getColor(R.color.wink); textAlign = Paint.Align.CENTER; textSize = 13 * dp
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.drawText(center, s / 2f, s / 2f + 2 * dp, t)
        t.typeface = Typeface.DEFAULT; t.textSize = 9 * dp; t.color = ctx.getColor(R.color.wmute)
        c.drawText("đã chi", s / 2f, s / 2f + 13 * dp, t)
        return bmp
    }

    // ---------- HSBC card ----------
    private fun card(ctx: Context, o: JSONObject?): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_card)
        val c = o?.optJSONObject("card")
        val show = revealed(ctx, "card")
        eye(ctx, rv, "card", ctx.getColor(R.color.wmute))
        mic(ctx, rv, ctx.getColor(R.color.wtitle))
        if (c == null) {
            rv.setTextViewText(R.id.w_due, "—")
            rv.setTextViewText(R.id.w_status, "Chưa có sao kê")
            rv.setInt(R.id.w_status, "setBackgroundResource", R.drawable.pill_none)
            rv.setTextColor(R.id.w_status, ctx.getColor(R.color.wmute))
            rv.setTextViewText(R.id.w_debt, "Đồng bộ email sao kê HSBC để xem hạn trả")
        } else {
            val st = c.optString("status")
            val (bg, fg) = when (st) {
                "ok" -> R.drawable.pill_ok to 0xFF059669.toInt()
                "warn" -> R.drawable.pill_warn to 0xFFEA580C.toInt()
                "bad" -> R.drawable.pill_bad to 0xFFDC2626.toInt()
                else -> R.drawable.pill_none to ctx.getColor(R.color.wmute)
            }
            rv.setInt(R.id.w_status, "setBackgroundResource", bg)
            rv.setTextColor(R.id.w_status, fg)
            rv.setTextViewText(R.id.w_status, c.optString("label"))
            rv.setTextViewText(R.id.w_due, c.optString("due"))
            val amt = if (show) c.optString("amount") else MASK
            rv.setTextViewText(
                R.id.w_debt,
                if (st == "ok") "Đã trả " + (if (show) c.optString("paid") else MASK)
                else "Dư nợ ~" + amt + (if (show && c.optString("paid").let { it.isNotEmpty() && it != "0" && it != "0đ" }) " · đã trả " + c.optString("paid") else ""),
            )
        }
        rv.setOnClickPendingIntent(R.id.w_root, open(ctx, "home"))
        return rv
    }

    // ---------- recent ----------
    private val recRows = arrayOf(
        intArrayOf(R.id.w_r1, R.id.w_r1_name, R.id.w_r1_sub, R.id.w_r1_amt),
        intArrayOf(R.id.w_r2, R.id.w_r2_name, R.id.w_r2_sub, R.id.w_r2_amt),
        intArrayOf(R.id.w_r3, R.id.w_r3_name, R.id.w_r3_sub, R.id.w_r3_amt),
        intArrayOf(R.id.w_r4, R.id.w_r4_name, R.id.w_r4_sub, R.id.w_r4_amt),
    )

    private fun recent(ctx: Context, o: JSONObject?): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_recent)
        val rs = o?.optJSONArray("recent")
        val n = rs?.length() ?: 0
        rv.setViewVisibility(R.id.w_empty, if (n == 0) View.VISIBLE else View.GONE)
        for ((i, ids) in recRows.withIndex()) {
            val r = if (i < n) rs?.optJSONObject(i) else null
            if (r == null) { rv.setViewVisibility(ids[0], View.GONE); continue }
            rv.setViewVisibility(ids[0], View.VISIBLE)
            rv.setTextViewText(ids[1], r.optString("n"))
            rv.setTextViewText(ids[2], r.optString("s"))
            rv.setTextViewText(ids[3], r.optString("a"))
            rv.setTextColor(ids[3], ctx.getColor(if (r.optBoolean("inc")) R.color.winc else R.color.wink))
        }
        rv.setOnClickPendingIntent(R.id.w_root, open(ctx, "list"))
        rv.setOnClickPendingIntent(R.id.w_add, open(ctx, "add"))
        mic(ctx, rv, ctx.getColor(R.color.wtitle))
        return rv
    }
}

abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val rv = Widgets.build(ctx, javaClass) ?: return
        for (id in ids) mgr.updateAppWidget(id, rv)
    }
}

/** Main widget: this month's spend, today, income, vs last month and the last 7 days. */
class SpendWidget : BaseWidget() {
    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == Widgets.ACTION_REFRESH) SyncWorker.runNow(ctx)
        if (intent.action == Widgets.ACTION_EYE) Widgets.toggleEye(ctx, intent.getStringExtra("kind") ?: "main")
    }

    companion object {
        fun save(ctx: Context, json: String) = Widgets.save(ctx, json)
        fun refreshAll(ctx: Context) = Widgets.refreshAll(ctx)
    }
}

class TodayWidget : BaseWidget()
class CategoryWidget : BaseWidget()
class CardWidget : BaseWidget()
class RecentWidget : BaseWidget()
class QuickAddWidget : BaseWidget()

class WidgetHideWorker(ctx: Context, params: androidx.work.WorkerParameters) : androidx.work.Worker(ctx, params) {
    override fun doWork(): Result {
        Widgets.refreshAll(applicationContext)
        return Result.success()
    }
}
