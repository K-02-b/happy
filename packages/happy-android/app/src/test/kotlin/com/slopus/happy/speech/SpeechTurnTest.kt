package com.slopus.happy.speech

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechTurnTest {
    @Test fun recordingRequiresTwoActionsAndRejectsResultIfDraftGainedText() = runTest {
        val fake = Fake()
        val turn = SpeechTurn(this, fake, fake, { fake.config }, { true })
        var typed = ""
        turn.record()
        turn.record()
        runCurrent()
        assertEquals(1, fake.recordings)
        assertEquals(0, fake.uploads)
        turn.transcribe { if (typed.isNotEmpty()) false else { typed = it; true } }
        runCurrent()
        assertEquals(1, fake.uploads)
        assertEquals(1, fake.closes)
        typed = "typed while request in flight"
        fake.result.complete("speech")
        runCurrent()
        assertEquals("typed while request in flight", typed)
        assertEquals(SpeechProblem.DraftChanged, turn.state.value.problem)
    }

    @Test fun timeoutAndLifecycleStopDiscardAndDoNotUploadOrInsertStaleResults() = runTest {
        val fake = Fake()
        var current = true
        val turn = SpeechTurn(this, fake, fake, { fake.config }, { current })
        turn.record()
        runCurrent()
        advanceTimeBy(RECORD_MS)
        runCurrent()
        assertEquals(1, fake.closes)
        assertEquals(0, fake.uploads)
        assertEquals(SpeechProblem.Expired, turn.state.value.problem)
        turn.record()
        runCurrent()
        turn.transcribe { fail("stale text inserted"); false }
        runCurrent()
        current = false
        turn.cancel()
        fake.result.complete("late")
        runCurrent()
        assertEquals(1, fake.networkCancelled)
        assertEquals(SpeechTurn.Phase.Idle, turn.state.value.phase)
    }

    @Test fun selectedReplyIsTheOnlyTextSentAndCancellingReleasesPlayback() = runTest {
        val fake = Fake()
        val turn = SpeechTurn(this, fake, fake, { fake.config }, { true })
        turn.read("selected reply")
        turn.read("second tap")
        runCurrent()
        assertEquals(listOf("selected reply"), fake.spoken)
        assertTrue(fake.playing)
        turn.cancel()
        runCurrent()
        assertFalse(fake.playing)
    }

    private class Fake : SpeechTransport, SpeechDevice {
        val config = SpeechConfig(speechBase("https://example.test")!!, "stt", "tts", "voice", null)
        val result = CompletableDeferred<String>()
        var recordings = 0
        var closes = 0
        var uploads = 0
        var networkCancelled = 0
        val spoken = mutableListOf<String>()
        var playing = false

        override fun record(limited: () -> Unit): SpeechRecording {
            recordings++
            return object : SpeechRecording {
                override fun finish() = byteArrayOf(1)
                override fun close() { closes++ }
            }
        }
        override suspend fun transcribe(config: SpeechConfig, recording: ByteArray): String {
            uploads++
            try { return result.await() }
            catch (e: kotlinx.coroutines.CancellationException) { networkCancelled++; throw e }
        }
        override suspend fun synthesize(config: SpeechConfig, text: String): SpeechAudio {
            spoken += text
            return SpeechAudio(byteArrayOf(1), ".mp3")
        }
        override suspend fun play(audio: SpeechAudio) {
            playing = true
            try { awaitCancellation() } finally { playing = false }
        }
    }
}