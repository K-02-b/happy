package com.slopus.happy.attachments

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PictureLibraryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun sameNameGetsANewFileWithoutTouchingTheOriginal() {
        val album = File(temp.root, "Happy")
        val first = PictureLibrary.reserve(album, "my.picture.gif")
        first.writeBytes(byteArrayOf(1, 2, 3))
        val second = PictureLibrary.reserve(album, "my.picture.gif")
        assertEquals("my.picture (1).gif", second.name)
        assertArrayEquals(byteArrayOf(1, 2, 3), first.readBytes())
        assertEquals(0L, second.length())
    }
}