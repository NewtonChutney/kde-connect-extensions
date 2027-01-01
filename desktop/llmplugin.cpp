// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
#include "bridge.h"

#include <KPluginFactory>
#include <core/kdeconnectplugin.h>

using namespace Qt::StringLiterals;

class LlmPlugin final : public KdeConnectPlugin
{
    Q_OBJECT

public:
    LlmPlugin(QObject *parent, const QVariantList &args)
        : KdeConnectPlugin(parent, args)
        , bridge(config()->getString(u"port"_s, u"1234"_s).toUShort(), config()->getByteArray(u"token"_s, {}))
    {
        connect(&bridge, &Bridge::response, this, [this](const QJsonObject &body) {
            NetworkPacket packet(u"kdeconnect.llm.response"_s, body.toVariantMap());
            sendPacket(packet);
        });
    }

    void receivePacket(const NetworkPacket &packet) override
    {
        bridge.handle(QJsonObject::fromVariantMap(packet.body()));
    }

private:
    Bridge bridge;
};

K_PLUGIN_CLASS_WITH_JSON(LlmPlugin, "kdeconnect_llm.json")

#include "llmplugin.moc"
