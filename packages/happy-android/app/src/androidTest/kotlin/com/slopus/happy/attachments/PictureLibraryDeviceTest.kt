package com.slopus.happy.attachments

import android.content.ContentUris
import android.graphics.Bitmap
import android.provider.MediaStore.Images.Media
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import android.content.Context
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Exercises the actual MediaProvider, including its unique-name and pending-row behavior. */
@SdkSuppress(minSdkVersion = 29)
class PictureLibraryDeviceTest {
    @Test fun publishesTwoOriginalPngsWithoutOverwriting() = runBlocking {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val prefix = "happy-test-${UUID.randomUUID()}"
        val bytes = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val selection = "${Media.RELATIVE_PATH} = ? AND ${Media.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("Pictures/Happy/", "$prefix%")
        try {
            repeat(2) { PictureLibrary.save(resolver, "$prefix.jpg", bytes) }
            resolver.query(Media.EXTERNAL_CONTENT_URI, arrayOf(Media._ID, Media.MIME_TYPE, Media.IS_PENDING, Media.DISPLAY_NAME), selection, args, null)!!.use { rows ->
                assertEquals(2, rows.count)
                val names = mutableSetOf<String>()
                while (rows.moveToNext()) {
                    val uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, rows.getLong(0))
                    assertArrayEquals(bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
                    assertEquals("image/png", rows.getString(1))
                    assertEquals(0, rows.getInt(2))
                    names += rows.getString(3)
                }
                assertEquals(2, names.size)
            }
        } finally {
            resolver.delete(Media.EXTERNAL_CONTENT_URI, selection, args)
        }
    }
}