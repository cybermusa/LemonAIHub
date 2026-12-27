package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Listens until the user is done. The phone's own speech service writes the words down. A phone
 * without one, or without the language, can [record] instead: then [Listener.onPart] gets one
 * piece after the other while the user goes on speaking.
 */
class VoiceInput(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** The phone cannot write down speech itself. [record] still works. */
        fun onUnavailable()
        fun onStarted()
        /** From 0 to 1, about ten times a second. */
        fun onLevel(level: Float)
        /** Everything that the phone's service has understood since the start, again and again. */
        fun onText(text: String)
        fun onPart(file: File)
        /** Always the last call, unless it was cancelled. */
        fun onEnded(problem: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var service: ComponentName? = null
    private var language = ""
    private var done = ""
    private var quiet = 0
    private var finishing = false

    /** One recording. The thread stops when [on] is false, and says nothing more when [heard] is false. */
    private class Recording {
        @Volatile var on = true
        @Volatile var heard = true
    }
    private var recording: Recording? = null

    val active: Boolean get() = recognizer != null || recording != null

    fun start(language: String) {
        val found = findService()
        if (found == null) return listener.onUnavailable()
        service = found
        this.language = language
        done = ""
        quiet = 0
        finishing = false
        listener.onStarted()
        listen()
    }

    /** Ends the listening and uses what was said. */
    fun finish() {
        finishing = true
        recognizer?.stopListening()
        recording?.on = false
    }

    fun cancel() {
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        recording?.let {
            it.heard = false
            it.on = false
        }
        recording = null
    }

    private fun findService(): ComponentName? {
        val found = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { it.serviceInfo }
        return listOf("com.google.android.googlequicksearchbox", "com.google.android.as", "com.google.android.tts")
            .firstNotNullOfOrNull { wanted -> found.firstOrNull { it.packageName == wanted } }
            ?.let { ComponentName(it.packageName, it.name) }
            ?: found.firstOrNull()?.let { ComponentName(it.packageName, it.name) }
    }

    /** The service stops at every pause, so it is started again until the user is done. */
    private fun listen() {
        val r = SpeechRecognizer.createSpeechRecognizer(context, service)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            private fun textIn(results: Bundle?) =
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

            private fun join(more: String) = "$done $more".trim()

            override fun onPartialResults(partialResults: Bundle?) {
                if (recognizer === r) textIn(partialResults).let { if (it.isNotEmpty()) listener.onText(join(it)) }
            }

            override fun onResults(results: Bundle?) {
                if (recognizer !== r) return
                val text = textIn(results)
                quiet = if (text.isEmpty()) quiet + 1 else 0
                done = join(text)
                listener.onText(done)
                goOn(null)
            }

            override fun onError(error: Int) {
                if (recognizer !== r) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        quiet++
                        goOn("Did not hear anything")
                    }
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> end("Voice input needs the internet")
                    // The service is there but does not work, or does not know the language.
                    else -> if (done.isNotEmpty()) end(null) else {
                        cancel()
                        listener.onUnavailable()
                    }
                }
            }

            private fun goOn(problem: String?) {
                if (finishing || quiet >= 2) return end(if (done.isEmpty()) problem else null)
                r.destroy()
                recognizer = null
                listen()
            }

            override fun onRmsChanged(rmsdB: Float) = listener.onLevel(((rmsdB + 2) / 12).coerceIn(0f, 1f))
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        if (language.isNotEmpty()) intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        try {
            r.startListening(intent)
        } catch (_: SecurityException) {
            cancel()
            listener.onUnavailable()
        }
    }

    private fun end(problem: String?) {
        cancel()
        listener.onEnded(problem)
    }

    fun record() {
        finishing = false
        val now = Recording()
        recording = now
        listener.onStarted()
        val dir = File(context.cacheDir, "voice").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000L) it.delete() }
        fun tell(action: () -> Unit) = main.post { if (now.heard) action() }
        thread(name = "voice") {
            val problem = try {
                recordTo(now, dir) { part, level ->
                    if (level != null) tell { listener.onLevel(level) }
                    if (part != null) tell { listener.onPart(part) }
                }
                null
            } catch (_: Exception) {
                // Another app can hold the microphone.
                "The microphone could not be opened"
            }
            tell {
                recording = null
                listener.onEnded(problem)
            }
        }
    }

    /** The user has allowed the microphone before this is called. */
    @SuppressLint("MissingPermission")
    private fun recordTo(now: Recording, dir: File, onNews: (File?, Float?) -> Unit) {
        val least = AudioRecord.getMinBufferSize(SpeechCutter.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Room for two seconds, because writing a piece into a file takes a moment.
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SpeechCutter.RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(least, SpeechCutter.RATE * 4)
        )
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED)
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val cutter = SpeechCutter()
            fun give(piece: ShortArray?) {
                if (piece != null && now.heard) onNews(SpeechFile.write(piece, File(dir, "part-${number.incrementAndGet()}-${System.currentTimeMillis()}")), null)
            }
            while (now.on) {
                val frame = ShortArray(SpeechCutter.FRAME)
                var n = 0
                while (n < frame.size) {
                    val got = mic.read(frame, n, frame.size - n)
                    check(got >= 0)
                    n += got
                }
                val piece = cutter.add(frame)
                onNews(null, cutter.level)
                give(piece)
            }
            give(cutter.finish())
        } finally {
            mic.release()
        }
    }

    private companion object {
        val number = AtomicInteger()
    }
}
