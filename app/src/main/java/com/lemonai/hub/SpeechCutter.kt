package com.lemonai.hub

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Cuts speech into pieces at the pauses while it is still being recorded, so that each piece can
 * be written down at once. Works on frames of [FRAME] samples.
 */
class SpeechCutter {
    private val frames = ArrayList<ShortArray>()
    private val loud = ArrayList<Double>()
    private var speech = 0
    private var silence = 0
    private var floor = -1.0
    private var anything = false

    /** How loud the last frame was, from 0 to 1. */
    var level = 0f
        private set

    /** Returns a finished piece, or null while it goes on. */
    fun add(frame: ShortArray): ShortArray? {
        val rms = sqrt(frame.sumOf { it.toDouble() * it } / frame.size)
        level = ((20 * log10(maxOf(rms, 1.0)) - 36) / 40).toFloat().coerceIn(0f, 1f)
        // The quietest sound so far is the room. It rises slowly, in case the room gets louder.
        floor = if (floor < 0) minOf(rms, 300.0) else minOf(rms, floor * 1.004 + 0.1)
        val speaking = rms > maxOf(floor * 2.3, 110.0)
        frames += frame
        loud += rms
        if (speaking) {
            speech++
            silence = 0
        } else silence++
        if (speech == 0) {
            // Nothing said yet. Only a little of the silence stays in front of the first word.
            while (frames.size > if (anything) LEAD else MAX) drop()
            return null
        }
        if (speech < MIN_SPEECH) {
            // A knock or a click, not a word.
            if (silence > MAX_PAUSE) forget()
            return null
        }
        if (silence >= PAUSE && frames.size >= MIN) return take(frames.size - silence + LEAD)
        if (frames.size >= MAX) {
            // No pause for a long time, so the quietest moment has to do.
            val from = frames.size - LOOK_BACK
            return take((from until frames.size).minBy { loud[it] } + 1)
        }
        return null
    }

    /** What is left when the user stops. */
    fun finish(): ShortArray? {
        if (frames.isEmpty() || (anything && speech < 3)) return null
        // Very quiet speech is not recognized as such. It is better to try than to lose it.
        if (speech == 0 && frames.size < 10) return null
        return take(frames.size)
    }

    private fun take(count: Int): ShortArray {
        val n = count.coerceIn(1, frames.size)
        val out = ShortArray(n * FRAME)
        for (i in 0 until n) frames[i].copyInto(out, i * FRAME)
        repeat(n) { drop() }
        speech = loud.count { it > maxOf(floor * 2.3, 110.0) }
        silence = if (speech == 0) frames.size else 0
        anything = true
        return out
    }

    private fun drop() {
        frames.removeAt(0)
        loud.removeAt(0)
    }

    private fun forget() {
        while (frames.size > LEAD) drop()
        speech = 0
    }

    companion object {
        const val RATE = 16_000
        /** A tenth of a second. */
        const val FRAME = 1_600
        private const val LEAD = 3
        private const val MIN_SPEECH = 4
        private const val PAUSE = 5
        private const val MAX_PAUSE = 15
        private const val MIN = 20
        private const val MAX = 90
        private const val LOOK_BACK = 20
    }
}
