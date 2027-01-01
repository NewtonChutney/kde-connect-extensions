// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.clipboard

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ClipboardImagesTest {
    @Test
    fun snapshotUnknownLengthAndTransferMultipleChunks() = runBlocking {
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        for (size in listOf(null, bytes.size.toLong())) {
            val out = ByteArrayOutputStream()
            assertTrue(ClipboardImages.copyImage(bytes.inputStream(), out, size))
            assertArrayEquals(bytes, out.toByteArray())
        }
    }

    @Test
    fun rejectEmptyShortAndOversizePayloads() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3)
        val out = ByteArrayOutputStream()
        for (size in listOf(-1L, 0L, 2L, 4L, 50L * 1024 * 1024 + 1)) {
            assertFalse(ClipboardImages.copyImage(bytes.inputStream(), out, size))
        }
        assertFalse(ClipboardImages.copyImage(byteArrayOf().inputStream(), out))
    }
}
