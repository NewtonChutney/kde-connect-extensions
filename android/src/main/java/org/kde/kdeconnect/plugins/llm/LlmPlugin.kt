// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect_tp.R

internal const val REQUEST = "kdeconnect.llm.request"
internal const val RESPONSE = "kdeconnect.llm.response"

@LoadablePlugin
class LlmPlugin : Plugin() {
    override val displayName get() = context.getString(R.string.pref_plugin_llm)
    override val description get() = context.getString(R.string.pref_plugin_llm_desc)
    override val supportedPacketTypes = arrayOf(RESPONSE)
    override val outgoingPacketTypes = arrayOf(REQUEST)
    override val keepAliveWhenUnreachable = true

    override fun getUiButtons() = listOf(
        PluginUiButton(displayName, R.drawable.llm_chat_24dp) { activity ->
            activity.startActivity(Intent(activity, LlmActivity::class.java).apply {
                putExtra(LlmActivity.EXTRA_DEVICE_ID, device.deviceId)
            })
        }
    )

    // One session per device, shared across rotations and windows. All access, including
    // link callbacks, is serialized on the UI thread. Only open history on explicit use.
    private var session: ChatSession? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    internal fun openChat(): ChatSession = session ?: ChatSession(
        ChatHistory(context, device.deviceId), ::send
    ).also { session = it }

    private fun send(packet: NetworkPacket) {
        val id = packet.getString("requestId")
        if (!device.isPaired || !device.isReachable || device.getPlugin<LlmPlugin>() !== this) {
            session?.disconnect()
            return
        }
        device.sendPacket(packet, object : Device.SendPacketStatusCallback() {
            override fun onSuccess() = Unit
            override fun onFailure(e: Throwable) {
                main.post { session?.deliveryFailed(id) }
            }
        })
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if (np.type != RESPONSE) return false
        main.post { session?.receive(np) }
        return true
    }

    override fun onDestroy() {
        main.post { session?.disconnect() }
    }

    override fun onDeviceUnpaired(context: Context, deviceId: String) {
        main.post {
            session?.disconnect()
            session?.forget()
            session = null
            ChatHistory(context, deviceId).delete()
        }
    }
}
