// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect_tp.R
import java.io.IOException
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal const val MAX_CONTENT = 65_536
private const val MAX_TURNS = 32

// Send the newest *whole* exchanges that fit, never a partial reply or a truncated prompt.
internal fun messages(turns: List<Turn>, prompt: String): JsonArray {
    var remaining = MAX_CONTENT - prompt.length
    var start = turns.size
    var pairs = 0
    while (start > 0 && pairs < MAX_TURNS - 1) {
        val turn = turns[start - 1]
        if (turn.complete) {
            remaining -= turn.prompt.length + turn.answer.length
            if (remaining < 0) break
            pairs++
        }
        start--
    }
    return buildJsonArray {
        for (i in start until turns.size) {
            val turn = turns[i]
            if (!turn.complete) continue
            addJsonObject { put("role", "user"); put("content", turn.prompt) }
            addJsonObject { put("role", "assistant"); put("content", turn.answer) }
        }
        addJsonObject { put("role", "user"); put("content", prompt) }
    }
}

internal class ChatSession(
    private val scope: CoroutineScope,
    readHistory: suspend () -> Conversation,
    private val saveHistory: suspend (Conversation) -> Unit,
    private val send: (NetworkPacket) -> Unit,
) {
    constructor(history: ChatHistory, send: (NetworkPacket) -> Unit) : this(
        CoroutineScope(Dispatchers.Main.immediate), history::read, history::write, send
    )

    var connected by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var conversation by mutableStateOf(Conversation())
        private set
    var models by mutableStateOf<List<String>>(emptyList())
        private set
    var historyError by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    var remoteError by mutableStateOf<String?>(null)
        private set
    var partial by mutableStateOf("")
        private set
    // Drafts survive rotation but are never written to history or Android's saved-state bundle.
    var draft by mutableStateOf("")
    private var modelsId by mutableStateOf<String?>(null)
    private var chatId by mutableStateOf<String?>(null)
    private var nextSeq = 0
    private var timeout: Job? = null

    val refreshing get() = modelsId != null
    val generating get() = chatId != null
    val canSend get() = connected && !refreshing && !generating && models.isNotEmpty()

    init {
        scope.launch {
            try {
                conversation = readHistory()
            } catch (e: IOException) {
                historyError = true
            } catch (e: SerializationException) {
                historyError = true
            }
            loaded = true
            if (connected) refresh()
        }
    }

    private fun save(snapshot: Conversation) {
        conversation = snapshot
        scope.launch {
            try {
                saveHistory(snapshot)
                historyError = false
            } catch (e: IOException) {
                historyError = true
            }
        }
    }

    fun connect() {
        if (connected) return
        connected = true
        refresh()
    }

    fun disconnect() {
        connected = false
        modelsId = null
        models = emptyList()
        timeout?.cancel()
        if (generating) finish(complete = false)
    }

    fun forget() {
        scope.cancel()
        draft = ""
        conversation = Conversation()
        loaded = false
    }

    fun select(model: String) {
        if (canSend && model in models && conversation.model != model) {
            save(conversation.copy(model = model))
        }
    }

    fun refresh() {
        if (!connected || !loaded || generating || refreshing) return
        dismissError()
        val id = UUID.randomUUID().toString()
        modelsId = id
        timeout = scope.launch {
            delay(40.seconds)
            fail(id, R.string.llm_timeout)
        }
        send(request(id, "models"))
    }

    fun submit(prompt: String): Boolean {
        if (!canSend || prompt.isBlank() || prompt.length > MAX_CONTENT) return false
        start(prompt, conversation.turns)
        return true
    }

    fun regenerate() {
        if (!canSend) return
        val turns = conversation.turns
        val prompt = turns.lastOrNull()?.prompt ?: return
        start(prompt, turns.dropLast(1))
    }

    private fun start(prompt: String, previous: List<Turn>) {
        dismissError()
        val model = checkNotNull(conversation.model)
        val id = UUID.randomUUID().toString()
        chatId = id
        nextSeq = 0
        val turns = buildList {
            addAll(if (previous.size < MAX_TURNS) previous else previous.subList(1, previous.size))
            add(Turn(prompt, model))
        }
        save(Conversation(model, turns))
        timeout = scope.launch {
            // Slightly longer than the desktop's overall timeout, including model loading.
            delay(16.minutes)
            fail(id, R.string.llm_timeout, cancel = true)
        }
        send(request(id, "chat").apply {
            set("model", model)
            set("messages", messages(previous, prompt))
        })
    }

    fun stop() {
        val id = chatId ?: return
        finish(complete = false)
        send(request(id, "cancel"))
    }

    fun clear() {
        draft = ""
        val id = chatId
        if (id != null) {
            timeout?.cancel()
            chatId = null
            partial = ""
            send(request(id, "cancel"))
        }
        dismissError()
        save(Conversation(conversation.model))
    }

    private fun finish(complete: Boolean) {
        timeout?.cancel()
        chatId = null
        val turns = conversation.turns
        val last = turns.last().copy(answer = partial, complete = complete)
        partial = ""
        save(conversation.copy(turns = turns.toMutableList().apply { this[lastIndex] = last }))
    }

    fun deliveryFailed(id: String) = fail(id, R.string.llm_delivery_failed)

    private fun fail(id: String, reason: Int, cancel: Boolean = false) {
        when (id) {
            modelsId -> {
                timeout?.cancel()
                modelsId = null
            }
            chatId -> {
                finish(complete = false)
                if (cancel) send(request(id, "cancel"))
            }
            else -> return
        }
        error = reason
    }

    fun dismissError() {
        error = null
        remoteError = null
    }

    fun receive(packet: NetworkPacket) {
        val id = packet.getString("requestId")
        if (id != chatId && id != modelsId) return
        val action = packet.getString("action")
        if (action == "error") {
            fail(id, R.string.llm_remote_error)
            remoteError = packet.getString("message").take(1024).takeIf { it.isNotBlank() }
            return
        }
        if (id == modelsId) {
            val names = packet.getJsonArray("models")
            if (action != "models" || names == null || names.size > 256 || names.any {
                    it !is JsonPrimitive || !it.isString || it.content.isBlank() || it.content.length > 512
                }) {
                return fail(id, R.string.llm_bad_response)
            }
            timeout?.cancel()
            modelsId = null
            models = names.map { (it as JsonPrimitive).content }.distinct()
            if (models.isEmpty()) {
                error = R.string.llm_no_models
            } else if (conversation.model !in models) {
                save(conversation.copy(model = models.first()))
            }
            return
        }
        if (action == "cancelled") return finish(complete = false)
        val seq = packet.getString("seq").toIntOrNull()
        if (action == "delta" && seq != null && seq in 0 until nextSeq) return
        if (seq != nextSeq) return fail(id, R.string.llm_incomplete, cancel = true)
        when (action) {
            "delta" -> {
                val text = packet.getString("text")
                if (text.isEmpty() || text.length > MAX_CONTENT - partial.length) {
                    return fail(id, R.string.llm_bad_response, cancel = true)
                }
                partial += text
                nextSeq++
            }
            "done" -> if (partial.isNotBlank()) finish(complete = true) else fail(id, R.string.llm_empty_reply)
            else -> fail(id, R.string.llm_bad_response, cancel = true)
        }
    }

    private fun request(id: String, action: String) = NetworkPacket(REQUEST).apply {
        set("requestId", id)
        set("action", action)
    }
}
