#pragma once

#include <QJsonObject>
#include <QNetworkAccessManager>
#include <QObject>

class Bridge : public QObject
{
    Q_OBJECT

public:
    Bridge(quint16 port, const QByteArray &token, QObject *parent = nullptr);
    ~Bridge() override;

    void handle(const QJsonObject &request);
    Q_SIGNAL void response(const QJsonObject &body);

private:
    class Request;
    QNetworkAccessManager m_network;
    const quint16 m_port;
    const QByteArray m_token;
    Request *m_models = nullptr;
    Request *m_chat = nullptr;
};
