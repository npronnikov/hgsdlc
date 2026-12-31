package ru.hgd.sdlc.adapters.rest.runtime;

import jakarta.servlet.http.HttpServletResponse;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;

public final class ArtifactDownloadResponse {
    private ArtifactDownloadResponse() {}

    public static void write(UUID version, ArtifactDownload file, HttpServletResponse response) throws IOException {
        try (file) {
            String name = file.filename().replaceAll("[\\p{Cc}\\p{Cf}/\\\\:]", "_").strip();
            if (name.isBlank() || ".".equals(name) || "..".equals(name)) {
                name = "artifact-" + version;
            }
            var disposition = ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build();
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setContentLengthLong(file.size());
            if (file.stream().transferTo(response.getOutputStream()) != file.size()) {
                throw new EOFException("Incomplete artifact");
            }
        }
    }
}
