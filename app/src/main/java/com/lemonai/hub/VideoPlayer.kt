package com.lemonai.hub

import android.app.Activity
import android.app.Dialog
import android.media.MediaPlayer
import android.widget.SeekBar
import com.lemonai.hub.databinding.DialogVideoBinding
import java.io.File

/** Plays a video over the whole screen. It is on the phone already, so it never has to wait. */
class VideoPlayer(
    activity: Activity, file: File, name: String,
    private val startAt: Int, private var muted: Boolean, private val onSave: () -> Unit, private val onShare: () -> Unit,
    private val onProblem: () -> Unit, private val onClose: (Int, Boolean) -> Unit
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

    private var controls = true

    init {
        v.video.contentDescription = name.ifEmpty { "Video" }
        v.btnCloseVideo.setOnClickListener { dialog.dismiss() }
        v.btnSaveVideo.setOnClickListener { onSave() }
        v.btnShareVideo.setOnClickListener {
            pause()
            onShare()
        }
        v.btnStop.setOnClickListener {
            pause()
            ended = false
            player?.seekTo(0, MediaPlayer.SEEK_CLOSEST)
            showTime(0)
            showButton()
        }
        v.btnMute.setOnClickListener { mute(!muted) }
        v.btnPlay.setOnClickListener { if (v.video.isPlaying) pause() else play() }
        v.root.setOnClickListener { showControls(!controls) }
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
            v.tvLength.text = VideoCard.clock(it.duration)
            mute(muted)
            if (startAt > 0) it.seekTo(startAt.toLong(), MediaPlayer.SEEK_CLOSEST)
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
            onClose(if (ended || player == null) 0 else v.video.currentPosition, muted)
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

    private fun mute(on: Boolean) {
        muted = on
        val volume = if (on) 0f else 1f
        player?.setVolume(volume, volume)
        v.btnMute.setImageResource(if (on) R.drawable.ic_muted else R.drawable.ic_sound)
        v.btnMute.contentDescription = if (on) "Unmute" else "Mute"
    }

    private fun hideSoon() {
        v.root.removeCallbacks(hide)
        v.root.postDelayed(hide, 2500)
    }

    private fun showControls(on: Boolean) {
        controls = on
        VideoCard.fade(v.controls, on)
        showButton()
        if (on) hideSoon()
    }

    private fun showButton() {
        v.btnPlay.setImageResource(if (ended) R.drawable.ic_replay else if (v.video.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        v.btnPlay.contentDescription = if (ended) "Play again" else if (v.video.isPlaying) "Pause" else "Play"
    }

    private fun showTime(ms: Int) {
        v.seek.progress = ms
        v.tvTime.text = VideoCard.clock(ms)
    }
}
