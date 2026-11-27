package com.slopus.happy.ui.chat

import com.slopus.happy.chat.markdown.MarkdownMath
import java.util.ServiceConfigurationError
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MathSandboxTest {
    private val math = MarkdownMath("\\(x\\)", "x", false)
    private class Session(
        val start: suspend () -> Boolean = { true },
        val paint: suspend () -> String? = { "<svg/>" },
    ) : FormulaSession {
        var closes = 0
        override suspend fun bootstrap() = start()
        override suspend fun svg(math: MarkdownMath) = paint()
        override fun close() { closes++ }
    }

    @Test fun sandboxDeathClosesAndBacksOffThenRecovers() = runTest {
        var attempts = 0
        var clock = 0L
        val dead = Session(paint = { throw MathSandboxFailure(MathFailure.SandboxDied) })
        val live = Session()
        val sandbox = MathSandbox({ if (attempts++ == 0) dead else live }, { clock })
        val notes = mutableListOf<MathIncident>()
        assertNull(sandbox.svg(math, null, notes::add))
        assertEquals(1, dead.closes)
        clock = 29_999
        assertNull(sandbox.svg(math, null, notes::add))
        assertEquals(1, attempts)
        assertEquals(List(2) { MathIncident(MathStage.Layout, MathFailure.SandboxDied) }, notes)
        clock++
        assertEquals("<svg/>", sandbox.svg(math, null, notes::add))
        assertEquals(2, attempts)
        sandbox.close()
        assertEquals(1, live.closes)
    }

    @Test fun timeoutsRecordStageAndClosePendingWork() = runTest {
        val init = Session(start = { awaitCancellation() })
        val slow = Session(paint = { awaitCancellation() })
        for ((session, stage) in listOf(init to MathStage.Bootstrap, slow to MathStage.Layout)) {
            val sandbox = MathSandbox({ session }, { testScheduler.currentTime }, startupMillis = 15, renderMillis = 15)
            val notes = mutableListOf<MathIncident>()
            val visited = mutableListOf<MathStage>()
            assertNull(sandbox.svg(math, visited::add, notes::add))
            assertEquals(stage, visited.last())
            assertEquals(listOf(MathIncident(stage, MathFailure.Timeout)), notes)
            assertEquals(1, session.closes)
        }
    }

    @Test fun unsupportedDoesNotRetryAndConnectFailuresFallBack() = runTest {
        for ((error, failure) in listOf(
            MathSandboxFailure(MathFailure.Unsupported) to MathFailure.Unsupported,
            NoClassDefFoundError("local sentinel") to MathFailure.Linkage,
            ServiceConfigurationError("local sentinel") to MathFailure.Service,
        )) {
            var clock = 0L
            var attempts = 0
            val sandbox = MathSandbox({ attempts++; throw error }, { clock })
            val notes = mutableListOf<MathIncident>()
            assertNull(sandbox.svg(math, null, notes::add))
            clock += 60_000
            assertNull(sandbox.svg(math, null, notes::add))
            assertEquals(if (failure == MathFailure.Unsupported) 1 else 2, attempts)
            assertEquals(List(2) { MathIncident(MathStage.Connect, failure) }, notes)
        }
    }

    @Test fun callerCancellationClosesIsolateWithoutReportingAFailure() = runTest {
        val slow = Session(paint = { awaitCancellation() })
        val sandbox = MathSandbox({ slow }, { testScheduler.currentTime })
        val job = launch { sandbox.svg(math, null) { error("unexpected incident") } }
        runCurrent()
        job.cancel(CancellationException("test"))
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, slow.closes)
    }

    @Test fun badFormulaDoesNotRecycleHealthySession() = runTest {
        var requests = 0
        val session = Session(paint = { if (requests++ == 0) null else "<svg/>" })
        val sandbox = MathSandbox({ session }, { 0L })
        val report: (MathIncident) -> Unit = { error("unexpected incident") }
        assertNull(sandbox.svg(math, null, report))
        assertEquals("<svg/>", sandbox.svg(math, null, report))
        assertEquals(0, session.closes)
    }

    @Test fun unavailablePrimaryUsesOneOfflineFallbackForFurtherFormulas() = runTest {
        var alternatives = 0
        val session = FallbackFormulaSession(
            primary = { throw MathSandboxFailure(MathFailure.Unsupported) },
            fallback = { alternatives++; Session() },
        )
        assertTrue(session.bootstrap())
        repeat(4) { assertEquals("<svg/>", session.svg(math)) }
        assertEquals(1, alternatives)
    }

    @Test fun primaryDeathSwitchesButInputRejectionDoesNot() = runTest {
        var calls = 0
        val primary = Session(paint = { if (calls++ == 0) null else throw MathSandboxFailure(MathFailure.SandboxDied) })
        val web = Session()
        var alternatives = 0
        val session = FallbackFormulaSession({ primary }, { alternatives++; web })
        assertTrue(session.bootstrap())
        assertNull(session.svg(math))
        assertEquals(0, alternatives)
        assertEquals("<svg/>", session.svg(math))
        assertEquals(1, alternatives)
        assertEquals(1, primary.closes)
        session.close()
        assertEquals(1, web.closes)
    }

    @Test fun workerDeathRetriesVisibleFormulaWithAlternateOnce() = runTest {
        var alternative = 0
        val dead = Session(start = { throw MathSandboxFailure(MathFailure.WorkerDied) })
        val notes = mutableListOf<MathIncident>()
        val sandbox = MathSandbox({ dead }, { testScheduler.currentTime }, alternateWorker = { alternative++; Session() })
        assertEquals("<svg/>", sandbox.svg(math, null, notes::add))
        assertEquals(listOf(MathIncident(MathStage.Bootstrap, MathFailure.WorkerDied)), notes)
        assertEquals(1, dead.closes)
        assertEquals("<svg/>", sandbox.svg(math, null, notes::add))
        assertEquals(1, alternative)
    }

    @Test fun alternateWorkerDeathDoesNotLoopOrRestartWhileBackingOff() = runTest {
        var alternative = 0
        val dead = Session(paint = { throw MathSandboxFailure(MathFailure.WorkerDied) })
        val sandbox = MathSandbox({ dead }, { testScheduler.currentTime }, alternateWorker = { alternative++; dead })
        assertNull(sandbox.svg(math, null, {}))
        assertNull(sandbox.svg(math, null, {}))
        assertEquals(2, dead.closes)
        assertEquals(1, alternative)
    }
}