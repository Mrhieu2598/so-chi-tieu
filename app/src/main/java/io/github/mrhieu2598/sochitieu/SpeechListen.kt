package io.github.mrhieu2598.sochitieu

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * In-app speech recognition that stops by itself: once words have been heard and nothing new
 * arrives for [SILENCE_MS], it stops and hands back the text (Google's dialog can keep listening
 * until the mic is tapped). Needs RECORD_AUDIO; callers fall back to the dialog without it.
 */
class SpeechListen(
    private val ctx: Context,
    private val onPartial: (String) -> Unit,
    private val onDone: (String?) -> Unit,
    private val onFail: (String) -> Unit,
) {
    companion object {
        const val SILENCE_MS = 1400L
        const val NOTHING_MS = 7000L
        const val MAX_MS = 20000L
        fun available(ctx: Context) = SpeechRecognizer.isRecognitionAvailable(ctx)
    }

    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var text = ""
    private var lastChange = 0L
    private var started = 0L
    private var finished = false
    private var stopping = false

    private val tick = object : Runnable {
        override fun run() {
            if (finished) return
            val now = SystemClock.elapsedRealtime()
            when {
                text.isNotEmpty() && now - lastChange > SILENCE_MS -> stop()
                text.isEmpty() && now - started > NOTHING_MS -> finish(null)
                now - started > MAX_MS -> stop()
            }
            if (!finished) main.postDelayed(this, 200)
        }
    }

    fun start() {
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        sr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() { lastChange = SystemClock.elapsedRealtime() }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (t.isNotEmpty() && t != text) { text = t; lastChange = SystemClock.elapsedRealtime(); onPartial(t) }
            }
            override fun onResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                finish(t.ifEmpty { text }.ifEmpty { null })
            }
            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> { cleanup(); onFail("perm") }
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT ->
                        finish(text.ifEmpty { null })
                    else -> if (text.isNotEmpty()) finish(text) else { cleanup(); onFail("err$error") }
                }
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
        }
        started = SystemClock.elapsedRealtime()
        lastChange = started
        r.startListening(i)
        main.postDelayed(tick, 200)
    }

    /** Stop listening and use what has been heard so far. */
    fun stop() {
        if (finished || stopping) return
        stopping = true
        try { sr?.stopListening() } catch (_: Exception) {}
        // some engines never call back after stop: deliver what we have
        main.postDelayed({ finish(text.ifEmpty { null }) }, 1500)
    }

    fun cancel() { if (!finished) { finished = true; cleanup() } }

    private fun finish(t: String?) {
        if (finished) return
        finished = true
        cleanup()
        onDone(t)
    }

    private fun cleanup() {
        main.removeCallbacks(tick)
        try { sr?.destroy() } catch (_: Exception) {}
        sr = null
    }
}
