package com.monet.chat

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/** Result of a finished recording: container mime + the encoded file. */
class VoiceNote(val file: File, val mime: String, val durationSec: Int)

/**
 * Voice note recorder for 1.x interoperability.
 * Android 10+ records WebM/Opus (same as the web client's `audio/webm;codecs=opus`);
 * older systems fall back to MP4/AAC, which browsers also play. If the WebM/Opus
 * combination is unsupported on a device we fall back to AAC as well.
 */
class VoiceRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var startedAt = 0L
    private var target: File? = null
    private var mime = "audio/mp4"

    val active: Boolean get() = recorder != null

    fun start() {
        stop(cancel = true)
        val dir = File(context.filesDir, "voice").apply { mkdirs() }
        val f = File(dir, "rec-${System.currentTimeMillis()}")
        startedAt = System.currentTimeMillis()
        target = f
        try {
            startWith(f, MediaRecorder.OutputFormat.WEBM, MediaRecorder.AudioEncoder.OPUS, "audio/webm")
        } catch (e: Exception) {
            try { startWith(f, MediaRecorder.OutputFormat.MPEG_4, MediaRecorder.AudioEncoder.AAC, "audio/mp4") }
            catch (e2: Exception) { target = null; throw e2 }
        }
    }

    private fun startWith(f: File, format: Int, encoder: Int, m: String) {
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(format)
            r.setAudioEncoder(encoder)
            r.setAudioSamplingRate(48000)
            r.setAudioEncodingBitRate(if (encoder == MediaRecorder.AudioEncoder.OPUS) 32000 else 48000)
            r.setAudioChannels(1)
            r.setMaxDuration(10 * 60 * 1000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            runCatching { r.release() }
            throw e
        }
        recorder = r
        mime = m
    }

    /** Stops recording. Returns null when cancelled, too short, or nothing was recorded. */
    fun stop(cancel: Boolean): VoiceNote? {
        val r = recorder ?: return null
        recorder = null
        val elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000.0)
        var ok = false
        try {
            r.stop()
            ok = true
        } catch (_: Exception) {
        } finally {
            runCatching { r.release() }
        }
        val f = target ?: return null
        if (cancel || !ok || elapsedSec < MIN_SECONDS || f.length() < 200) {
            f.delete()
            return null
        }
        return VoiceNote(f, mime, elapsedSec.toInt())
    }

    companion object {
        const val MIN_SECONDS = 0.6
    }
}

/** Simple single-clip player bound to the voice bubble. */
class VoicePlayer {
    private var player: MediaPlayer? = null
    private var currentPath: String? = null

    fun isPlaying(path: String?): Boolean = currentPath == path && player?.isPlaying == true

    fun play(path: String, onEnd: () -> Unit) {
        if (currentPath == path && player?.isPlaying == true) {
            player?.pause()
            return
        }
        release()
        val p = MediaPlayer()
        try {
            p.setDataSource(path)
            p.prepare()
        } catch (e: Exception) {
            runCatching { p.release() }
            throw e
        }
        p.setOnCompletionListener {
            release()
            onEnd()
        }
        p.start()
        player = p
        currentPath = path
    }

    fun stopIf(path: String) {
        if (currentPath == path) release()
    }

    fun release() {
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        currentPath = null
    }
}
