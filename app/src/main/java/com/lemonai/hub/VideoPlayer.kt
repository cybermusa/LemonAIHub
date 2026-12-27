package com.lemonai.hub

import android.app.Activity
import android.app.Dialog
import android.media.MediaPlayer
import android.widget.SeekBar
import androidx.core.view.isVisible
import com.lemonai.hub.databinding.DialogVideoBinding
import java.io.File
import java.util.Locale

/** Plays a video over the whole screen. It is on the phone already, so it never has to wait. */
class VideoPlayer(
    activity: Activity, file: File, name: String,
    onSave: () -> Unit, onShare: () -> Unit, private val onProblem: () -> Unit
) {
    private val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    private val v = DialogVideoBinding.inflate(activity.layoutInflater)
    private var player: MediaPlayer? = null
    private var ended = false
    private var dragging = false
    private val hide = Runnable { if (v.video.isPlaying && !dragging) showControls(false) }
    private val tick = object : Runnable {
        override fun run() {
            if (!dragging && !ended) showTime(v.video.currentPosition)
            v.root.postDelayed(this, 200)
        }
    }

    init {
        v.video.contentDescription = name.ifEmpty { "Video" }
        v.btnCloseVideo.setOnClickListener { dialog.dismiss() }
        v.btnSaveVideo.setOnClickListener { onSave() }
        v.btnShareVideo.setOnClickListener {
            pause()
            onShare()
        }
        v.btnPlay.setOnClickListener { if (v.video.isPlaying) pause() else play() }
        v.root.setOnClickListener { showControls(!v.controls.isVisible) }
        v.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                ended = false
                player?.seekTo(progress.toLong(), MediaPlayer.SEEK_CLOSEST)
                showTime(progress)
                showButton()
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                hideSoon()
            }
        })
        v.video.setOnPreparedListener {
            player = it
            v.seek.max = it.duration.coerceAtLeast(1)
            v.tvLength.text = clock(it.duration)
            play()
        }
        v.video.setOnCompletionListener {
            ended = true
            showTime(v.seek.max)
            showControls(true)
        }
        v.video.setOnErrorListener { _, _, _ ->
            dialog.dismiss()
            onProblem()
            true
        }
        dialog.setOnDismissListener {
            v.root.removeCallbacks(tick)
            v.root.removeCallbacks(hide)
            player = null
            v.video.stopPlayback()
        }
        dialog.setContentView(v.root)
        v.video.keepScreenOn = true
        v.video.setVideoPath(file.path)
    }

    fun show() {
        dialog.show()
        v.root.post(tick)
    }

    fun pause() {
        if (v.video.isPlaying) v.video.pause()
        showControls(true)
    }

    private fun play() {
        if (ended) v.video.seekTo(0)
        ended = false
        v.video.start()
        showControls(true)
        hideSoon()
    }

    private fun hideSoon() {
        v.root.removeCallbacks(hide)
        v.root.postDelayed(hide, 2500)
    }

    private fun showControls(on: Boolean) {
        v.controls.isVisible = on
        showButton()
        if (on) hideSoon()
    }

    private fun showButton() {
        v.btnPlay.setImageResource(if (ended) R.drawable.ic_replay else if (v.video.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        v.btnPlay.contentDescription = if (ended) "Play again" else if (v.video.isPlaying) "Pause" else "Play"
    }

    private fun showTime(ms: Int) {
        v.seek.progress = ms
        v.tvTime.text = clock(ms)
    }

    private fun clock(ms: Int) = String.format(Locale.US, "%d:%02d", ms / 60_000, ms / 1000 % 60)
}
