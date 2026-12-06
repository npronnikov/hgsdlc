package ru.hgd.sdlc.application.repochat.service;

import java.io.IOException;

/** Получатель событий хода (NDJSON-стрим клиента). Исключение записи = клиент отключился. */
public interface RepoChatTurnSink {
    void send(RepoChatTurnEvent event) throws IOException;
}
