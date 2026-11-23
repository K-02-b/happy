package com.slopus.happy.ui.conversation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slopus.happy.R
import com.slopus.happy.attachments.PictureLibrary
import com.slopus.happy.conversation.ViewerItem
import com.slopus.happy.ui.theme.HappyTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Transparent 48 dp target around a 24 dp square-ended download arrow and open tray. */
@Composable
internal fun PictureDownload(item: ViewerItem, source: ViewerSource, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun report(message: Int) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun save() {
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { source.bytes(item.key) } ?: error("Image unavailable")
                PictureLibrary.save(context.contentResolver, item.label, bytes)
                report(R.string.file_saved)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { report(R.string.file_save_failed) }
            finally { busy = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else { busy = false; report(R.string.file_save_failed) }
    }
    val description = stringResource(if (busy) R.string.file_saving else R.string.file_save)
    val dark = HappyTheme.colors.dark
    IconButton(enabled = !busy, modifier = modifier.size(48.dp).semantics { contentDescription = description }, onClick = {
        busy = true
        if (Build.VERSION.SDK_INT <= 28 && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else save()
    }) {
        Canvas(Modifier.size(24.dp)) {
            val u = size.minDimension / 24f
            val path = Path().apply {
                moveTo(12*u, 3*u); lineTo(12*u, 15*u)
                moveTo(7*u, 10*u); lineTo(12*u, 15*u); lineTo(17*u, 10*u)
                moveTo(3*u, 14*u); lineTo(3*u, 21*u); lineTo(21*u, 21*u); lineTo(21*u, 14*u)
            }
            // A narrow contrasting keyline follows the glyph (no button ground), even over a full-bleed photo.
            drawPath(path, if (dark) Color.Black else Color.White, alpha = 0.8f, style = Stroke(3.4f*u, cap = StrokeCap.Square))
            drawPath(path, if (dark) Color(0xffd4deed) else Color(0xff263448), style = Stroke(2f*u, cap = StrokeCap.Square))
        }
    }
}