package com.slopus.happy.attachments

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore.Images.Media
import android.webkit.MimeTypeMap
import com.slopus.happy.conversation.MediaFiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Publishes original image bytes, never decoded pixels, in the system gallery. */
internal object PictureLibrary {
    private const val ALBUM = "Happy"

    suspend fun save(resolver: ContentResolver, label: String?, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val mime = bounds.outMimeType?.takeIf { it.startsWith("image/") && bounds.outWidth > 0 && bounds.outHeight > 0 }
            ?: throw IOException("Unknown image format")
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: throw IOException("Unknown image extension")
        val name = MediaFiles.safeName(label ?: "Happy", mime).substringBeforeLast('.') + "." + extension
        val values = ContentValues().apply { put(Media.DISPLAY_NAME, name); put(Media.MIME_TYPE, mime) }
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
            values.put(Media.IS_PENDING, 1)
            // A new row every time: MediaProvider disambiguates display names rather than overwriting a file.
            val uri = resolver.insert(Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Insert failed")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IOException("No output stream")
                currentCoroutineContext().ensureActive()
                if (resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null) != 1) throw IOException("Publish failed")
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
            val file = reserve(dir, name)
            try {
                file.writeBytes(bytes)
                currentCoroutineContext().ensureActive()
                @Suppress("DEPRECATION")
                values.put(Media.DATA, file.absolutePath)
                values.put(Media.DISPLAY_NAME, file.name)
                resolver.insert(Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Insert failed")
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
        Unit
    }

    /** Pre-scoped-storage devices: claim a new path atomically, also for concurrent same-name saves. */
    internal fun reserve(dir: File, name: String): File {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create album")
        val stem = name.substringBeforeLast('.')
        val extension = name.substringAfterLast('.')
        return generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else "$stem ($it).$extension") }.first { it.createNewFile() }
    }
}