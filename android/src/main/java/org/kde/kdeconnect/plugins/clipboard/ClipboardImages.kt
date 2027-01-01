// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.clipboard

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.NetworkPacket
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal object ClipboardImages {
    // Do not advertise generic clipboard.file reception: it enables automatic transfer
    // of arbitrary copied documents, even if this phone would subsequently discard them.
    const val TYPE = "kdeconnect.clipboard.image"
    const val FILE = "kdeconnect.clipboard.file"
    private const val LIMIT = 50L * 1024 * 1024
    private val publish = Mutex()
    private val uploadStatus = object : Device.SendPacketStatusCallback() {
        override fun onSuccess() = Unit
        override fun onFailure(e: Throwable) {
            Log.w("ClipboardImages", "Photo upload failed")
        }
    }

    private fun extension(file: File): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 50_000_000) return null
        return when (bounds.outMimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> null
        }
    }

    // Some providers return pipes without a known length. Snapshot once, rather than
    // reopening a URI after Android has revoked its transient clipboard permission.
    internal suspend fun copyImage(input: InputStream, output: OutputStream, expected: Long? = null): Boolean {
        if (expected != null && expected !in 1..LIMIT) return false
        val buffer = ByteArray(32 * 1024)
        var size = 0L
        while (size != expected) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            if (size > (expected ?: LIMIT)) return false
            output.write(buffer, 0, count)
        }
        return size > 0 && (expected == null || size == expected)
    }

    private suspend inline fun staged(context: Context, block: (File) -> Boolean): Boolean {
        return try {
            val file = File.createTempFile("clip-", ".part", context.cacheDir)
            try {
                block(file)
            } finally {
                file.delete()
            }
        } catch (e: IOException) {
            Log.w("ClipboardImages", "Image transfer failed")
            false
        } catch (e: SecurityException) {
            Log.w("ClipboardImages", "Clipboard permission expired")
            false
        }
    }

    suspend fun send(context: Context, device: Device, uri: Uri): Boolean {
        if (uri.scheme != "content") return false
        val type = when {
            device.supportsPacketType(TYPE) -> TYPE
            device.supportsPacketType(FILE) -> FILE
            else -> return false
        }
        return staged(context) { file ->
            val resolver = context.contentResolver
            if (resolver.getType(uri)?.startsWith("image/") != true) return@staged false
            val input = resolver.openInputStream(uri) ?: return@staged false
            if (!input.use { source -> file.outputStream().use { copyImage(source, it) } }) return@staged false
            val suffix = extension(file) ?: return@staged false
            currentCoroutineContext().ensureActive()
            val packet = NetworkPacket(type).apply { set("filename", "clipboard.$suffix") }
            file.inputStream().use {
                packet.payload = NetworkPacket.Payload(it, file.length())
                device.sendPacketBlocking(packet, uploadStatus, sendPayloadFromSameThread = true)
            }
        }
    }

    suspend fun receive(context: Context, listener: ClipboardListener, revision: Long, payload: NetworkPacket.Payload): Boolean =
        staged(context) { file ->
            val input = payload.inputStream ?: return@staged false
            if (!file.outputStream().use { copyImage(input, it, payload.payloadSize) }) return@staged false
            val suffix = extension(file) ?: return@staged false
            publish.withLock {
                val directory = File(context.cacheDir, "clipboard-images")
                directory.mkdirs()
                // Never use a peer-supplied filename or expose a partially written image.
                val target = File(directory, "${file.nameWithoutExtension}.$suffix")
                if (!file.renameTo(target)) return@withLock false
                var shared = false
                try {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
                    withContext(Dispatchers.Main) { shared = listener.setImage(uri, revision) }
                    if (shared) directory.listFiles()?.forEach { if (it != target) it.delete() }
                    shared
                } finally {
                    if (!shared) target.delete()
                }
            }
        }
}
