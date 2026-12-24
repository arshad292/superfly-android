package app.superfly

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.math.log10
import kotlin.math.sqrt

/** Streams the microphone at 16 kHz in 20 ms pieces, which Gemini advises for quick replies. */
class Microphone(
    private val onAudio: (ByteArray, Int) -> Unit,
    /** How loud the user is, from 0 to 1. */
    private val onLevel: (Float) -> Unit,
    /** Whether something is keeping the microphone from Superfly, such as a call or a privacy switch. */
    private val onBlocked: (Boolean) -> Unit,
) {
    @Volatile
    var muted = false

    @SuppressLint("MissingPermission") // The session only starts this once the permission is granted.
    fun start(scope: CoroutineScope) = scope.launch(Dispatchers.IO) {
        val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // This source is tuned for calls: the phone removes its own voice, so Superfly doesn't hear itself.
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, PIECE * 8),
        )
        // Not every phone turns these on by itself.
        val cleanUp = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId) else null,
        )
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) return@launch onBlocked(true)
            cleanUp.forEach { it.enabled = true }
            record.registerAudioRecordingCallback(Executor(Runnable::run), object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    configs.find { it.clientAudioSessionId == record.audioSessionId }?.let { onBlocked(it.isClientSilenced) }
                }
            })
            record.startRecording()
            val piece = ByteArray(PIECE)
            while (isActive) {
                val read = record.read(piece, 0, piece.size)
                if (read < 0) return@launch onBlocked(true)
                if (muted || read == 0) continue
                onAudio(piece, read)
                onLevel(loudness(piece, read))
            }
        } finally {
            cleanUp.forEach { it.release() }
            record.release()
        }
    }

    private companion object {
        const val RATE = 16_000
        const val PIECE = RATE * 2 * 20 / 1000
    }
}

/** 0 for a quiet room to 1 for a raised voice, evened out the way ears hear it. */
internal fun loudness(pcm: ByteArray, size: Int): Float {
    var sum = 0.0
    for (i in 0 until size - 1 step 2) {
        val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)
        sum += sample.toDouble() * sample
    }
    val average = sqrt(sum / maxOf(1, size / 2))
    val decibels = 20 * log10(average.coerceAtLeast(1.0) / Short.MAX_VALUE)
    return ((decibels + 50) / 35).coerceIn(0.0, 1.0).toFloat()
}

/** Plays Gemini's 24 kHz voice, and goes quiet at once when interrupted. */
class Speaker(context: Context) {
    private class Piece(val turn: Int, val pcm: ByteArray)

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val manager = context.getSystemService(AudioManager::class.java)

    // Music pauses for the session, which also makes the user easier to hear, then carries on.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .build()

    private val pending = Channel<Piece>(Channel.UNLIMITED)
    private val track = AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(RATE * 2 * BUFFER_MS / 1000)
        .build()
        .apply {
            // By default nothing plays until the buffer is full, which would swallow a short "Done".
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) startThresholdInFrames = RATE * 20 / 1000
        }

    @Volatile
    private var turn = 0
    private var queuedFrames = 0

    fun start(scope: CoroutineScope) = scope.launch(Dispatchers.IO) {
        manager.requestAudioFocus(focus)
        try {
            track.play()
            for (piece in pending) {
                var at = 0
                while (at < piece.pcm.size && piece.turn == turn) {
                    val written = track.write(piece.pcm, at, minOf(SLICE, piece.pcm.size - at))
                    if (written <= 0) break
                    at += written
                }
            }
        } finally {
            manager.abandonAudioFocusRequest(focus)
            track.release()
        }
    }

    fun play(pcm: ByteArray) {
        queuedFrames += pcm.size / 2
        pending.trySend(Piece(turn, pcm))
    }

    fun flush() {
        turn++
        queuedFrames = 0
        track.pause()
        track.flush()
        track.play()
    }

    /** Waits until everything has been heard, so that a goodbye isn't cut off. */
    suspend fun finish() = withTimeoutOrNull(5_000) {
        while (track.playbackHeadPosition < queuedFrames) delay(40)
    }

    private companion object {
        const val RATE = 24_000
        const val BUFFER_MS = 120
        const val SLICE = RATE * 2 * 20 / 1000
    }
}
