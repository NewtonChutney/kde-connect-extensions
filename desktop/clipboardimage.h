// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
#pragma once

class NetworkPacket;
class QObject;
class QUrl;

namespace ClipboardImage
{
bool canSendFile(const QUrl &url);
void receive(const NetworkPacket &packet, QObject *owner, int limitMiB);
}
