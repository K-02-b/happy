package com.slopus.happy.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.slopus.happy.R
import com.slopus.happy.speech.MAX_BASE_CHARS
import com.slopus.happy.speech.MAX_MODEL_CHARS
import com.slopus.happy.speech.MAX_TOKEN_CHARS
import com.slopus.happy.speech.SpeechFailure
import com.slopus.happy.speech.SpeechProblem
import com.slopus.happy.speech.SpeechSettings
import com.slopus.happy.ui.components.ItemGroup
import com.slopus.happy.ui.connection.AgentPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SpeechSettingsPage(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { SpeechSettings(context) }
    var summary by remember(store) { mutableStateOf<SpeechSettings.Summary?>(null) }
    var problem by remember(store) { mutableStateOf<SpeechProblem?>(null) }
    LaunchedEffect(store) {
        try { summary = store.summary() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { problem = SpeechProblem.Storage }
    }
    AgentPage(stringResource(R.string.agent_voice_title), onBack, avoidKeyboard = true) {
        problem?.let { Text(stringResource(it.message)) }
        summary?.let { SpeechSettingsForm(it) { form, token, remove -> store.save(form, token, remove); store.summary() } }
    }
}

/** Settings card, normal column keyline, 16 dp insets and 8 dp between fields; grows with font size. */
@Composable
internal fun SpeechSettingsForm(initial: SpeechSettings.Summary, save: suspend (SpeechSettings.Form, String, Boolean) -> SpeechSettings.Summary) {
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf(initial) }
    var url by remember { mutableStateOf(initial.form.url) }
    var stt by remember { mutableStateOf(initial.form.stt) }
    var tts by remember { mutableStateOf(initial.form.tts) }
    var voice by remember { mutableStateOf(initial.form.voice) }
    // Not rememberSaveable: the replacement token must never enter a saved state bundle.
    var token by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }

    ItemGroup(footer = stringResource(R.string.speech_help)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(url, { if (it.length <= MAX_BASE_CHARS) url = it }, Modifier.fillMaxWidth().testTag("speech.url"), enabled = !saving,
                label = { Text(stringResource(R.string.speech_url)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            SpeechField(stt, { stt = it }, R.string.speech_stt_model, !saving)
            SpeechField(tts, { tts = it }, R.string.speech_tts_model, !saving)
            SpeechField(voice, { voice = it }, R.string.speech_voice, !saving)
            OutlinedTextField(token, { if (it.length <= MAX_TOKEN_CHARS) { token = it; remove = false } }, Modifier.fillMaxWidth().testTag("speech.token"),
                enabled = !saving, label = { Text(stringResource(R.string.speech_token)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (summary.hasToken) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remove, { remove = it; if (it) token = "" }, enabled = !saving)
                    Text(stringResource(R.string.speech_remove_token))
                }
            }
            Button(enabled = !saving, modifier = Modifier.testTag("speech.save"), onClick = {
                saving = true
                status = null
                scope.launch {
                    try {
                        summary = save(SpeechSettings.Form(url, stt, tts, voice), token, remove)
                        url = summary.form.url
                        stt = summary.form.stt
                        tts = summary.form.tts
                        voice = summary.form.voice
                        token = ""
                        remove = false
                        status = if (summary.configured) R.string.speech_saved else R.string.speech_not_configured
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = (e as? SpeechFailure)?.problem?.message ?: SpeechProblem.Storage.message }
                    finally { saving = false }
                }
            }) { Text(stringResource(R.string.common_save)) }
            (status ?: R.string.speech_not_configured.takeUnless { summary.configured })?.let { Text(stringResource(it)) }
        }
    }
}

@Composable
private fun SpeechField(value: String, change: (String) -> Unit, label: Int, enabled: Boolean) {
    OutlinedTextField(value, { if (it.length <= MAX_MODEL_CHARS) change(it) }, Modifier.fillMaxWidth(),
        enabled = enabled, label = { Text(stringResource(label)) }, singleLine = true)
}

internal val SpeechProblem.message get() = when (this) {
    SpeechProblem.Invalid -> R.string.speech_invalid
    SpeechProblem.Empty -> R.string.speech_empty
    SpeechProblem.TooLarge -> R.string.speech_limit
    SpeechProblem.Auth -> R.string.speech_auth
    SpeechProblem.Service -> R.string.speech_service
    SpeechProblem.Network -> R.string.speech_network
    SpeechProblem.Microphone -> R.string.speech_mic_error
    SpeechProblem.Playback -> R.string.speech_play_error
    SpeechProblem.Expired -> R.string.speech_expired
    SpeechProblem.DraftChanged -> R.string.speech_draft_changed
    SpeechProblem.Storage -> R.string.speech_storage
}