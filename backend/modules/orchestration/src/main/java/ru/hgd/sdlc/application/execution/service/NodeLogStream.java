package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.port.out.LocalNodeLogReader.Window;

import java.io.IOException;
import java.io.OutputStream;

final class NodeLogStream {
    private static final ObjectMapper LOG_JSON = new ObjectMapper();

    private NodeLogStream() {}

    static void write(OutputStream output, Window window) throws IOException {
        long offset = window.start();
        while (offset < window.size()) {
            var block = window.reader().read(offset);
            if (block.offset() <= offset) {
                if (!window.running()) {
                    throw new IOException("Log read stopped before the end of the file");
                }
                break;
            }
            send(output, new LogFrame("data", block.content(), offset, block.offset(), window.running(), window.size(),
                    false, false, window.fileId(), window.hasStderr()));
            offset = block.offset();
        }
        send(output, new LogFrame("end", "", offset, offset, window.running(), window.size(),
                !window.running() && offset == window.size(), window.oversizedEvent(), window.fileId(), window.hasStderr()));
    }

    private static void send(OutputStream output, LogFrame frame) throws IOException {
        output.write(LOG_JSON.writeValueAsBytes(frame));
        output.write('\n');
        output.flush();
    }

    private record LogFrame(String type, String content, long from, long offset, boolean running, long size,
                            boolean complete, boolean oversizedEvent, String fileId, boolean hasStderr) {}
}
