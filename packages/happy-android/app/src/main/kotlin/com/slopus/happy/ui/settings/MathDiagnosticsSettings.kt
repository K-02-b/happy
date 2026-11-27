package com.slopus.happy.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.slopus.happy.R
import com.slopus.happy.ui.chat.LocalMathTypesetter
import com.slopus.happy.ui.chat.MathDiagnostics
import com.slopus.happy.ui.chat.rememberCopyText
import com.slopus.happy.ui.components.DialogWindowMotion
import com.slopus.happy.ui.components.Ionicon
import com.slopus.happy.ui.components.LocalPageActive
import com.slopus.happy.ui.components.TrackOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DIAGNOSTICS = "settings.mathDiagnostics"

@Composable
internal fun mathDiagnosticsEntry(): SettingsEntry? {
    if (!MathDiagnostics.dev) return null
    var open by remember { mutableStateOf(false) }
    if (open) MathDiagnosticsDialog { open = false }
    return SettingsEntry(
        id = DIAGNOSTICS,
        title = stringResource(R.string.math_diagnostics_title),
        icon = { SettingsTile(Ionicon.BugOutline, SettingsTiles.gray) },
        onClick = { open = true },
    )
}

/** Standard dialog: scrollable report and trial switch; actions are reachable at large font scales. */
@Composable
internal fun MathDiagnosticsDialog(onClose: () -> Unit) {
    TrackOverlay(true, onClose)
    if (!LocalPageActive.current) return
    val context = LocalContext.current.applicationContext
    val typesetter = LocalMathTypesetter.current
    val mode by MathDiagnostics.mode.collectAsState()
    val scope = rememberCoroutineScope()
    val copy = rememberCopyText()
    var request by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        withContext(Dispatchers.IO) {
            MathDiagnostics.loadLiveRendering(context)
            if (busy) MathDiagnostics.runSelfTest(context, typesetter)
        }
        busy = false
    }
    LaunchedEffect(mode, busy) {
        if (!busy) MathDiagnostics.rendererStatus.collectLatest {
            report = withContext(Dispatchers.IO) { MathDiagnostics.summary(context) }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            DialogWindowMotion()
            Text(stringResource(R.string.math_diagnostics_title))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.math_diagnostics_help))
                SettingsRow(SettingsEntry(
                    id = "$DIAGNOSTICS.trial",
                    title = stringResource(R.string.math_diagnostics_trial),
                    toggle = mode == MathDiagnostics.Live.On,
                    onToggle = if (busy || mode == MathDiagnostics.Live.Pending) null else { enabled ->
                        scope.launch(Dispatchers.IO) { MathDiagnostics.setLiveRendering(context, enabled) }
                    },
                    toggleTag = "$DIAGNOSTICS.switch",
                    chevron = false,
                ))
                val value = report
                if (busy || value == null) Text(stringResource(R.string.common_loading))
                else SelectionContainer { Text(value, Modifier.fillMaxWidth().testTag("$DIAGNOSTICS.report")) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { report?.let(copy) }, enabled = !busy && report != null,
                modifier = Modifier.testTag("$DIAGNOSTICS.copy"),
            ) { Text(stringResource(R.string.math_diagnostics_copy)) }
        },
        dismissButton = {
            TextButton(
                onClick = { busy = true; request++ }, enabled = !busy && report != null,
                modifier = Modifier.testTag("$DIAGNOSTICS.run"),
            ) { Text(stringResource(R.string.math_diagnostics_run)) }
        },
    )
}