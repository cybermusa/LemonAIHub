package com.lemonai.hub

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Reads an answer aloud with the voices of the phone. Bangla and English parts get their own voice. */
class Reader(private val context: Context, private val listener: Listener) {
    interface Listener {
        /** [id] is the answer that is being read now, or null. */
        fun onReading(id: Long?)
        /** [language] is the name of the voice that is missing, or null when the phone cannot read at all. */
        fun onNoVoice(language: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    // Music and calls have the last word.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(sound)
        .setOnAudioFocusChangeListener({ if (it <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop() }, main).build()
    private var engine: TextToSpeech? = null
    private var ready = false
    private var waiting: (() -> Unit)? = null
    private var run = 0

    var reading: Long? = null
        private set(value) {
            if (field == value) return
            field = value
            listener.onReading(value)
        }

    fun read(id: Long, markdown: String) {
        stop()
        val parts = parts(markdown)
        if (parts.isEmpty()) return
        reading = id
        val now = ++run
        val start = { if (now == run) speak(parts, now) }
        if (ready) start() else {
            waiting = start
            if (engine == null) engine = TextToSpeech(context) { status ->
                main.post {
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) {
                        engine?.setAudioAttributes(sound)
                        waiting?.invoke()
                    } else {
                        engine = null
                        if (reading != null) listener.onNoVoice(null)
                        stop()
                    }
                    waiting = null
                }
            }
        }
    }

    fun stop() {
        run++
        waiting = null
        if (reading != null) {
            engine?.stop()
            audio.abandonAudioFocusRequest(focus)
        }
        reading = null
    }

    fun close() {
        run++
        reading.let { if (it != null) audio.abandonAudioFocusRequest(focus) }
        engine?.shutdown()
        engine = null
        ready = false
    }

    private fun speak(parts: List<Part>, now: Int) {
        val tts = engine ?: return
        val voices = parts.map { it.bangla }.distinct().associateWith { bangla ->
            (if (bangla) listOf(Locale("bn", "BD"), Locale("bn", "IN")) else listOf(Locale.US, Locale.UK)).firstOrNull { tts.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
        }
        val missing = voices.filter { it.value == null }.keys
        if (missing.isNotEmpty()) listener.onNoVoice(if (true in missing) "Bangla" else "English")
        val able = parts.filter { voices[it.bangla] != null }
        if (able.isEmpty()) return stop()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun ended(id: String?) = main.post { if (now == run && id == "$now/${able.size - 1}") stop() }
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { ended(id) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { ended(id) }
            override fun onError(id: String?, code: Int) { ended(id) }
        })
        audio.requestAudioFocus(focus)
        able.forEachIndexed { i, p ->
            tts.setLanguage(voices[p.bangla])
            tts.speak(p.text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$now/$i")
        }
    }

    data class Part(val text: String, val bangla: Boolean)

    companion object {
        private const val MAX = 400

        /** What is good to listen to. Nobody wants to hear code, addresses and signs. */
        fun parts(markdown: String): List<Part> {
            val text = MarkdownText.parse(markdown).joinToString("\n") { s ->
                when (s) {
                    is MarkdownText.Text -> spoken(s.text)
                    is MarkdownText.Code -> if (s.lang == MarkdownText.WRITING) spoken(s.body) else ""
                    is MarkdownText.Table -> s.rows.joinToString("\n") { row -> spoken(row.filter { it.isNotBlank() }.joinToString(", ")) }
                    is MarkdownText.Row -> s.body.joinToString("\n") { if (it is MarkdownText.Text) spoken(it.text) else "" }
                    is MarkdownText.Ask -> spoken((listOf(s.question) + s.options).joinToString("\n"))
                    else -> ""
                }
            }
            val parts = mutableListOf<Part>()
            for (line in text.lines()) for (sentence in line.split(Regex("(?<=[.!?।])\\s+"))) {
                var rest = sentence.trim()
                while (rest.any { it.isLetterOrDigit() }) {
                    val cut = if (rest.length <= MAX) rest.length else rest.lastIndexOf(' ', MAX).takeIf { it > 0 } ?: MAX
                    val piece = rest.take(cut).trim()
                    rest = rest.drop(cut).trim()
                    if (piece.none { it.isLetterOrDigit() }) continue
                    // The Bangla voices also read the English words of a Bangla sentence.
                    val bangla = piece.any { it in '\u0980'..'\u09FF' }
                    val last = parts.lastOrNull()
                    if (last != null && last.bangla == bangla && last.text.length + piece.length < MAX) parts[parts.size - 1] = Part("${last.text}\n$piece", bangla)
                    else parts += Part(piece, bangla)
                }
            }
            return parts
        }

        private fun spoken(text: String) = MarkdownText.style(text, 0, android.graphics.Typeface.MONOSPACE).toString()
            .replace(Regex("https?://\\S+"), " ").replace(Regex("[•◦*_#`|]"), " ").replace(Regex("[ \\t]+"), " ")
    }
}
