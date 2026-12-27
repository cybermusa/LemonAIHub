package com.lemonai.hub

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes a piece of speech into a small file. */
object SpeechFile {
    private const val WAIT_US = 10_000L

    fun typeOf(file: File) = if (file.extension == "wav") "audio/wav" else "audio/mp4"

    /** [base] is the file without its ending. */
    fun write(speech: ShortArray, base: File): File {
        val small = File(base.path + ".m4a")
        try {
            writeAac(speech, small)
            if (small.length() > 0) return small
        } catch (_: Exception) {
            // Some phones have no working encoder. The file is bigger then.
        }
        small.delete()
        return File(base.path + ".wav").also { it.writeBytes(wav(speech)) }
    }

    fun wav(speech: ShortArray): ByteArray {
        val size = speech.size * 2
        val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(SpeechCutter.RATE).putInt(SpeechCutter.RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
        speech.forEach { out.putShort(it) }
        return out.array()
    }

    private fun writeAac(speech: ShortArray, file: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SpeechCutter.RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 40_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        var track = -1
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            var at = 0
            var fed = false
            var idle = 0
            while (true) {
                if (!fed) {
                    val i = codec.dequeueInputBuffer(WAIT_US)
                    if (i >= 0) {
                        val buffer = codec.getInputBuffer(i)!!.order(ByteOrder.LITTLE_ENDIAN)
                        buffer.clear()
                        val n = minOf(buffer.remaining() / 2, speech.size - at)
                        buffer.asShortBuffer().put(speech, at, n)
                        val time = at * 1_000_000L / SpeechCutter.RATE
                        at += n
                        fed = at >= speech.size
                        codec.queueInputBuffer(i, 0, n * 2, time, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val o = codec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (o >= 0) {
                    idle = 0
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !isConfig && track >= 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (++idle > 300) throw IllegalStateException("The encoder does not answer")
            }
            if (track < 0) throw IllegalStateException("Nothing was encoded")
            muxer.stop()
        } finally {
            codec.release()
            muxer?.release()
        }
    }
}
