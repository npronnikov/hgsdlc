package ru.hgd.sdlc.adapters.rest.settings;

import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.rest.SseStreamHub;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

final class WorkerAppLogRelay {
    private static final SseStreamHub SSE = SseStreamHub.named("worker-app-logs");

    private WorkerAppLogRelay() {}

    static ResponseEntity<SseEmitter> open(InputStream upstream) {
        var emitter = new SseEmitter(0L);
        var connection = SSE.open(emitter);
        connection.onCancel(() -> close(upstream));
        Thread.startVirtualThread(() -> forward(upstream, connection));
        return AppLogEventStream.response(emitter);
    }

    private static void forward(InputStream upstream, SseStreamHub.Connection connection) {
        try (var reader = new BufferedReader(new InputStreamReader(upstream, StandardCharsets.UTF_8))) {
            var frame = SseEmitter.event();
            boolean hasData = false;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (hasData) {
                        send(connection, frame);
                    }
                    frame = SseEmitter.event();
                    hasData = false;
                } else if (line.startsWith("event:")) {
                    frame.name(fieldValue(line));
                } else if (line.startsWith("id:")) {
                    frame.id(fieldValue(line));
                } else if (line.startsWith("data:")) {
                    frame.data(fieldValue(line));
                    hasData = true;
                }
            }
            SSE.close(connection);
            connection.emitter.complete();
        } catch (IOException failure) {
            SSE.abort(connection, failure);
        }
    }

    private static void send(SseStreamHub.Connection connection, SseEmitter.SseEventBuilder frame) {
        // Keep at most one upstream frame queued per downstream connection.
        var sent = new CompletableFuture<Void>();
        SSE.execute(() -> {
            try {
                SSE.write(connection, frame);
            } finally {
                sent.complete(null);
            }
        });
        sent.join();
    }

    private static String fieldValue(String line) {
        String value = line.substring(line.indexOf(':') + 1);
        return value.startsWith(" ") ? value.substring(1) : value;
    }

    private static void close(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // The upstream is already disconnected.
        }
    }
}
