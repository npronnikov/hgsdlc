package ru.hgd.sdlc.adapters.plugin.agent.profile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.Collection;

/** No key material is retained between gateway requests or launches. */
public final class AgentConnection {
    private final String agent;
    private final Path directory;
    private final String baseUrl;
    private final String apiKeyFile;
    private final String defaultModel;
    private final String caFile;

    AgentConnection(String agent, Path directory, String baseUrl, String apiKeyFile, String defaultModel, String caFile) {
        this.agent = agent;
        this.directory = directory;
        this.baseUrl = baseUrl;
        this.apiKeyFile = apiKeyFile;
        this.defaultModel = defaultModel;
        this.caFile = caFile;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String defaultModel() {
        return defaultModel;
    }

    public String apiKey() {
        try {
            var key = Files.readString(keyPath()).replaceFirst("\\r?\\n\\z", "");
            if (!key.isEmpty() && key.chars().allMatch(ch -> ch > 32 && ch < 127)) return key;
        } catch (IOException | SecurityException ignored) {
            // Keep the source path and file contents out of diagnostics.
        }
        throw new IllegalArgumentException("AGENT_AUTH_UNAVAILABLE: " + agent);
    }

    Path keyPath() {
        return resolve(apiKeyFile);
    }

    public Path caFile() {
        return caFile == null ? null : resolve(caFile);
    }

    Collection<? extends Certificate> certificates() {
        try {
            var pem = Files.readString(caFile()).strip();
            if (pem.startsWith("-----BEGIN CERTIFICATE-----") && pem.endsWith("-----END CERTIFICATE-----")) {
                var certificates = CertificateFactory.getInstance("X.509")
                        .generateCertificates(new ByteArrayInputStream(pem.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
                if (!certificates.isEmpty()) return certificates;
            }
        } catch (IOException | SecurityException | CertificateException ignored) {
            // Parser errors may include certificate contents.
        }
        throw new IllegalArgumentException("AGENT_PROFILE_INVALID: " + agent);
    }

    private Path resolve(String name) {
        try {
            // A projected Secret uses ..data links. Resolve each access, including after rotation.
            var path = directory.resolve(name).toRealPath();
            if (path.startsWith(directory) && Files.isRegularFile(path) && Files.isReadable(path)
                    && Files.size(path) > 0 && Files.size(path) <= 1024 * 1024) {
                return path;
            }
        } catch (IOException | SecurityException ignored) {
            // No parser or filesystem details in client responses.
        }
        throw new IllegalArgumentException("AGENT_AUTH_UNAVAILABLE: " + agent);
    }
}
