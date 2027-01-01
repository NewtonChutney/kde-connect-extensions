// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.NetworkPacket

class ChatSessionTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val sent = mutableListOf<NetworkPacket>()
    private var saved = Conversation()
    private val chat = ChatSession(scope, { saved }, { saved = it }, { sent.add(it) })
    private val latestId get() = sent.last().getString("requestId")

    @After
    fun tearDown() = scope.cancel()

    private fun reply(action: String, id: String = latestId, seq: Int = 0, text: String = "") {
        chat.receive(NetworkPacket(RESPONSE).apply {
            set("requestId", id)
            set("action", action)
            when (action) {
                "models" -> set("models", listOf("small", "large"))
                "delta", "done" -> {
                    set("seq", seq)
                    if (action == "delta") set("text", text)
                }
                "error" -> set("message", text)
            }
        })
    }

    private fun open() {
        chat.connect()
        reply("models")
    }

    @Test
    fun orderedReplyIgnoresRepeatedDeltasAndStaleModelErrors() {
        open()
        val modelId = latestId
        chat.select("large")
        chat.submit("hello")
        assertNotEquals(modelId, latestId)
        assertEquals("large", sent.last().getString("model"))
        assertFalse(chat.submit("while busy"))
        reply("error", modelId, text = "stale")
        reply("delta", text = "Good")
        reply("delta", text = "Good")
        assertEquals("Good", chat.partial)
        reply("delta", seq = 1, text = " morning!")
        reply("done", seq = 2)
        assertEquals(Turn("hello", "large", "Good morning!", true), saved.turns.single())
        chat.submit("next")
        val messages = sent.last().getJsonArray("messages")!!
        assertEquals(listOf("user", "assistant", "user"), messages.map { it.jsonObject.getValue("role").jsonPrimitive.content })
        assertEquals(listOf("hello", "Good morning!", "next"), messages.map { it.jsonObject.getValue("content").jsonPrimitive.content })
    }

    @Test
    fun missingChunkCancelsInsteadOfPersistingCorruptContext() {
        open()
        chat.submit("first")
        val id = latestId
        reply("delta", text = "partial")
        reply("done", seq = 2)
        assertFalse(chat.generating)
        assertEquals("cancel", sent.last().getString("action"))
        assertEquals(id, latestId)
        assertEquals(Turn("first", "small", "partial", false), saved.turns.single())
        chat.submit("second")
        assertEquals(1, sent.last().getJsonArray("messages")!!.size)
    }

    @Test
    fun stoppingAndRegeneratingDoesNotDuplicateThePromptOrAcceptLatePackets() {
        open()
        chat.submit("one")
        val stopped = latestId
        chat.stop()
        assertEquals(stopped, latestId)
        assertEquals("cancel", sent.last().getString("action"))
        chat.regenerate()
        assertNotEquals(stopped, latestId)
        assertEquals(1, sent.last().getJsonArray("messages")!!.size)
        chat.deliveryFailed(stopped)
        reply("cancelled", stopped)
        reply("delta", stopped, text = "late")
        reply("delta", text = "new")
        reply("done", seq = 1)
        assertEquals(Turn("one", "small", "new", true), saved.turns.single())
    }

    @Test
    fun reconnectOnlyReloadsModelsAndPreservesInterruptedTurns() {
        open()
        chat.select("large")
        chat.submit("hello")
        val interrupted = latestId
        reply("delta", text = "local")
        chat.disconnect()
        assertFalse(chat.submit("offline"))
        chat.connect()
        chat.connect()
        reply("models")
        reply("done", interrupted, seq = 1)
        assertEquals(listOf("models", "chat", "models"), sent.map { it.getString("action") })
        assertEquals("large", chat.conversation.model)
        assertEquals(Turn("hello", "large", "local", false), saved.turns.single())
        assertTrue(chat.canSend)
    }

    @Test
    fun clearDuringGenerationPreventsLateReplyFromReappearing() {
        open()
        chat.submit("private")
        val id = latestId
        reply("delta", text = "some")
        chat.clear()
        reply("delta", id, 1, "more")
        reply("done", id, 2)
        assertTrue(saved.turns.isEmpty())
        assertEquals("", chat.partial)
        assertFalse(chat.generating)
    }

    @Test
    fun contextUsesWholeExchangesAndCountsUtf16Units() {
        open()
        val astral = "\uD800\uDC00"
        val prompt = "p".repeat(MAX_CONTENT - 2)
        assertFalse(chat.submit(prompt + astral + "!"))
        assertTrue(chat.submit(prompt + astral))
        val pair = Turn("a", "small", "b", true)
        assertEquals(3, messages(listOf(pair), prompt).size)
        assertEquals(1, messages(listOf(pair), prompt + "!").size)
        val longHistory = List(50) { pair.copy(prompt = it.toString()) }
        val packet = messages(longHistory, "last")
        assertEquals(63, packet.size)
        assertEquals("19", packet.first().jsonObject.getValue("content").jsonPrimitive.content)
    }
}
