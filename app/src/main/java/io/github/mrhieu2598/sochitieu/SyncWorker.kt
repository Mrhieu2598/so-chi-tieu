package io.github.mrhieu2598.sochitieu

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Hourly Gmail sync without the app open: loads the same page in an off-screen
 * WebView with #bg, which syncs silently (no sign-in UI) and calls bgDone().
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        if (MainActivity.inForeground) return Result.success() // the open app syncs itself
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        var web: WebView? = null
        var bridge: Bridge? = null
        main.post {
            try {
                val w = WebView(applicationContext)
                Pages.setup(applicationContext, w) { }
                val b = Bridge(applicationContext, w, null) { done.countDown() }
                w.addJavascriptInterface(b, "AndroidBridge")
                w.resumeTimers()
                w.loadUrl(Pages.START_URL + (if (inputData.getString("mode") == "ingest") "#bgn" else "#bg"))
                web = w
                bridge = b
            } catch (e: Throwable) {
                done.countDown()
            }
        }
        done.await(5, TimeUnit.MINUTES)
        main.post {
            web?.destroy()
            bridge?.io?.shutdownNow()
        }
        SpendWidget.refreshAll(applicationContext)
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "gmail-sync-hourly"
        private const val NOW = "gmail-sync-now"

        private fun constraints() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(ctx: Context, on: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (on) {
                val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                    .setConstraints(constraints())
                    .build()
                wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
            } else {
                wm.cancelUniqueWork(PERIODIC)
            }
        }

        /** A bank notification arrived: turn it into a transaction soon (batched). */
        fun ingestSoon(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(androidx.work.workDataOf("mode" to "ingest"))
                .setInitialDelay(20, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("notif-ingest", ExistingWorkPolicy.KEEP, req)
        }

        fun runNow(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints()).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
        }
    }
}
