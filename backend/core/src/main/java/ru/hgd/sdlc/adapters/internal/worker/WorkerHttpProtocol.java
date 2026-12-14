package ru.hgd.sdlc.adapters.internal.worker;

import java.net.URI;
import java.net.http.HttpRequest;

final class WorkerHttpProtocol {
    static final String VERSION_HEADER = "X-HGSDLC-Worker-Protocol-Version";
    static final String VERSION = "1";

    private WorkerHttpProtocol() {}

    static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).header(VERSION_HEADER, VERSION);
    }
}
