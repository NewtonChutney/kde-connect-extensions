// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.ui.compose.KdeTheme

class LlmActivity : AppCompatActivity(), Device.PluginsChangedListener {
    private var device: Device? = null
    private var chat by mutableStateOf<ChatSession?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = KdeConnect.getInstance().getDevice(intent.getStringExtra(EXTRA_DEVICE_ID))
            ?: return finish()
        device = target
        target.addPluginsChangedListener(this)
        onPluginsChanged(target)
        enableEdgeToEdge()
        setContent {
            val name by target.nameFlow.collectAsStateWithLifecycle()
            KdeTheme(this) { ChatScreen(name, chat, ::finish) }
        }
    }

    // Called after packet routing is ready, even when KDE Connect replaces the plugin.
    override fun onPluginsChanged(device: Device) {
        runOnUiThread {
            if (this.device !== device) return@runOnUiThread
            if (!device.isPaired) return@runOnUiThread finish()
            val plugin = device.getPlugin<LlmPlugin>()
            if (plugin != null) chat = plugin.openChat()
            if (plugin != null && device.isReachable) chat?.connect() else chat?.disconnect()
        }
    }

    override fun onDestroy() {
        device?.removePluginsChangedListener(this)
        device = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"
    }
}
