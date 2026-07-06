package com.clearmic.audio

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.util.Log
import com.clearmic.core.RouterState
import java.io.File

/**
 * Records a short clip and plays it back so the user can *hear* their own voice the way the
 * call pipeline captures it — no real call required.
 *
 * Two sources for an A/B comparison:
 *  - [Source.RAW] (`AudioSource.MIC`): unprocessed mic; you hear the background noise as-is.
 *  - [Source.PROCESSED] (`AudioSource.VOICE_COMMUNICATION`): routes through
 *    [CommunicationRouter.beginHold] — the same retrying, verified hold session a real call
 *    gets — so if the earbuds fight the routing mid-test, that shows up as Fighting/Lost
 *    (see [RouterState.status]) instead of silently recording through the earbuds' mic, which
 *    was the actual cause of "processed sounds quiet and still noisy": the old one-shot
 *    routing lost the race to the earbuds' SCO link, so the clip was captured through the
 *    earbud's compressed 8kHz mic the whole time, not the phone's.
 *
 * Honest caveat: `VOICE_COMMUNICATION` asks the platform to apply its own voice-call effects
 * chain (echo cancel, noise suppression, AGC) on devices that support it — the same chain a
 * real call gets once routed to the phone mic. `MediaRecorder` does not expose its audio
 * session id through public API, so this app cannot attach or force-enable a *second* set of
 * effects on top of that (and doing so risks double-processing artifacts anyway). What this
 * app *can* guarantee — and what it's actually for — is that the phone's own mic, not the
 * earbud's, is the one feeding that chain. This test proves that guarantee holds on your
 * device before you rely on it during a real call.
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
            // Flag the fake session first so RoutingService's own monitor ignores it, then run
            // the real hold session so a Bluetooth grab mid-test is fought/reported honestly.
            RouterState.setSimulatedSession(true)
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            router.beginHold(output)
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
        router.shutdown()
    }

    private fun releaseRouting() {
        if (routingEngaged) {
            router.endHold()
            audioManager.mode = AudioManager.MODE_NORMAL
            RouterState.setSimulatedSession(false)
            routingEngaged = false
        }
    }

    companion object {
        private const val TAG = "MicTester"
    }
}
