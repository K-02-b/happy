package com.slopus.happy.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.slopus.happy.R
import com.slopus.happy.speech.AndroidSpeechDevice
import com.slopus.happy.speech.SpeechHttp
import com.slopus.happy.speech.SpeechSettings
import com.slopus.happy.speech.SpeechTurn
import com.slopus.happy.ui.components.Alert
import com.slopus.happy.ui.components.AlertButton
import com.slopus.happy.ui.components.HappyAlert
import com.slopus.happy.ui.components.Ionicon
import com.slopus.happy.ui.components.Icon as Glyph
import com.slopus.happy.ui.theme.HappyTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** The control is tied to the conversation destination, not a row's presence in the lazy list. */
class ConversationSpeech internal constructor(
    internal val turn: SpeechTurn,
    internal val canUse: () -> Boolean,
)

private val transport by lazy { SpeechHttp() }

@Composable
internal fun rememberConversationSpeech(
    owner: Any,
    openAccount: StateFlow<*>,
    foreground: StateFlow<Boolean>,
    isCurrent: () -> Boolean,
): ConversationSpeech? {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val store = remember(context) { SpeechSettings(context) }
    var configured by remember(owner) { mutableStateOf(false) }
    var revision by remember(owner) { mutableStateOf(0) }
    val runtime = remember(owner, lifecycle, store) {
        val enabled = { isCurrent() && foreground.value && lifecycle.currentState == Lifecycle.State.RESUMED }
        ConversationSpeech(SpeechTurn(scope, transport, AndroidSpeechDevice(context), store::config, enabled), enabled)
    }
    DisposableEffect(owner, lifecycle, runtime) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) revision++
            // Also fires when this navigation entry is covered. Permission is requested separately;
            // granting it never starts recording without a fresh tap.
            if (event == Lifecycle.Event.ON_PAUSE) runtime.turn.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); runtime.turn.cancel() }
    }
    LaunchedEffect(runtime, revision) {
        configured = try { store.summary().configured }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }
    LaunchedEffect(runtime, openAccount) { openAccount.collect { if (!isCurrent()) runtime.turn.cancel() } }
    LaunchedEffect(runtime, foreground) { foreground.collect { if (!it) runtime.turn.cancel() } }
    return runtime.takeIf { configured }
}

/** Standard toolbar button and accessible stop/cancel action; never starts after a permissions callback. */
@Composable
internal fun SpeechMic(speech: ConversationSpeech, canRecord: Boolean, emptyDraft: Boolean, accept: (String) -> Boolean) {
    val context = LocalContext.current
    val state by speech.turn.state.collectAsStateWithLifecycle()
    var notice by remember(speech) { mutableStateOf<Int?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (speech.canUse()) notice = if (granted) R.string.speech_mic_granted else R.string.speech_mic_error
    }
    val label = when (state.phase) {
        SpeechTurn.Phase.Idle -> R.string.speech_record
        SpeechTurn.Phase.Recording -> R.string.speech_transcribe
        SpeechTurn.Phase.Transcribing -> R.string.speech_cancel_transcribe
        SpeechTurn.Phase.Reading -> R.string.speech_stop_read
        SpeechTurn.Phase.Starting -> R.string.common_cancel
    }
    if (canRecord || state.phase != SpeechTurn.Phase.Idle) {
        IconButton(modifier = Modifier.testTag("speech.mic"), onClick = {
            if (speech.canUse()) when (state.phase) {
                SpeechTurn.Phase.Idle -> if (!emptyDraft) notice = R.string.speech_draft_changed
                else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                } else speech.turn.record()
                SpeechTurn.Phase.Recording -> speech.turn.transcribe(accept)
                else -> speech.turn.cancel()
            }
        }) {
            Glyph(if (state.phase == SpeechTurn.Phase.Idle) Ionicon.MicOutline else Ionicon.StopCircle, 24.dp, HappyTheme.colors.text, contentDescription = stringResource(label))
        }
    }
    val message = notice ?: state.problem?.message
    message?.let {
        HappyAlert(Alert(stringResource(R.string.agent_voice_title), stringResource(it), listOf(AlertButton(stringResource(R.string.common_ok)))), onDismiss = { notice = null; speech.turn.cancel() })
    }
}