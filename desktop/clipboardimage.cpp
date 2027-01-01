// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
#include "clipboardimage.h"
#include "clipboardlistener.h"
#include <core/networkpacket.h>
#include <QBuffer>
#include <QFileInfo>
#include <QFutureWatcher>
#include <QImageReader>
#include <QTimer>
#include <QtConcurrentRun>

namespace
{
constexpr qint64 MiB = 1024 * 1024;

bool supported(const QByteArray &format)
{
    return format == "png" || format == "jpeg" || format == "webp" || format == "gif";
}

QImage decode(QByteArray data)
{
    QBuffer buffer(&data);
    buffer.open(QIODevice::ReadOnly);
    QImageReader reader(&buffer);
    reader.setAutoTransform(true);
    if (!supported(reader.format())) return {};
    const auto size = reader.size();
    if (size.isEmpty() || qint64(size.width()) * size.height() > 50'000'000) return {};
    return reader.read();
}

// KDE Connect delivers a sequential QIODevice. Data may already be buffered or
// arrive in fragments over either TLS or Bluetooth. Never wait on the GUI thread.
class Download final : public QObject
{
public:
    Download(const NetworkPacket &packet, QObject *parent)
        : QObject(parent)
        , stream(packet.payload())
        , size(packet.payloadSize())
        , revision(ClipboardListener::instance()->beginImageTransfer())
    {
        connect(stream.get(), &QIODevice::readyRead, this, &Download::read);
        connect(stream.get(), &QIODevice::readChannelFinished, this, &Download::finish);
        timeout.setSingleShot(true);
        connect(&timeout, &QTimer::timeout, this, &Download::deleteLater);
        read();
    }

    ~Download() override
    {
        if (stream) {
            stream->disconnect(this);
            stream->close();
        }
    }

private:
    void read()
    {
        timeout.start(30000);
        while (stream->bytesAvailable() > 0) {
            const auto chunk = stream->read(qMin<qint64>(64 * 1024, size - bytes.size()));
            if (chunk.isEmpty()) break;
            bytes.append(chunk);
            if (bytes.size() == size) {
                finish();
                return;
            }
        }
    }

    void finish()
    {
        stream->disconnect(this);
        stream->close();
        timeout.stop();
        if (bytes.size() != size) {
            deleteLater();
            return;
        }
        auto *watcher = new QFutureWatcher<QImage>(this);
        connect(watcher, &QFutureWatcher<QImage>::finished, this, [this, watcher] {
            ClipboardListener::instance()->setImage(watcher->result(), revision);
            deleteLater();
        });
        watcher->setFuture(QtConcurrent::run(decode, std::move(bytes)));
    }

    QSharedPointer<QIODevice> stream;
    const qint64 size;
    const quint64 revision;
    QByteArray bytes;
    QTimer timeout;
};
}

bool ClipboardImage::canSendFile(const QUrl &url)
{
    if (!url.isLocalFile()) return false;
    QFile file(url.toLocalFile());
    const QFileInfo info(file);
    if (!info.isFile() || info.isSymLink() || info.size() > 50 * MiB || !file.open(QIODevice::ReadOnly)) return false;
    return supported(QImageReader::imageFormat(&file));
}

void ClipboardImage::receive(const NetworkPacket &packet, QObject *owner, int limitMiB)
{
    if (!packet.payload()) return;
    if (packet.payloadSize() <= 0 || packet.payloadSize() > qMin(50, limitMiB) * MiB) {
        packet.payload()->close();
        return;
    }
    new Download(packet, owner);
}
