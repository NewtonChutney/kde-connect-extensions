#include "../bridge.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QSignalSpy>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTest>

using namespace Qt::StringLiterals;

namespace
{
const QString ChatId = u"5f5dcdb3-abad-44cc-80fb-12cf914525a8"_s;
const QString OtherId = u"272ba7c6-fd17-4517-930e-a58e047a95e0"_s;

QJsonObject prompt(const QString &id = ChatId)
{
    const QJsonObject message{{"role"_L1, u"user"_s}, {"content"_L1, u"Hello"_s}, {"name"_L1, u"ignored"_s}};
    return {{"requestId"_L1, id},
            {"action"_L1, u"chat"_s},
            {"model"_L1, u"local"_s},
            {"messages"_L1, QJsonArray{message}},
            {"tools"_L1, QJsonArray{true}},
            {"stream"_L1, false},
            {"url"_L1, u"http://example.invalid"_s}};
}

QJsonObject packet(const QSignalSpy &spy, int index)
{
    return spy.at(index).first().toJsonObject();
}

constexpr auto StreamHeaders = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n";
constexpr auto Token = "data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}\n\n";

class LocalServer : public QTcpServer
{
public:
    // Called by QTRY_VERIFY while Qt drives both ends of the connection.
    bool received()
    {
        if (!socket) {
            socket = nextPendingConnection();
            if (!socket) {
                return false;
            }
            request.clear();
        }
        request += socket->readAll();
        const auto end = request.indexOf("\r\n\r\n");
        if (end < 0) {
            return false;
        }
        const auto headers = request.first(end).toLower().split('\n');
        for (const auto &line : headers) {
            if (line.startsWith("content-length:")) {
                return request.size() - end - 4 >= line.sliced(15).trimmed().toInt();
            }
        }
        return request.startsWith("GET ");
    }

    QTcpSocket *socket = nullptr;
    QByteArray request;
};
}

class BridgeTest : public QObject
{
    Q_OBJECT

private Q_SLOTS:
    void models()
    {
        LocalServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        Bridge bridge(server.serverPort(), "secret");
        QSignalSpy responses(&bridge, &Bridge::response);
        bridge.handle({{"action"_L1, u"models"_s}, {"requestId"_L1, OtherId}});
        QTRY_VERIFY(server.received());
        QVERIFY(server.request.startsWith("GET /v1/models HTTP/1.1\r\n"));
        QVERIFY(server.request.toLower().contains("\r\nauthorization: bearer secret\r\n"));
        server.socket->write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n"
                             R"({"data":[{"id":"one","private":"metadata"},{"id":"one"},{"id":3},{"id":"two"}]})");
        server.socket->disconnectFromHost();
        QTRY_COMPARE(responses.size(), 1);
        const QJsonObject expected{{"requestId"_L1, OtherId}, {"action"_L1, u"models"_s}, {"models"_L1, QJsonArray{u"one"_s, u"two"_s}}};
        QCOMPARE(packet(responses, 0), expected);
    }

    void fragmentedStream()
    {
        LocalServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        Bridge bridge(server.serverPort(), {});
        QSignalSpy responses(&bridge, &Bridge::response);
        bridge.handle(prompt());
        QTRY_VERIFY(server.received());
        QVERIFY(server.request.startsWith("POST /v1/chat/completions HTTP/1.1\r\n"));
        QVERIFY(!server.request.toLower().contains("authorization:"));
        const auto body = server.request.sliced(server.request.indexOf("\r\n\r\n") + 4);
        const auto expected = QJsonDocument::fromJson(R"({"model":"local","stream":true,"messages":[{"role":"user","content":"Hello"}]})");
        QCOMPARE(QJsonDocument::fromJson(body), expected);

        server.socket->write(StreamHeaders);
        server.socket->write("\xef\xbb\xbf: heartbeat\r\n\r\ndata:\r\n\r\n"
                             "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\r\n\r\n"
                             "data: {\"choices\":\r\ndata: [{\"delta\":{\"content\":\"A\"}}]}\r\n\r\n"
                             "data:{\"choices\":[{\"delta\":{\"content\":\"B\"}}]}\n\n"
                             "data: {\"choices\":[{\"delta\":{\"content\":\"\xe2");
        // Waiting for the batch forces a read boundary inside a UTF-8 character.
        QTRY_COMPARE(responses.size(), 1);
        const QJsonObject first{{"action"_L1, u"delta"_s}, {"requestId"_L1, ChatId}, {"seq"_L1, 0}, {"text"_L1, u"AB"_s}};
        QCOMPARE(packet(responses, 0), first);
        server.socket->write("\x82\xac\"}}]}\r\n\r\n"
                             "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                             "data: {\"choices\":[],\"usage\":{}}\n\n"
                             "data: [DONE]\n\n");
        QTRY_COMPARE(responses.size(), 3);
        const QJsonObject last{{"action"_L1, u"delta"_s}, {"requestId"_L1, ChatId}, {"seq"_L1, 1}, {"text"_L1, u"\u20ac"_s}};
        const QJsonObject done{{"action"_L1, u"done"_s}, {"requestId"_L1, ChatId}, {"seq"_L1, 2}};
        QCOMPARE(packet(responses, 1), last);
        QCOMPARE(packet(responses, 2), done);
    }

    void cancellation()
    {
        LocalServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        Bridge bridge(server.serverPort(), {});
        QSignalSpy responses(&bridge, &Bridge::response);
        bridge.handle(prompt());
        QTRY_VERIFY(server.received());
        server.socket->write(StreamHeaders);
        server.socket->write(Token);
        QTRY_COMPARE(responses.size(), 1);
        bridge.handle({{"action"_L1, u"cancel"_s}, {"requestId"_L1, OtherId}});
        bridge.handle(prompt());
        bridge.handle(prompt(OtherId));
        QCOMPARE(responses.size(), 2);
        QCOMPARE(packet(responses, 1).value("requestId"_L1).toString(), OtherId);
        QCOMPARE(packet(responses, 1).value("action"_L1).toString(), u"error"_s);
        bridge.handle({{"action"_L1, u"cancel"_s}, {"requestId"_L1, ChatId}});
        QTRY_COMPARE(server.socket->state(), QAbstractSocket::UnconnectedState);
        QCOMPARE(responses.size(), 3);
        const QJsonObject cancelled{{"action"_L1, u"cancelled"_s}, {"requestId"_L1, ChatId}};
        QCOMPARE(packet(responses, 2), cancelled);

        server.socket = nullptr;
        bridge.handle(prompt(OtherId));
        QTRY_VERIFY(server.received());
        server.socket->write(StreamHeaders);
        server.socket->write(Token);
        server.socket->write("data: [DONE]\n\n");
        QTRY_COMPARE(responses.size(), 5);
        QCOMPARE(packet(responses, 3).value("seq"_L1).toInt(-1), 0);
        QCOMPARE(packet(responses, 4).value("requestId"_L1).toString(), OtherId);
        QCOMPARE(packet(responses, 4).value("action"_L1).toString(), u"done"_s);
    }

    void errors_data()
    {
        QTest::addColumn<QByteArray>("reply");
        QTest::newRow("auth") << QByteArray("HTTP/1.1 401 Unauthorized\r\nContent-Length: 6\r\n\r\nsecret");
        QTest::newRow("redirect") << QByteArray("HTTP/1.1 307 Temporary Redirect\r\nLocation: /other\r\nContent-Length: 0\r\n\r\n");
        QTest::newRow("error event") << QByteArray(StreamHeaders) + "data: {\"error\":{\"message\":\"secret\"}}\n\n";
        QTest::newRow("invalid JSON") << QByteArray(StreamHeaders) + "data: not-json\n\n";
        QTest::newRow("bad shape") << QByteArray(StreamHeaders) + "data: {}\n\n";
        QTest::newRow("missing terminator") << QByteArray(StreamHeaders) + Token;
        QTest::newRow("oversized event") << QByteArray(StreamHeaders) + "data: " + QByteArray(600000, 'x');
    }

    void errors()
    {
        QFETCH(QByteArray, reply);
        LocalServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        Bridge bridge(server.serverPort(), "secret");
        QSignalSpy responses(&bridge, &Bridge::response);
        bridge.handle(prompt());
        QTRY_VERIFY(server.received());
        server.socket->write(reply);
        // A malformed or oversized event must fail even if the server keeps streaming.
        if (reply.endsWith(Token)) {
            server.socket->disconnectFromHost();
        }
        QTRY_VERIFY(!responses.isEmpty() && packet(responses, responses.size() - 1).value("action"_L1).toString() == "error"_L1);
        const auto error = packet(responses, responses.size() - 1);
        QCOMPARE(error.value("requestId"_L1).toString(), ChatId);
        QVERIFY(!error.value("message"_L1).toString().isEmpty());
        QVERIFY(!error.value("message"_L1).toString().contains("secret"_L1));
        QVERIFY(!server.hasPendingConnections());
    }

    void invalidHistory()
    {
        LocalServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        Bridge bridge(server.serverPort(), {});
        QSignalSpy responses(&bridge, &Bridge::response);
        auto request = prompt();
        auto reject = [&](const QJsonArray &messages) {
            request.insert("messages"_L1, messages);
            bridge.handle(request);
            QCOMPARE(responses.size(), 1);
            QCOMPARE(packet(responses, 0).value("action"_L1).toString(), u"error"_s);
            responses.clear();
        };
        const QJsonObject user{{"role"_L1, u"user"_s}, {"content"_L1, u"hello"_s}};
        reject({QJsonObject{{"role"_L1, u"system"_s}, {"content"_L1, u"inject"_s}}, user});
        reject({user, QJsonObject{{"role"_L1, u"assistant"_s}, {"content"_L1, u"unfinished"_s}}});
        reject({user, QJsonObject{{"role"_L1, u"user"_s}, {"content"_L1, QString(65532, u'x')}}});
        reject({QJsonObject{{"role"_L1, u"user"_s}, {"content"_L1, 42}}});
        QJsonArray longHistory;
        for (int i = 0; i < 65; ++i) {
            longHistory.append(user);
        }
        reject(longHistory);
    }

    void disconnectAbortsRequest()
    {
        LocalServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        {
            Bridge bridge(server.serverPort(), {});
            bridge.handle(prompt());
            QTRY_VERIFY(server.received());
            server.socket->write(StreamHeaders);
        }
        QTRY_COMPARE(server.socket->state(), QAbstractSocket::UnconnectedState);
    }
};

QTEST_GUILESS_MAIN(BridgeTest)

#include "bridgetest.moc"
