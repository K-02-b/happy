package com.slopus.happy.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import java.io.RandomAccessFile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal interface SpeechRecording : AutoCloseable {
    fun finish(): ByteArray
}

internal interface SpeechDevice {
    fun record(limited: () -> Unit): SpeechRecording
    suspend fun play(audio: SpeechAudio)
}

/** One screen's push-to-transcribe/read state. All methods and callbacks run on Main. */
internal class SpeechTurn(
    private val scope: CoroutineScope,
    private val transport: SpeechTransport,
    private val device: SpeechDevice,
    private val config: suspend () -> SpeechConfig,
    private val active: () -> Boolean,
) {
    enum class Phase { Idle, Starting, Recording, Transcribing, Reading }
    class State(val phase: Phase = Phase.Idle, val problem: SpeechProblem? = null)

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var recording: SpeechRecording? = null
    private var recordingConfig: SpeechConfig? = null
    private var ticket = 0L

    fun record() {
        if (!active() || mutable.value.phase != Phase.Idle) return
        launch(Phase.Starting) { turn ->
            val endpoint = config()
            if (turn != ticket || !active()) return@launch
            recording = device.record { if (turn == ticket) fail(SpeechProblem.Expired) }
            recordingConfig = endpoint
            mutable.value = State(Phase.Recording)
            delay(RECORD_MS)
            // The limit discards recording, never uploads without an explicit stop tap.
            if (turn == ticket) fail(SpeechProblem.Expired)
        }
    }

    fun transcribe(accept: (String) -> Boolean) {
        if (!active() || mutable.value.phase != Phase.Recording) return
        val source = recording ?: return
        val endpoint = recordingConfig ?: return
        // Invalidate the recorder's queued max-duration/file-size callbacks first.
        ticket++
        work?.cancel()
        recording = null
        recordingConfig = null
        val bytes = try { source.use { it.finish() } } catch (e: Exception) {
            fail((e as? SpeechFailure)?.problem ?: SpeechProblem.Microphone)
            return
        }
        launch(Phase.Transcribing) { turn ->
            val text = transport.transcribe(endpoint, bytes)
            if (turn == ticket && active() && !accept(text)) throw SpeechFailure(SpeechProblem.DraftChanged)
        }
    }

    fun read(text: String) {
        if (!active() || mutable.value.phase != Phase.Idle) return
        launch(Phase.Reading) { turn ->
            val endpoint = config()
            if (turn != ticket || !active()) return@launch
            val audio = transport.synthesize(endpoint, text)
            if (turn == ticket && active()) device.play(audio)
        }
    }

    fun cancel() = fail(null)

    private fun fail(problem: SpeechProblem?) {
        ticket++
        work?.cancel()
        work = null
        recording?.close()
        recording = null
        recordingConfig = null
        mutable.value = State(problem = problem)
    }

    private fun launch(phase: Phase, run: suspend (Long) -> Unit) {
        val turn = ++ticket
        mutable.value = State(phase)
        work = scope.launch(start = CoroutineStart.LAZY) {
            var problem: SpeechProblem? = null
            try {
                if (active()) run(turn)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = (e as? SpeechFailure)?.problem ?: SpeechProblem.Storage
            } finally {
                if (turn == ticket) fail(problem)
            }
        }.also { it.start() }
    }
}

internal class AndroidSpeechDevice(private val context: Context) : SpeechDevice {
    @Suppress("DEPRECATION")
    override fun record(limited: () -> Unit): SpeechRecording {
        // MediaRecorder needs a seekable fd. Unlink it before the microphone starts;
        // the fd is still usable and the OS reclaims it even if the process dies.
        val file = File.createTempFile("speech-", ".m4a", context.cacheDir)
        var data: RandomAccessFile? = null
        var recorder: MediaRecorder? = null
        try {
            val fd = RandomAccessFile(file, "rw").also { data = it }
            if (!file.delete()) throw SpeechFailure(SpeechProblem.Storage)
            val mic = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()).also { recorder = it }
            mic.setAudioSource(MediaRecorder.AudioSource.MIC)
            mic.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mic.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mic.setAudioChannels(1)
            mic.setAudioSamplingRate(16_000)
            mic.setAudioEncodingBitRate(48_000)
            mic.setMaxDuration(RECORD_MS.toInt())
            mic.setMaxFileSize(MAX_RECORD_BYTES.toLong())
            mic.setOutputFile(fd.fd)
            mic.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) limited()
            }
            mic.setOnErrorListener { _, _, _ -> limited() }
            mic.prepare()
            mic.start()
            return object : SpeechRecording {
                override fun finish(): ByteArray {
                    mic.stop()
                    val size = fd.length()
                    if (size !in 1..MAX_RECORD_BYTES.toLong()) throw SpeechFailure(if (size == 0L) SpeechProblem.Empty else SpeechProblem.TooLarge)
                    fd.seek(0)
                    return ByteArray(size.toInt()).also(fd::readFully)
                }

                override fun close() {
                    runCatching { mic.release() }
                    runCatching { fd.close() }
                }
            }
        } catch (e: Exception) {
            runCatching { recorder?.release() }
            runCatching { data?.close() }
            file.delete()
            throw (e as? SpeechFailure ?: SpeechFailure(SpeechProblem.Microphone))
        }
    }

    override suspend fun play(audio: SpeechAudio) {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val manager = context.getSystemService(AudioManager::class.java) ?: throw SpeechFailure(SpeechProblem.Playback)
        val player = MediaPlayer()
        val token = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener { }.build()
        var focus = token
        var hasFocus = false
        try {
            val done = withTimeoutOrNull(PLAYBACK_MS) {
                suspendCancellableCoroutine { result ->
                    fun failed() {
                        if (result.isActive) result.resumeWithException(SpeechFailure(SpeechProblem.Playback))
                    }
                    focus = AudioFocusRequest.Builder(token).setOnAudioFocusChangeListener { change ->
                        if (change < 0) failed()
                    }.build()
                    try {
                        hasFocus = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                        if (!hasFocus) {
                            failed()
                            return@suspendCancellableCoroutine
                        }
                        player.setAudioAttributes(attributes)
                        player.setDataSource(ByteAudioSource(audio.bytes))
                        player.setOnErrorListener { _, _, _ -> failed(); true }
                        player.setOnCompletionListener { if (result.isActive) result.resume(Unit) }
                        player.setOnPreparedListener {
                            if (result.isActive) {
                                try {
                                    if (it.duration.toLong() in 1..PLAYBACK_MS) it.start() else failed()
                                } catch (_: Exception) { failed() }
                            }
                        }
                        player.prepareAsync()
                    } catch (_: Exception) { failed() }
                }
                true
            }
            if (done != true) throw SpeechFailure(SpeechProblem.Playback)
        } finally {
            player.release()
            if (hasFocus) manager.abandonAudioFocusRequest(focus)
        }
    }

    private class ByteAudioSource(private val bytes: ByteArray) : MediaDataSource() {
        override fun getSize() = bytes.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position < 0 || position >= bytes.size) return -1
            val count = minOf(size, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
        override fun close() = Unit
    }
}