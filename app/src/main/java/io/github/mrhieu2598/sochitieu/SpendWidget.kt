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
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject

/** Home-screen widget: this month's spend, today, income and the last 7 days. */
class SpendWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) mgr.updateAppWidget(id, build(ctx))
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_REFRESH) SyncWorker.runNow(ctx)
    }

    companion object {
        private const val PREFS = "widget"
        private const val KEY = "data"
        const val ACTION_REFRESH = "io.github.mrhieu2598.sochitieu.WIDGET_REFRESH"

        fun save(ctx: Context, json: String) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json).apply()
            refreshAll(ctx)
        }

        fun refreshAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, SpendWidget::class.java))
            if (ids.isEmpty()) return
            val rv = build(ctx)
            for (id in ids) mgr.updateAppWidget(id, rv)
        }

        private fun build(ctx: Context): RemoteViews {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_spend)
            val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            if (raw == null) {
                rv.setTextViewText(R.id.w_title, ctx.getString(R.string.app_name))
                rv.setTextViewText(R.id.w_amount, "—")
                rv.setTextViewText(R.id.w_sub, "Mở app để đồng bộ Gmail")
                rv.setViewVisibility(R.id.w_chart, View.GONE)
            } else {
                try {
                    val o = JSONObject(raw)
                    rv.setTextViewText(R.id.w_title, o.optString("title"))
                    rv.setTextViewText(R.id.w_amount, o.optString("spend"))
                    rv.setTextViewText(R.id.w_sub, o.optString("sub"))
                    rv.setTextViewText(R.id.w_synced, o.optString("synced"))
                    val d = o.optJSONArray("days")
                    val l = o.optJSONArray("labels")
                    if (d != null && d.length() > 0) {
                        val days = DoubleArray(d.length()) { d.optDouble(it, 0.0) }
                        val labels = Array(d.length()) { l?.optString(it) ?: "" }
                        rv.setImageViewBitmap(R.id.w_chart, chart(ctx, days, labels))
                        rv.setViewVisibility(R.id.w_chart, View.VISIBLE)
                    }
                } catch (_: Exception) {
                }
            }
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            rv.setOnClickPendingIntent(R.id.w_root, open)
            val refresh = PendingIntent.getBroadcast(
                ctx, 1, Intent(ctx, SpendWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            rv.setOnClickPendingIntent(R.id.w_refresh, refresh)
            return rv
        }

        /** 7 white bars on the gradient, today's bar solid. */
        private fun chart(ctx: Context, v: DoubleArray, labels: Array<String>): Bitmap {
            val dp = ctx.resources.displayMetrics.density
            val w = (260 * dp).toInt()
            val h = (64 * dp).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val max = (v.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
            val n = v.size
            val labelH = 14 * dp
            val gap = w / n.toFloat()
            val bw = gap * 0.5f
            val bar = Paint(Paint.ANTI_ALIAS_FLAG)
            val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; alpha = 200; textSize = 10 * dp; textAlign = Paint.Align.CENTER
            }
            for (i in 0 until n) {
                val cx = gap * i + gap / 2
                val bh = ((h - labelH - 2 * dp) * (v[i] / max)).toFloat().coerceAtLeast(2 * dp)
                bar.color = Color.WHITE
                bar.alpha = if (i == n - 1) 255 else 130
                c.drawRoundRect(RectF(cx - bw / 2, h - labelH - bh, cx + bw / 2, h - labelH), 3 * dp, 3 * dp, bar)
                c.drawText(labels.getOrElse(i) { "" }, cx, h - 2 * dp, txt)
            }
            return bmp
        }
    }
}
