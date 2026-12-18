package ru.hgd.sdlc.application.settings.port.out;

public interface FirstRunCatalogReader {
    Status read(String codingAgent);

    record Status(boolean empty, boolean compatiblePublishedFlow) {}
}
