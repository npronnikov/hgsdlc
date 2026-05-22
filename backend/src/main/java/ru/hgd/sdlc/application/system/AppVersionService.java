package ru.hgd.sdlc.application.system;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

@Service
public class AppVersionService {
    private static final String VERSION_PATTERN = "\\d+\\.\\d+\\.\\d+";
    private static final String UNKNOWN_COMMIT = "unknown";

    private final String version;
    private final boolean nightly;
    private final Resource releaseNotesResource;
    private final Resource buildInfoResource;

    public AppVersionService(
            @Value("${app.version}") String version,
            @Value("${app.nightly:false}") boolean nightly,
            @Value("classpath:release-notes/app-release-notes.md") Resource releaseNotesResource,
            @Value("classpath:build-info/application-build.properties") Resource buildInfoResource
    ) {
        if (version == null || !version.matches(VERSION_PATTERN)) {
            throw new IllegalStateException("app.version must use x.y.z format");
        }
        this.version = version;
        this.nightly = nightly;
        this.releaseNotesResource = releaseNotesResource;
        this.buildInfoResource = buildInfoResource;
    }

    public AppVersionResult getVersion() {
        String releaseNotes = readReleaseNotes();
        String commitSha = readBuildCommitSha();
        return new AppVersionResult(
                version,
                nightly,
                releaseNotes,
                commitSha,
                shortCommitSha(commitSha)
        );
    }

    private String readReleaseNotes() {
        try {
            return releaseNotesResource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read app release notes", ex);
        }
    }

    private String readBuildCommitSha() {
        if (!buildInfoResource.exists()) {
            return UNKNOWN_COMMIT;
        }

        Properties properties = new Properties();
        try (var inputStream = buildInfoResource.getInputStream()) {
            properties.load(inputStream);
        } catch (IOException ex) {
            return UNKNOWN_COMMIT;
        }
        String commitSha = properties.getProperty("build.commit", "").trim();
        return commitSha.isBlank() ? UNKNOWN_COMMIT : commitSha;
    }

    private String shortCommitSha(String commitSha) {
        if (commitSha == null || commitSha.isBlank()) {
            return UNKNOWN_COMMIT;
        }
        return commitSha.length() <= 7 ? commitSha : commitSha.substring(0, 7);
    }
}
