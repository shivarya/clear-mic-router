package com.clearmic.audio

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.util.Log
import java.io.File

/**
 * Records a short clip and plays it back so the user can *hear* their own voice the way the
 * call pipeline captures it — no real call required.
 *
 * Two sources for an A/B comparison:
 *  - [Source.RAW] (`AudioSource.MIC`): unprocessed mic; you hear the background noise as-is.
 *  - [Source.PROCESSED] (`AudioSource.VOICE_COMMUNICATION`): the call-path effects chain
 *    (noise suppression + echo cancel + AGC). For this source the recorder also engages the
 *    app's real routing — forces the phone's built-in mic via [CommunicationRouter] even with
 *    the earbuds connected — so the clip reflects exactly what the app does during a call.
 *
 * Honest caveat: `VOICE_COMMUNICATION` enables the *standard* platform voice processing. Google's
 * Clear Calling ML runs on the real telephony/VoIP uplink and may add more on top during an
 * actual call, so a processed recording is a lower bound on the call experience, not its equal.
 */
class MicTester(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val router = CommunicationRouter(appContext)

    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var routingEngaged = false

    private val outputFile = File(appContext.cacheDir, "mic-test.m4a")

    enum class Source { RAW, PROCESSED }

    val hasRecording: Boolean get() = outputFile.exists() && outputFile.length() > 0

    fun startRecording(source: Source, output: CommunicationRouter.Output) {
        stopPlayback()

        if (source == Source.PROCESSED) {
            // Reproduce the app's call-time routing so we capture the phone mic, not the buds.
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            router.engagePhoneMic(output)
            routingEngaged = true
        }

        val rec = MediaRecorder(appContext).apply {
            setAudioSource(
                when (source) {
                    Source.RAW -> MediaRecorder.AudioSource.MIC
                    Source.PROCESSED -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                }
            )
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(128_000)
            setAudioSamplingRate(44_100)
            setOutputFile(outputFile.absolutePath)
            prepare()
            start()
        }
        recorder = rec
        Log.i(TAG, "Recording started ($source)")
    }

    fun stopRecording() {
        recorder?.apply {
            try {
                stop()
            } catch (e: RuntimeException) {
                // stop() throws if it was called too quickly / nothing was captured.
                Log.w(TAG, "MediaRecorder.stop failed; discarding clip", e)
                outputFile.delete()
            }
            release()
        }
        recorder = null
        releaseRouting()
    }

    /** Plays the last clip back. Playback uses the media path, so it sounds through the earbuds. */
    fun playback(onComplete: () -> Unit) {
        if (!hasRecording) {
            onComplete()
            return
        }
        stopPlayback()
        player = MediaPlayer().apply {
            setDataSource(outputFile.absolutePath)
            setOnCompletionListener {
                stopPlayback()
                onComplete()
            }
            prepare()
            start()
        }
    }

    fun stopPlayback() {
        player?.apply {
            try {
                if (isPlaying) stop()
            } catch (_: IllegalStateException) {
            }
            release()
        }
        player = null
    }

    /** Release everything (call when leaving the screen). */
    fun release() {
        stopRecording()
        stopPlayback()
    }

    private fun releaseRouting() {
        if (routingEngaged) {
            router.release()
            audioManager.mode = AudioManager.MODE_NORMAL
            routingEngaged = false
        }
    }

    companion object {
        private const val TAG = "MicTester"
    }
}
