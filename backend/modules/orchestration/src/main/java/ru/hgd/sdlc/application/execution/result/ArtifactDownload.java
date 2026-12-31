package ru.hgd.sdlc.application.execution.result;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

public record ArtifactDownload(String filename, long size, InputStream stream) implements AutoCloseable {
    public ArtifactDownload {
        Objects.requireNonNull(stream);
        Objects.requireNonNull(filename);
        if (size < 0) throw new IllegalArgumentException("negative length");
    }

    @Override
    public void close() throws IOException {
        stream.close();
    }

    public enum Reason {
        GATE_VERSION_CONFLICT,
        ARTIFACT_VERSION_MISMATCH,
        CONTENT_UNAVAILABLE
    }

    public static final class Failure extends RuntimeException {
        private final Reason reason;

        public Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }
}
