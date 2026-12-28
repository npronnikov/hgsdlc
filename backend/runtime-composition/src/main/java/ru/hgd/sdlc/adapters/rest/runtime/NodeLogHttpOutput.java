package ru.hgd.sdlc.adapters.rest.runtime;

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.OutputStream;

/** Defer stream headers until the first byte so pre-stream errors can still use the JSON handler. */
public final class NodeLogHttpOutput extends OutputStream {
    private final HttpServletResponse response;
    private OutputStream output;

    public NodeLogHttpOutput(HttpServletResponse response) {
        this.response = response;
    }

    private OutputStream body() throws IOException {
        if (output == null) {
            output = response.getOutputStream();
            response.setContentType("application/x-ndjson");
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Accel-Buffering", "no");
        }
        return output;
    }

    @Override
    public void write(int value) throws IOException {
        body().write(value);
    }

    @Override
    public void write(byte[] buffer, int offset, int length) throws IOException {
        body().write(buffer, offset, length);
    }

    @Override
    public void flush() throws IOException {
        if (output != null) {
            output.flush();
        }
    }
}
