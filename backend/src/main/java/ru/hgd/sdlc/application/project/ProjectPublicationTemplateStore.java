package ru.hgd.sdlc.application.project;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.UUID;

@Service
public class ProjectPublicationTemplateStore {
    private static final String SETTINGS_DIR = ".hgsdlc/project-settings";
    private static final String TEMPLATE_DIR = "publication-templates";
    private static final String COMMIT_FILE = "publish-commit-message.md";
    private static final String PR_TITLE_FILE = "publish-pr-title.md";
    private static final String PR_BODY_FILE = "publish-pr-body.md";
    private static final String HUMAN_APPROVAL_COMMIT_FILE = "human-approval-commit-message.md";

    private final SettingsService settingsService;
    private final Path fixedRoot;

    @Autowired
    public ProjectPublicationTemplateStore(SettingsService settingsService) {
        this.settingsService = settingsService;
        this.fixedRoot = null;
    }

    ProjectPublicationTemplateStore(Path root) {
        this.settingsService = null;
        this.fixedRoot = root;
    }

    public Optional<String> readCommitTemplate(UUID projectId) {
        return read(projectId, COMMIT_FILE);
    }

    public Optional<String> readPrTitleTemplate(UUID projectId) {
        return read(projectId, PR_TITLE_FILE);
    }

    public Optional<String> readPrBodyTemplate(UUID projectId) {
        return read(projectId, PR_BODY_FILE);
    }

    public Optional<String> readHumanApprovalCommitTemplate(UUID projectId) {
        return read(projectId, HUMAN_APPROVAL_COMMIT_FILE);
    }

    public void writeTemplates(
            UUID projectId,
            String commitTemplate,
            String prTitleTemplate,
            String prBodyTemplate,
            String humanApprovalCommitTemplate
    ) {
        Path dir = templateDir(projectId);
        try {
            Files.createDirectories(dir);
            write(dir.resolve(COMMIT_FILE), commitTemplate);
            write(dir.resolve(PR_TITLE_FILE), prTitleTemplate);
            write(dir.resolve(PR_BODY_FILE), prBodyTemplate);
            write(dir.resolve(HUMAN_APPROVAL_COMMIT_FILE), humanApprovalCommitTemplate);
        } catch (IOException ex) {
            throw new ValidationException("Failed to write project publication templates: " + ex.getMessage());
        }
    }

    private Optional<String> read(UUID projectId, String fileName) {
        Path file = templateDir(projectId).resolve(fileName);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new ValidationException("Failed to read project publication template: " + ex.getMessage());
        }
    }

    private void write(Path file, String value) throws IOException {
        Files.writeString(
                file,
                value,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );
    }

    private Path templateDir(UUID projectId) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        return root().resolve(projectId.toString()).resolve(TEMPLATE_DIR).normalize();
    }

    private Path root() {
        if (fixedRoot != null) {
            return fixedRoot.toAbsolutePath().normalize();
        }
        String workspaceRoot = settingsService == null ? null : settingsService.getWorkspaceRoot();
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            throw new ValidationException("workspace_root is required");
        }
        return Path.of(workspaceRoot).resolve(SETTINGS_DIR).toAbsolutePath().normalize();
    }
}
