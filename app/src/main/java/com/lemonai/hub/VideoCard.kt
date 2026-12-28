package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.core.view.isVisible
import com.lemonai.hub.databinding.ViewVideoBinding
import java.io.File
import java.util.Locale

/** A video that plays inside the chat, with all of its buttons. */
@SuppressLint("ViewConstructor")
class VideoCard(context: Context, val id: String, private val name: String, private val host: Host) :
    FrameLayout(context), TextureView.SurfaceTextureListener {

    interface Host {
        /** Gives [action] the video as soon as it is on the phone. */
        fun withVideo(id: String, action: (File) -> Unit)
        fun saveVideo(id: String)
        /** Shows it over the whole screen, and tells [back] in the end where it was. */
        fun fullScreen(id: String, name: String, at: Int, muted: Boolean, back: (Int, Boolean) -> Unit)
        fun cannotPlay()
        /** Only one video plays at a time. */
        fun started(card: VideoCard)
    }

    private val v = ViewVideoBinding.inflate(LayoutInflater.from(context), this)
    private var player: MediaPlayer? = null
    private var ready = false
    private var ended = false
    private var dragging = false
    private var startAt = 0
    var muted = false
        private set
    val isPlaying: Boolean get() = ready && player?.isPlaying == true

    private val hide = Runnable { if (isPlaying && !dragging) showControls(false) }
    private val tick = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            if (!dragging) showTime(player?.currentPosition ?: 0)
            postDelayed(this, 250)
        }
    }
    private val sound = SoundFocus(context) { pause() }

    init {
        setBackgroundResource(R.drawable.bg_picture)
        clipToOutline = true
        contentDescription = name.ifEmpty { "Video" }
        v.film.surfaceTextureListener = this
        setOnClickListener { if (isPlaying) showControls(!v.bar.isVisible) else toggle() }
        v.btnBigPlay.setOnClickListener { toggle() }
        v.btnPlayHere.setOnClickListener { toggle() }
        v.btnStopHere.setOnClickListener { stop() }
        v.btnMuteHere.setOnClickListener { mute(!muted) }
        v.btnSaveHere.setOnClickListener { host.saveVideo(id) }
        v.btnFullHere.setOnClickListener {
            val at = if (ready && !ended) player?.currentPosition ?: 0 else 0
            pause()
            host.fullScreen(id, name, at, muted) { where, quiet ->
                mute(quiet)
                if (ready) seekTo(where) else startAt = where
            }
        }
        v.seekHere.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && ready) seekTo(progress)
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                // The list must not scroll away under the finger.
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                hideSoon()
            }
        })
        v.seekHere.isEnabled = false
        showButtons()
    }

    /** Shows the still in exactly the size of the card. */
    fun still(width: Int, height: Int) {
        Pictures.show(v.still, id, width, height)
        // In a flat card the big button moves up, away from the line of the time.
        val density = resources.displayMetrics.density
        v.btnBigPlay.translationY = -((230 * density - height) / 2.5f).coerceIn(0f, 34 * density)
    }

    private fun toggle() {
        when {
            isPlaying -> pause()
            ready -> play()
            player == null -> host.withVideo(id, ::load)
        }
    }

    private fun load(file: File) {
        if (player != null) return
        host.started(this)
        val p = MediaPlayer()
        player = p
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        p.setOnPreparedListener {
            ready = true
            v.seekHere.isEnabled = true
            v.seekHere.max = p.duration.coerceAtLeast(1)
            mute(muted)
            fitFilm(p.videoWidth, p.videoHeight)
            if (startAt > 0) seekTo(startAt)
            startAt = 0
            play()
        }
        p.setOnVideoSizeChangedListener { _, w, h -> fitFilm(w, h) }
        p.setOnInfoListener { _, what, _ ->
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) v.still.isVisible = false
            false
        }
        p.setOnCompletionListener {
            ended = true
            keepScreenOn = false
            sound.leave()
            showTime(v.seekHere.max)
            showControls(true)
        }
        p.setOnErrorListener { _, _, _ ->
            stop()
            host.cannotPlay()
            true
        }
        try {
            p.setDataSource(file.path)
            v.film.isVisible = true
            v.film.surfaceTexture?.let { p.setSurface(Surface(it)) }
            p.prepareAsync()
        } catch (_: Exception) {
            stop()
            host.cannotPlay()
        }
    }

    private fun play() {
        val p = player ?: return
        host.started(this)
        if (ended) p.seekTo(0)
        ended = false
        if (!muted) sound.take()
        p.start()
        keepScreenOn = true
        showControls(true)
        removeCallbacks(tick)
        post(tick)
    }

    fun pause() {
        if (isPlaying) player?.pause()
        keepScreenOn = false
        sound.leave()
        showControls(true)
    }

    /** Back to the still at the beginning. The video is let go. */
    fun stop() {
        removeCallbacks(tick)
        removeCallbacks(hide)
        player?.release()
        player = null
        ready = false
        ended = false
        keepScreenOn = false
        sound.leave()
        v.still.isVisible = true
        v.film.isVisible = false
        v.seekHere.isEnabled = false
        showTime(0)
        showControls(true)
    }

    private fun mute(on: Boolean) {
        muted = on
        val volume = if (on) 0f else 1f
        player?.setVolume(volume, volume)
        if (on) sound.leave() else if (isPlaying) sound.take()
        showButtons()
    }

    private fun seekTo(ms: Int) {
        ended = false
        player?.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
        showTime(ms)
        showButtons()
    }

    private fun hideSoon() {
        removeCallbacks(hide)
        postDelayed(hide, 2500)
    }

    private fun showControls(on: Boolean) {
        v.bar.isVisible = on
        showButtons()
        if (on) hideSoon()
    }

    private fun showButtons() {
        val sign = if (ended) R.drawable.ic_replay else if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val says = if (ended) "Play again" else if (isPlaying) "Pause" else "Play"
        v.btnPlayHere.setImageResource(sign)
        v.btnPlayHere.contentDescription = says
        v.btnBigPlay.setImageResource(sign)
        v.btnBigPlay.isVisible = !isPlaying
        v.btnMuteHere.setImageResource(if (muted) R.drawable.ic_muted else R.drawable.ic_sound)
        v.btnMuteHere.contentDescription = if (muted) "Unmute" else "Mute"
        v.btnStopHere.isEnabled = player != null
        v.btnStopHere.alpha = if (player != null) 1f else 0.5f
    }

    private fun showTime(ms: Int) {
        v.seekHere.progress = ms
        v.tvTimeHere.text = if (ready) "${clock(ms)} / ${clock(v.seekHere.max)}" else ""
    }

    /** The whole video, also when the card has another shape. */
    private fun fitFilm(w: Int, h: Int) {
        val room = layoutParams ?: return
        if (w <= 0 || h <= 0 || room.width <= 0 || room.height <= 0) return
        val scale = minOf(room.width.toFloat() / w, room.height.toFloat() / h)
        // One pixel more or less would only be a line at the side.
        fun side(value: Int, full: Int) = (value * scale).toInt().let { if (full - it <= 3) full else it }
        v.film.layoutParams = LayoutParams(side(w, room.width), side(h, room.height), Gravity.CENTER)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val p = player ?: return
        p.setSurface(Surface(texture))
        // Draws the picture again where it stopped.
        if (ready && !p.isPlaying) p.seekTo(p.currentPosition.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        player?.setSurface(null)
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // A row that is only drawn again comes back at once.
        handler?.post { if (!isAttachedToWindow) pause() } ?: pause()
    }

    companion object {
        fun clock(ms: Int) = String.format(Locale.US, "%d:%02d", ms / 60_000, ms / 1000 % 60)
    }
}

/** Music of other apps waits while a video has sound. */
class SoundFocus(context: Context, onLost: () -> Unit) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var has = false
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLost() }
        .build()

    fun take() {
        if (!has) has = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun leave() {
        if (has) audio.abandonAudioFocusRequest(request)
        has = false
    }
}
