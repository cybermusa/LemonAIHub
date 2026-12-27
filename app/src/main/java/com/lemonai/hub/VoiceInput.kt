package com.lemonai.hub

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File

/**
 * Writes down what the user says with the phone's own speech service. A phone without one, or
 * without the language, can [record] instead, and [Listener.onRecording] gets the file.
 */
class VoiceInput(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** The phone cannot write down speech itself. [record] still works. */
        fun onUnavailable()
        /** [recording] is true when the user has to say when the recording ends. */
        fun onStarted(recording: Boolean)
        /** Called again and again while the user speaks, each time with everything said so far. */
        fun onText(text: String)
        fun onRecording(file: File)
        /** Always the last call, except that [onRecording] follows a recording. */
        fun onEnded(problem: String?)
    }

    private var recognizer: SpeechRecognizer? = null
    private var recorder: MediaRecorder? = null
    private val file = File(context.cacheDir, "voice.m4a")

    val active: Boolean get() = recognizer != null || recorder != null

    fun start(language: String) {
        val service = findService()
        if (service == null) listener.onUnavailable() else listen(service, language)
    }

    /** Ends the listening and uses what was said. */
    fun finish() {
        recognizer?.stopListening()
        if (recorder != null) {
            val good = release()
            listener.onEnded(if (good) null else "Nothing was recorded")
            if (good) listener.onRecording(file)
        }
    }

    fun cancel() {
        recognizer?.destroy()
        recognizer = null
        release()
    }

    private fun findService(): ComponentName? {
        val found = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { it.serviceInfo }
        return listOf("com.google.android.googlequicksearchbox", "com.google.android.as", "com.google.android.tts")
            .firstNotNullOfOrNull { wanted -> found.firstOrNull { it.packageName == wanted } }
            ?.let { ComponentName(it.packageName, it.name) }
            ?: found.firstOrNull()?.let { ComponentName(it.packageName, it.name) }
    }

    private fun listen(service: ComponentName, language: String) {
        val r = SpeechRecognizer.createSpeechRecognizer(context, service)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            private fun show(results: Bundle?) {
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(listener::onText)
            }

            override fun onPartialResults(partialResults: Bundle?) = show(partialResults)

            override fun onResults(results: Bundle?) {
                if (recognizer !== r) return
                show(results)
                cancel()
                listener.onEnded(null)
            }

            override fun onError(error: Int) {
                if (recognizer !== r) return
                cancel()
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listener.onEnded("Did not hear anything")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> listener.onEnded("Voice input needs the internet")
                    // The service is there but does not work, or does not know the language.
                    else -> listener.onUnavailable()
                }
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        if (language.isNotEmpty()) intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        listener.onStarted(recording = false)
        try {
            r.startListening(intent)
        } catch (_: SecurityException) {
            cancel()
            listener.onUnavailable()
        }
    }

    @Suppress("DEPRECATION")
    fun record() {
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            file.delete()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(64_000)
            r.setMaxDuration(MAX_MS)
            r.setOutputFile(file.path)
            r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) finish() }
            r.prepare()
            r.start()
            recorder = r
            listener.onStarted(recording = true)
        } catch (_: Exception) {
            // Another app can hold the microphone.
            r.release()
            listener.onEnded("The microphone could not be opened")
        }
    }

    private fun release(): Boolean {
        val r = recorder ?: return false
        recorder = null
        return try {
            r.stop()
            file.length() > 0
        } catch (_: RuntimeException) {
            // Stopped before any sound came in.
            false
        } finally {
            r.release()
        }
    }

    private companion object {
        const val MAX_MS = 180_000
    }
}
