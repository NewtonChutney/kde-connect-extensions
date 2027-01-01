// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import org.kde.kdeconnect.helpers.JsonHelper.json
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@Serializable
internal data class Turn(
    val prompt: String,
    val model: String,
    val answer: String = "",
    val complete: Boolean = false,
)

@Serializable
internal data class Conversation(val model: String? = null, val turns: List<Turn> = emptyList())

@OptIn(ExperimentalSerializationApi::class)
internal class ChatHistory(private val context: Context, private val deviceId: String) {
    // The framework validates device identifiers as [a-zA-Z0-9_-]{32,38}.
    private val file by lazy { AtomicFile(File(context.noBackupFilesDir, "llm-$deviceId.json")) }

    suspend fun read(): Conversation = withContext(io) {
        try {
            file.openRead().use { json.decodeFromStream<Conversation>(it) }
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            Conversation()
        }
    }

    suspend fun write(conversation: Conversation) = withContext(io) {
        val output = file.startWrite()
        try {
            json.encodeToStream(conversation, output)
            file.finishWrite(output)
        } catch (e: IOException) {
            file.failWrite(output)
            throw e
        }
    }

    fun delete() {
        CoroutineScope(io).launch { file.delete() }
    }

    companion object {
        // Order snapshots and unpair deletions even when Android replaces a plugin instance.
        private val io = Dispatchers.IO.limitedParallelism(1)
    }
}
