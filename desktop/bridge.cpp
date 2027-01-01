#include "bridge.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkProxy>
#include <QNetworkReply>
#include <QSet>
#include <QTimer>
#include <QUuid>

using namespace Qt::StringLiterals;

namespace
{
constexpr int MaxText = 65536;
constexpr int MaxEventBytes = 512 * 1024;
constexpr int ReadSize = 64 * 1024;

QJsonObject errorBody(const QString &id, const QString &message)
{
    return {{"requestId"_L1, id}, {"action"_L1, u"error"_s}, {"message"_L1, message}};
}

bool validModel(const QString &id)
{
    return id.size() <= 512 && !QStringView(id).trimmed().isEmpty();
}

QByteArray chatPayload(const QJsonObject &request)
{
    const auto model = request.value("model"_L1).toString();
    const auto messages = request.value("messages"_L1).toArray();
    if (!validModel(model) || messages.isEmpty() || messages.size() > 64) {
        return {};
    }

    QJsonArray history;
    qsizetype remaining = MaxText;
    for (const auto entry : messages) {
        const auto message = entry.toObject();
        const auto role = message.value("role"_L1).toString();
        const auto content = message.value("content"_L1);
        if ((role != "user"_L1 && role != "assistant"_L1) || !content.isString()) {
            return {};
        }
        const auto text = content.toString();
        remaining -= text.size();
        if (remaining < 0 || (history.size() + 1 == messages.size() && (role != "user"_L1 || QStringView(text).trimmed().isEmpty()))) {
            return {};
        }
        history.append(QJsonObject{{"role"_L1, role}, {"content"_L1, text}});
    }
    const QJsonObject payload{{"model"_L1, model}, {"messages"_L1, history}, {"stream"_L1, true}};
    return QJsonDocument(payload).toJson(QJsonDocument::Compact);
}
}

// Each reply owns its parser and timers. Retire it before emitting a terminal
// packet: a response handler can start another request synchronously.
class Bridge::Request final : public QObject
{
public:
    Request(Bridge &bridge, QNetworkReply *reply, const QString &id, bool chat)
        : QObject(reply)
        , id(id)
        , m_bridge(bridge)
        , m_reply(reply)
        , m_chat(chat)
        , m_active(chat ? bridge.m_chat : bridge.m_models)
    {
        m_active = this;
        reply->setReadBufferSize(ReadSize);
        connect(reply, &QNetworkReply::readyRead, this, &Request::read);
        connect(reply, &QNetworkReply::finished, this, &Request::finished);
        QTimer::singleShot(chat ? 15 * 60 * 1000 : 15000, this, [this] {
            if (m_active == this) {
                fail(u"LM Studio timed out."_s);
            }
        });
        m_batch.setSingleShot(true);
        connect(&m_batch, &QTimer::timeout, this, &Request::flush);
    }

    const QString id;

    void stop()
    {
        m_active = nullptr;
        m_batch.stop();
        m_reply->disconnect(this);
        if (m_reply->isRunning()) {
            m_reply->abort();
        }
        m_reply->deleteLater();
    }

private:
    void fail(const QString &message)
    {
        stop();
        Q_EMIT m_bridge.response(errorBody(id, message));
    }

    bool read()
    {
        const int status = m_reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        if (status && (status < 200 || status >= 300)) {
            // Never forward arbitrary HTTP error bodies, which may echo secrets.
            fail(u"LM Studio returned HTTP %1."_s.arg(status));
            return false;
        }
        while (m_reply->bytesAvailable()) {
            const auto bytes = m_reply->read(ReadSize);
            m_bytes += bytes.size();
            if (m_bytes > (m_chat ? 64 * 1024 * 1024 : 2 * 1024 * 1024)) {
                fail(u"LM Studio response is too large."_s);
                return false;
            }
            if (!m_chat) {
                m_data += bytes;
            } else if (!consume(bytes)) {
                return false;
            }
        }
        return true;
    }

    void finished()
    {
        if (!read()) {
            return;
        }
        if (m_reply->error() == QNetworkReply::TimeoutError) {
            fail(u"LM Studio timed out."_s);
        } else if (m_reply->error() != QNetworkReply::NoError) {
            fail(u"Cannot reach LM Studio. Check the local server and port."_s);
        } else if (m_chat) {
            fail(u"LM Studio stream ended before [DONE]."_s);
        } else {
            sendModels();
        }
    }

    void sendModels()
    {
        const auto data = QJsonDocument::fromJson(m_data).object().value("data"_L1);
        if (!data.isArray()) {
            fail(u"Invalid LM Studio model list."_s);
            return;
        }
        QJsonArray models;
        QSet<QString> seen;
        const auto entries = data.toArray();
        for (const auto entry : entries) {
            const auto model = entry.toObject().value("id"_L1).toString();
            if (validModel(model) && !seen.contains(model)) {
                seen.insert(model);
                models.append(model);
                if (models.size() == 256) {
                    break;
                }
            }
        }
        stop();
        Q_EMIT m_bridge.response({{"requestId"_L1, id}, {"action"_L1, u"models"_s}, {"models"_L1, models}});
    }

    // Keep bytes until a whole SSE event arrives, including across UTF-8 and
    // CRLF boundaries. A blank line dispatches all data fields together.
    bool consume(QByteArrayView bytes)
    {
        for (const char c : bytes) {
            if (c == '\n' && m_afterCR) {
                m_afterCR = false;
                continue;
            }
            m_afterCR = c == '\r';
            if (m_afterCR || c == '\n') {
                if (!line(m_line)) {
                    return false;
                }
                m_line.resize(0);
            } else if (m_line.size() + m_data.size() >= MaxEventBytes) {
                fail(u"LM Studio stream event is too large."_s);
                return false;
            } else {
                m_line += c;
            }
        }
        return true;
    }

    bool line(QByteArrayView field)
    {
        if (m_firstLine) {
            m_firstLine = false;
            if (field.startsWith("\xef\xbb\xbf")) {
                field = field.sliced(3);
            }
        }
        if (field.isEmpty()) {
            if (!m_data.isEmpty() && !dispatch()) {
                return false;
            }
            m_data.resize(0);
        } else if (field.startsWith("data:")) {
            field = field.sliced(5);
            if (field.startsWith(' ')) {
                field = field.sliced(1);
            }
            m_data.append(field);
            m_data += '\n';
        } else if (field.startsWith("event:") && field.sliced(6).trimmed() == "error") {
            fail(u"LM Studio reported a stream error."_s);
            return false;
        }
        return true;
    }

    bool dispatch()
    {
        const auto data = QByteArrayView(m_data).trimmed();
        if (data.isEmpty()) {
            return true;
        }
        if (data == "[DONE]") {
            if (!m_chars) {
                fail(u"LM Studio returned no assistant text."_s);
                return false;
            }
            flush();
            if (m_active == this) {
                stop();
                Q_EMIT m_bridge.response({{"requestId"_L1, id}, {"action"_L1, u"done"_s}, {"seq"_L1, m_seq}});
            }
            return false;
        }
        const auto chunk = QJsonDocument::fromJson(m_data).object();
        if (chunk.contains("error"_L1)) {
            fail(u"LM Studio reported a stream error."_s);
            return false;
        }
        const auto choices = chunk.value("choices"_L1);
        if (choices.isArray() && choices.toArray().isEmpty() && chunk.contains("usage"_L1)) {
            return true;
        }
        const auto choice = choices.toArray().at(0).toObject();
        const auto delta = choice.value("delta"_L1);
        const auto content = delta.toObject().value("content"_L1);
        if (!delta.isObject() || (!content.isUndefined() && !content.isNull() && !content.isString())) {
            fail(u"Invalid LM Studio stream data."_s);
            return false;
        }
        const auto text = content.toString();
        if (!text.isEmpty()) {
            m_chars += text.size();
            if (m_chars > MaxText) {
                fail(u"LM Studio answer is too long."_s);
                return false;
            }
            m_pending += text;
            if (!m_batch.isActive()) {
                m_batch.start(75);
            }
        }
        return true;
    }

    void flush()
    {
        if (m_pending.isEmpty()) {
            return;
        }
        QString text;
        text.swap(m_pending);
        Q_EMIT m_bridge.response({{"requestId"_L1, id}, {"action"_L1, u"delta"_s}, {"seq"_L1, m_seq++}, {"text"_L1, text}});
    }

    Bridge &m_bridge;
    QNetworkReply *const m_reply;
    const bool m_chat;
    Request *&m_active;
    qsizetype m_bytes = 0;
    QByteArray m_data;
    QByteArray m_line;
    bool m_afterCR = false;
    bool m_firstLine = true;
    QTimer m_batch;
    QString m_pending;
    qsizetype m_chars = 0;
    int m_seq = 0;
};

Bridge::Bridge(quint16 port, const QByteArray &token, QObject *parent)
    : QObject(parent)
    , m_network(this)
    , m_port(port)
    , m_token(token)
{
    m_network.setProxy(QNetworkProxy(QNetworkProxy::NoProxy));
}

Bridge::~Bridge()
{
    if (m_chat) {
        m_chat->stop();
    }
    if (m_models) {
        m_models->stop();
    }
}

void Bridge::handle(const QJsonObject &request)
{
    const auto id = request.value("requestId"_L1).toString();
    if (id.size() > 64 || QUuid::fromString(id).isNull()) {
        return;
    }
    const auto action = request.value("action"_L1).toString();
    if (action == "cancel"_L1) {
        if (m_chat && m_chat->id == id) {
            m_chat->stop();
            Q_EMIT response({{"requestId"_L1, id}, {"action"_L1, u"cancelled"_s}});
        }
        return;
    }
    if ((m_chat && m_chat->id == id) || (m_models && m_models->id == id)) {
        return;
    }
    const bool chat = action == "chat"_L1;
    if (!chat && action != "models"_L1) {
        Q_EMIT response(errorBody(id, u"Unknown action."_s));
        return;
    }
    if (chat ? m_chat : m_models) {
        Q_EMIT response(errorBody(id, u"Another request is already in progress."_s));
        return;
    }
    const auto payload = chat ? chatPayload(request) : QByteArray();
    if (chat && payload.isEmpty()) {
        Q_EMIT response(errorBody(id, u"Invalid model or chat history."_s));
        return;
    }
    if (!m_port || m_token.contains('\r') || m_token.contains('\n') || m_token.contains('\0')) {
        Q_EMIT response(errorBody(id, u"Invalid local server configuration."_s));
        return;
    }

    QUrl url(u"http://127.0.0.1"_s);
    url.setPort(m_port);
    url.setPath(chat ? u"/v1/chat/completions"_s : u"/v1/models"_s);
    QNetworkRequest http(url);
    http.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::ManualRedirectPolicy);
    http.setAttribute(QNetworkRequest::CookieLoadControlAttribute, QNetworkRequest::Manual);
    http.setAttribute(QNetworkRequest::CookieSaveControlAttribute, QNetworkRequest::Manual);
    http.setAttribute(QNetworkRequest::AuthenticationReuseAttribute, QNetworkRequest::Manual);
    http.setTransferTimeout(120000);
    http.setRawHeader("Accept-Encoding", "identity");
    if (!m_token.isEmpty()) {
        http.setRawHeader("Authorization", "Bearer " + m_token);
    }
    if (chat) {
        http.setHeader(QNetworkRequest::ContentTypeHeader, u"application/json"_s);
        http.setRawHeader("Accept", "text/event-stream");
    }
    auto *reply = chat ? m_network.post(http, payload) : m_network.get(http);
    new Request(*this, reply, id, chat);
}
