package com.slopus.happy.ui.chat

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Process
import com.slopus.happy.BuildConfig
import com.slopus.happy.chat.markdown.MarkdownBlock
import com.slopus.happy.chat.markdown.parseMarkdown
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/** Manual, local troubleshooting; never an input log, crash trace or analytics event. */
internal object MathDiagnostics {
    val dev get() = BuildConfig.BUILD_TYPE == "debug"
    internal enum class Live { Pending, On, Off, Recovery }
    private val live = MutableStateFlow(Live.Pending)
    val mode = live.asStateFlow()
    private val preferenceLock = Mutex()
    private const val PREFERENCE = "enabled"
    private val runMarker get() = "run_at_${BuildConfig.VERSION_CODE}"
    private val recoveryMarker get() = "recovery_${BuildConfig.VERSION_CODE}"
    private fun preference(context: Context) = context.getSharedPreferences("math_render_preference", Context.MODE_PRIVATE)

    /** This reads and writes only our own preference on a worker. The image path waits while it loads. */
    suspend fun loadLiveRendering(context: Context) = preferenceLock.withLock {
        if (live.value != Live.Pending) return@withLock
        val settings = preference(context)
        val startedAt = settings.getLong(runMarker, 0)
        val recover = settings.getBoolean(recoveryMarker, false) || (startedAt > 0 &&
            previousExit(context, since = startedAt) in setOf(Exit.JavaCrash, Exit.NativeCrash, Exit.LowMemory, Exit.Unresponsive))
        val chosen = chooseLive(settings.getBoolean(PREFERENCE, true), recover)
        settings.edit().putLong(runMarker, System.currentTimeMillis()).putBoolean(recoveryMarker, chosen == Live.Recovery).apply()
        live.value = chosen
    }

    suspend fun setLiveRendering(context: Context, enabled: Boolean) = preferenceLock.withLock {
        preference(context).edit().putBoolean(PREFERENCE, enabled).remove(recoveryMarker).apply()
        live.value = if (enabled) Live.On else Live.Off
    }

    internal fun resetLiveRenderingForTest() { live.value = Live.Pending }

    internal fun chooseLive(preferred: Boolean, recover: Boolean): Live = when {
        !preferred -> Live.Off
        recover -> Live.Recovery
        else -> Live.On
    }

    private enum class Exit { JavaCrash, NativeCrash, Unresponsive, LowMemory, InitFailure, Signal, Other, Unavailable }
    private const val LAST_FAILURE = "failure"
    private const val LAST_TEST = "self_test"
    private const val TEST_STAGE = "self_test_stage"
    private const val RUNNING = "running"
    private val status = MutableStateFlow("idle")
    val rendererStatus = status.asStateFlow()
    fun working(stage: MathStage) { if (dev) status.value = "pending/${stage.name}" }
    fun rendered(backend: MathBackend?) { if (dev) status.value = "rendered/${backend?.name ?: "unknown"}" }
    fun sourceIfPending() { if (dev && status.value.startsWith("pending/")) status.value = "source" }
    internal const val CASE_COUNT = 4
    private fun prefs(context: Context) = context.getSharedPreferences("math_render_diagnostics_v${BuildConfig.VERSION_CODE}", Context.MODE_PRIVATE)

    fun record(context: Context, incident: MathIncident) {
        if (!dev) return
        val value = listOfNotNull(incident.stage.name, incident.failure.name, incident.frame?.name).joinToString("/")
        status.value = "fallback/$value"
        val preferences = prefs(context)
        if (preferences.getString(LAST_FAILURE, null) != value) preferences.edit().putString(LAST_FAILURE, value).apply()
    }

    /** Stored records are parsed against finite sets again before display/export. */
    internal fun safeFailure(value: String?): String? {
        val parts = value?.takeIf { it.length <= 80 }?.split('/') ?: return null
        if (parts.size !in 2..3 || MathStage.entries.none { it.name == parts[0] } || MathFailure.entries.none { it.name == parts[1] }) return null
        if (parts.size == 3 && MathFrame.entries.none { it.name == parts[2] }) return null
        return parts.joinToString("/")
    }

    fun summary(context: Context): String {
        val preferences = prefs(context)
        val version = BuildConfig.VERSION_NAME.takeIf { it.matches(Regex("[0-9.]{1,24}")) } ?: "unknown"
        val buildCommit: String? = BuildConfig.BUILD_COMMIT_SHA
        val commit = buildCommit?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }?.take(12) ?: "unknown"
        val test = preferences.getString(LAST_TEST, null)?.takeIf { it == RUNNING || it in (0..CASE_COUNT).map { count -> "$count/$CASE_COUNT" } }
        val stage = MathStage.entries.firstOrNull { it.name == preferences.getString(TEST_STAGE, null) }
        return buildString {
            appendLine("Happy Math diagnostics")
            appendLine("Build: $version (${BuildConfig.VERSION_CODE}) / $commit")
            appendLine("Android API: ${Build.VERSION.SDK_INT}")
            appendLine("Live rendering: ${live.value.name.lowercase()}")
            appendLine("Renderer: ${status.value}")
            appendLine("Recent main process failure (any cause or build): ${previousExit(context).name}")
            appendLine("Offline self-test: ${if (test == RUNNING) "interrupted" else test ?: "not run"}")
            if (test == RUNNING && stage != null) appendLine("Interrupted self-test stage: ${stage.name}")
            append("Last renderer fallback: ${safeFailure(preferences.getString(LAST_FAILURE, null)) ?: "none"}")
        }
    }

    private fun previousExit(context: Context, since: Long = 0): Exit {
        if (Build.VERSION.SDK_INT < 30) return Exit.Unavailable
        return try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return Exit.Unavailable
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 6).firstNotNullOfOrNull { info ->
                if (info.processName != context.packageName || info.pid == Process.myPid() || info.timestamp < since ||
                    System.currentTimeMillis() - info.timestamp !in 0..86_400_000L) return@firstNotNullOfOrNull null
                when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH -> Exit.JavaCrash
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> Exit.NativeCrash
                    ApplicationExitInfo.REASON_ANR -> Exit.Unresponsive
                    ApplicationExitInfo.REASON_LOW_MEMORY -> Exit.LowMemory.takeIf {
                        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                    }
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> Exit.InitFailure
                    ApplicationExitInfo.REASON_SIGNALED -> Exit.Signal
                    else -> null // Updates, force stops and other administrative exits are not failures.
                }
            } ?: Exit.Other
        } catch (_: RuntimeException) {
            Exit.Unavailable
        }
    }

    internal val sample = """
        Four formula examples.

        1. Inline: ${'$'}\binom{3}{2}=3${'$'}.
        2. Inline: \(\binom{3}{2}=3\).

        3. Display:

        ${'$'}${'$'}
        \frac{3\times 2}{2}-1=2
        ${'$'}${'$'}

        4. Display:

        \[
        \frac{3\times 2}{2}-1=2
        \]

        End of sample.
    """.trimIndent()

    /** Explicitly requested on a worker thread. Save the marker before touching the engine. */
    suspend fun runSelfTest(context: Context, typesetter: MathTypesetter? = null) {
        val preferences = prefs(context)
        preferences.edit().putString(LAST_TEST, RUNNING).remove(TEST_STAGE).remove(LAST_FAILURE).commit()
        val cases = parseMarkdown(sample).flatMap { block ->
            when (block) {
                is MarkdownBlock.NumberedList -> block.items.flatMap { item -> item.spans.mapNotNull { it.math } }
                is MarkdownBlock.Math -> listOf(block.formula)
                else -> emptyList()
            }
        }
        val passed = cases.take(CASE_COUNT).count { math ->
            coroutineContext.ensureActive()
            val image = (typesetter ?: MathTypesetter.shared(context)).render(math, Color.BLACK, fresh = true, onStage = { stage ->
                working(stage)
                preferences.edit().putString(TEST_STAGE, stage.name).commit()
            }) { record(context, it) }
            if (image != null && image.bitmap.hasInk()) {
                rendered(image.backend)
                true
            } else {
                sourceIfPending()
                false
            }
        }
        preferences.edit().putString(LAST_TEST, "$passed/$CASE_COUNT").remove(TEST_STAGE).commit()
    }
}

private fun android.graphics.Bitmap.hasInk(): Boolean {
    val row = IntArray(width)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        if (row.any { it ushr 24 != 0 }) return true
    }
    return false
}