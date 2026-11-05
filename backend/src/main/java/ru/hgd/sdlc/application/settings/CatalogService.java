package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.shared.security.SecretRedactor;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.application.shared.validation.ViolationWire;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class CatalogService implements CatalogRepairUseCase {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final SettingsService settingsService;
    private final CatalogGitService catalogGitService;
    private final CatalogUpsertService catalogUpsertService;
    private final SkillPackageService skillPackageService;
    private final JdbcTemplate jdbcTemplate;
    private final ReentrantLock repairLock = new ReentrantLock();

    public CatalogService(
            SettingsService settingsService,
            CatalogGitService catalogGitService,
            CatalogUpsertService catalogUpsertService,
            SkillPackageService skillPackageService,
            JdbcTemplate jdbcTemplate
    ) {
        this.settingsService = settingsService;
        this.catalogGitService = catalogGitService;
        this.catalogUpsertService = catalogUpsertService;
        this.skillPackageService = skillPackageService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public RepairResult repairCatalog(RepairCatalogCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        return repairCatalog(command.actorId(), command.mode());
    }

    public RepairResult repairCatalog(String actorId, String modeRaw) {
        Instant startedAt = Instant.now();
        String requestedBy = actorId == null || actorId.isBlank() ? "system" : actorId;
        RepairMode mode = RepairMode.from(modeRaw);
        if (!repairLock.tryLock()) {
            return RepairResult.running("Repair is already running", startedAt, requestedBy, mode);
        }
        try {
            return doRepair(startedAt, requestedBy, mode);
        } finally {
            repairLock.unlock();
        }
    }

    private RepairResult doRepair(Instant startedAt, String requestedBy, RepairMode mode) {
        List<RepairError> errors = new ArrayList<>();

        String repoUrl = settingsService.getCatalogRepoUrl().trim();
        String branch = settingsService.getCatalogDefaultBranch();
        if (repoUrl.isBlank()) {
            throw new ValidationException("catalog_repo_url is required before repair");
        }

        Path mirrorRoot;
        try {
            boolean forceReclone = mode == RepairMode.FULL_REPAIR;
            mirrorRoot = catalogGitService.syncAndGetMirrorPath(
                    repoUrl,
                    branch,
                    settingsService.getWorkspaceRoot(),
                    forceReclone
            );
        } catch (Exception ex) {
            log.error("catalog_repair_sync_failed", ex);
            return RepairResult.failed(
                    "Catalog sync failed",
                    startedAt, Instant.now(), requestedBy, errors, mode
            );
        }

        if (mode == RepairMode.FULL_REPAIR) {
            try {
                purgePublicationPipelineIndex();
                purgeCatalogIndex();
            } catch (Exception ex) {
                log.error("catalog_repair_cleanup_failed", ex);
                return RepairResult.failed(
                        "Catalog cleanup failed",
                        startedAt, Instant.now(), requestedBy, errors, mode
                );
            }
        }

        int scannedSkills = 0;
        int scannedSubagents = 0;
        int scannedFlows = 0;
        int inserted = 0;
        int updated = 0;
        int skipped = 0;
        boolean verifyChecksum = settingsService.isCatalogVerifyChecksum();

        List<Path> metadataPaths = scanMetadataFiles(mirrorRoot);
        metadataPaths.sort(Comparator.naturalOrder());
        for (Path metadataPath : metadataPaths) {
            try {
                ParsedMetadata metadata = parseMetadata(mirrorRoot, metadataPath, verifyChecksum);
                switch (metadata.entityType()) {
                    case "skill" -> {
                        scannedSkills++;
                        UpsertOutcome outcome = catalogUpsertService.upsertSkill(metadata, requestedBy);
                        inserted += outcome.inserted();
                        updated += outcome.updated();
                        skipped += outcome.skipped();
                    }
                    case "subagent" -> {
                        scannedSubagents++;
                        UpsertOutcome outcome = catalogUpsertService.upsertSubagent(metadata, requestedBy);
                        inserted += outcome.inserted();
                        updated += outcome.updated();
                        skipped += outcome.skipped();
                    }
                    case "flow" -> {
                        scannedFlows++;
                        UpsertOutcome outcome = catalogUpsertService.upsertFlow(metadata, requestedBy);
                        inserted += outcome.inserted();
                        updated += outcome.updated();
                        skipped += outcome.skipped();
                    }
                    default -> errors.add(new RepairError(
                            relativizeOrAbsolute(mirrorRoot, metadataPath),
                            "Unsupported entity_type: " + metadata.entityType(),
                            ViolationCodes.INVALID_VALUE,
                            List.of()
                    ));
                }
            } catch (Exception ex) {
                errors.add(toSafeRepairError(relativizeOrAbsolute(mirrorRoot, metadataPath), ex));
            }
        }

        Instant finishedAt = Instant.now();
        String status = errors.isEmpty() ? "completed" : "completed_with_errors";
        String message = "Repair finished. scanned=" + metadataPaths.size()
                + ", inserted=" + inserted + ", updated=" + updated
                + ", skipped=" + skipped + ", errors=" + errors.size();
        return new RepairResult(status, message, startedAt, finishedAt, mode.apiValue(), requestedBy,
                scannedSkills, scannedSubagents, scannedFlows, inserted, updated, skipped, errors);
    }

    // ---- Scan & parse ----

    private List<Path> scanMetadataFiles(Path mirrorRoot) {
        List<Path> result = new ArrayList<>();
        for (String entityType : List.of("skills", "subagents", "flows")) {
            Path root = mirrorRoot.resolve(entityType);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var stream = Files.walk(root)) {
                stream.filter(path -> path.getFileName().toString().equals("metadata.yaml")).forEach(result::add);
            } catch (IOException ex) {
                log.error("catalog_repair_scan_failed entity_type={}", entityType, ex);
                throw new ValidationException("Failed to scan catalog directory: " + entityType);
            }
        }
        return result;
    }

    private ParsedMetadata parseMetadata(Path mirrorRoot, Path metadataPath, boolean verifyChecksum) {
        Map<String, Object> metadata = parseYamlMap(readText(metadataPath), "metadata.yaml is not valid");
        Path versionDir = metadataPath.getParent();
        if (versionDir == null || versionDir.getParent() == null || versionDir.getParent().getParent() == null) {
            throw new ValidationException("Invalid catalog structure: metadata.yaml must be under <entity>/<id>/<version>/");
        }
        String folderEntity = versionDir.getParent().getParent().getFileName().toString();
        String entityType = stringValue(metadata.get("entity_type"));
        if (entityType == null || entityType.isBlank()) {
            throw new ValidationException("metadata field is required: entity_type");
        }
        String id = requireString(metadata, "id");
        String version = requireString(metadata, "version");
        String canonicalName = requireString(metadata, "canonical_name");
        if (!canonicalName.equals(id + "@" + version)) {
            throw new ValidationException("canonical_name mismatch: expected " + id + "@" + version + ", got " + canonicalName);
        }
        if (!entityTypeMatchesFolder(entityType, folderEntity)) {
            throw new ValidationException("entity_type does not match path: " + entityType + " vs " + folderEntity);
        }

        String normalizedEntityType = entityType.toLowerCase(Locale.ROOT);
        String content;
        String metadataChecksum;
        List<ParsedSkillPackageFile> packageFiles = List.of();
        if ("skill".equals(normalizedEntityType)) {
            packageFiles = parseSkillPackageFiles(versionDir);
            List<SkillPackageService.PreparedSkillFile> preparedFiles = packageFiles.stream()
                    .map(file -> new SkillPackageService.PreparedSkillFile(
                            file.path(), file.role(), file.mediaType(),
                            file.executable(), file.content(), file.sizeBytes()
                    ))
                    .toList();
            String actualChecksum = skillPackageService.computePackageChecksum(preparedFiles);
            if (verifyChecksum) {
                String metadataChecksumRaw = normalizeChecksum(stringValue(metadata.get("checksum")));
                if (metadataChecksumRaw == null) {
                    throw new ValidationException("metadata checksum is required");
                }
                String legacySkillMdChecksum = packageFiles.stream()
                        .filter(file -> "SKILL.md".equals(file.path()))
                        .findFirst()
                        .map(file -> ChecksumUtil.sha256(skillPackageService.normalizeText(file.content())))
                        .orElse(null);
                boolean packageChecksumMatches = metadataChecksumRaw.equals(actualChecksum);
                boolean legacyChecksumMatches = legacySkillMdChecksum != null && metadataChecksumRaw.equals(legacySkillMdChecksum);
                if (!packageChecksumMatches && !legacyChecksumMatches) {
                    throw new ValidationException("checksum mismatch for package " + canonicalName);
                }
            }
            metadataChecksum = actualChecksum;
            content = packageFiles.stream()
                    .filter(file -> "SKILL.md".equals(file.path()))
                    .findFirst()
                    .map(ParsedSkillPackageFile::content)
                    .orElseThrow(() -> new ValidationException("SKILL.md is required in skill package"));
        } else {
            String contentFileName = switch (normalizedEntityType) {
                case "subagent" -> subagentDefinitionFileName(metadata, id);
                case "flow" -> "FLOW.yaml";
                default -> throw new ValidationException("Unsupported entity_type: " + entityType);
            };
            Path contentPath = versionDir.resolve(contentFileName);
            if (!Files.exists(contentPath)) {
                throw new ValidationException("Missing content file: " + contentFileName);
            }
            content = readText(contentPath);
            String actualChecksum = ChecksumUtil.sha256(content);
            if (verifyChecksum) {
                metadataChecksum = normalizeChecksum(stringValue(metadata.get("checksum")));
                if (metadataChecksum == null) {
                    throw new ValidationException("metadata checksum is required");
                }
                if (!metadataChecksum.equals(actualChecksum)) {
                    throw new ValidationException("checksum mismatch for " + contentFileName);
                }
            } else {
                metadataChecksum = actualChecksum;
            }
        }

        String displayName = stringValue(metadata.get("display_name"));
        if (displayName == null || displayName.isBlank()) {
            displayName = stringValue(metadata.get("title"));
        }
        if (displayName == null || displayName.isBlank()) {
            displayName = id;
        }
        String sourcePath = stringValue(metadata.get("source_path"));
        if (sourcePath == null || sourcePath.isBlank()) {
            sourcePath = relativizeOrAbsolute(mirrorRoot, versionDir);
        }
        return new ParsedMetadata(
                entityType.toLowerCase(Locale.ROOT),
                id, version, canonicalName, displayName, sourcePath,
                content, metadataChecksum, packageFiles, metadata
        );
    }

    private List<ParsedSkillPackageFile> parseSkillPackageFiles(Path versionDir) {
        List<ParsedSkillPackageFile> out = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        try (var stream = Files.walk(versionDir)) {
            List<Path> filePaths = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> !"metadata.yaml".equals(path.getFileName().toString()))
                    .sorted()
                    .toList();
            for (Path filePath : filePaths) {
                String path = skillPackageService.normalizePath(versionDir.relativize(filePath).toString().replace('\\', '/'));
                if (paths.contains(path)) {
                    throw new ValidationException("duplicate skill package path: " + path);
                }
                paths.add(path);
                var role = skillPackageService.inferRole(path);
                boolean executable = Files.isExecutable(filePath);
                String mediaType = skillPackageService.inferMediaType(path);
                String content = readText(filePath);
                long sizeBytes;
                try {
                    sizeBytes = Files.size(filePath);
                } catch (IOException ex) {
                    throw new ValidationException("Failed to stat skill package file: " + path);
                }
                out.add(new ParsedSkillPackageFile(path, role, mediaType, executable, content, sizeBytes));
            }
        } catch (IOException ex) {
            throw new ValidationException("Failed to scan skill package files: " + ex.getMessage());
        }
        if (out.isEmpty()) {
            throw new ValidationException("skill package must contain files");
        }
        return out;
    }

    private boolean entityTypeMatchesFolder(String entityType, String folderEntity) {
        if (entityType == null || folderEntity == null) {
            return false;
        }
        String normalizedEntity = entityType.trim().toLowerCase(Locale.ROOT);
        String normalizedFolder = folderEntity.trim().toLowerCase(Locale.ROOT);
        return switch (normalizedEntity) {
            case "skill" -> normalizedFolder.equals("skills");
            case "subagent" -> normalizedFolder.equals("subagents");
            case "flow" -> normalizedFolder.equals("flows");
            default -> false;
        };
    }

    private String subagentDefinitionFileName(Map<String, Object> metadata, String id) {
        String explicit = stringValue(metadata.get("definition_file"));
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        String codingAgent = stringValue(metadata.get("coding_agent"));
        if (codingAgent != null && "codex".equals(codingAgent.trim().toLowerCase(Locale.ROOT))) {
            return id + ".toml";
        }
        return id + ".md";
    }

    // ---- DB cleanup ----

    private void purgePublicationPipelineIndex() {
        if (tryExecuteCleanup("TRUNCATE TABLE publication_approvals, publication_jobs, publication_requests CASCADE")) {
            return;
        }
        if (tryExecuteCleanup("TRUNCATE TABLE publication_approvals")
                && tryExecuteCleanup("TRUNCATE TABLE publication_jobs")
                && tryExecuteCleanup("TRUNCATE TABLE publication_requests CASCADE")) {
            return;
        }
        if (tryExecuteCleanup("DELETE FROM publication_approvals")
                && tryExecuteCleanup("DELETE FROM publication_jobs")
                && tryExecuteCleanup("DELETE FROM publication_requests")) {
            return;
        }
        throw new ValidationException("Failed to cleanup publication pipeline tables");
    }

    private void purgeCatalogIndex() {
        if (tryExecuteCleanup("TRUNCATE TABLE flows, subagents, skills CASCADE")) {
            return;
        }
        if (tryExecuteCleanup("TRUNCATE TABLE flows")
                && tryExecuteCleanup("TRUNCATE TABLE subagents")
                && tryExecuteCleanup("TRUNCATE TABLE skills")) {
            return;
        }
        jdbcTemplate.execute("DELETE FROM flows");
        jdbcTemplate.execute("DELETE FROM subagents");
        jdbcTemplate.execute("DELETE FROM skills");
    }

    private boolean tryExecuteCleanup(String sql) {
        try {
            jdbcTemplate.execute(sql);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ---- Helpers ----

    private String requireString(Map<String, Object> map, String key) {
        String value = stringValue(map.get(key));
        if (value == null || value.isBlank()) {
            throw new ValidationException("metadata field is required: " + key);
        }
        return value.trim();
    }

    private String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        return String.valueOf(value);
    }

    private Map<String, Object> parseYamlMap(String yaml, String errorMessage) {
        try {
            return YAML.readValue(yaml, MAP_TYPE);
        } catch (IOException ex) {
            // сырой текст snakeyaml (маркеры, фрагменты документа) — только в лог
            log.warn("catalog_repair_yaml_parse_failed: {}", ex.getMessage());
            throw new ValidationException(errorMessage);
        }
    }

    private String readText(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            // путь уже отдаётся отдельным полем ошибки (относительный), абсолютный путь не раскрываем
            log.warn("catalog_repair_read_failed path={} error={}", path, ex.getMessage());
            throw new ValidationException("File cannot be read as UTF-8 text");
        }
    }

    /**
     * Safe-проекция отказа элемента каталога (O02): публичный code + safe message
     * (+ violations для структурированных нарушений); технические причины — только
     * в серверный лог, абсолютные пути и сырые сообщения драйверов не раскрываются.
     */
    private RepairError toSafeRepairError(String path, Exception ex) {
        if (ex instanceof ValidationException validation) {
            List<ValidationViolation> violations = validation.getViolations();
            String code = violations != null && !violations.isEmpty()
                    ? violations.get(0).code()
                    : ViolationCodes.VALIDATION_FAILED;
            List<Map<String, Object>> wired = violations != null && !violations.isEmpty()
                    ? ViolationWire.wire(violations)
                    : List.of();
            String message = validation.getMessage() == null || validation.getMessage().isBlank()
                    ? "Validation failed"
                    : TextUtil.truncate(SecretRedactor.redact(validation.getMessage()), 512);
            return new RepairError(path, message, code, wired);
        }
        log.error("catalog_repair_item_failed path={}", path, ex);
        return new RepairError(path, "Internal error while processing this item", "internal_error", List.of());
    }

    private String normalizeChecksum(String rawChecksum) {
        if (rawChecksum == null || rawChecksum.isBlank()) {
            return null;
        }
        String value = rawChecksum.trim();
        if (value.startsWith("sha256:")) {
            value = value.substring("sha256:".length());
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private String relativizeOrAbsolute(Path root, Path path) {
        try {
            return root.relativize(path).toString().replace('\\', '/');
        } catch (Exception ex) {
            // абсолютный путь сервера не раскрываем — только имя файла
            return path.getFileName() == null ? "metadata.yaml" : path.getFileName().toString();
        }
    }

    // ---- Public types (previously nested in SettingsService) ----

    public record RepairResult(
            String status,
            String message,
            Instant startedAt,
            Instant finishedAt,
            String mode,
            String requestedBy,
            int scannedSkills,
            int scannedSubagents,
            int scannedFlows,
            int inserted,
            int updated,
            int skipped,
            List<RepairError> errors
    ) {
        public static RepairResult failed(
                String message,
                Instant startedAt,
                Instant finishedAt,
                String requestedBy,
                List<RepairError> errors,
                RepairMode mode
        ) {
            return new RepairResult(
                    "failed", message, startedAt, finishedAt, mode.apiValue(), requestedBy,
                    0, 0, 0, 0, 0, 0,
                    errors == null ? List.of() : List.copyOf(errors)
            );
        }

        public static RepairResult running(
                String message,
                Instant startedAt,
                String requestedBy,
                RepairMode mode
        ) {
            return new RepairResult(
                    "running", message, startedAt, startedAt, mode.apiValue(), requestedBy,
                    0, 0, 0, 0, 0, 0, List.of()
            );
        }
    }

    /**
     * Ошибка элемента каталога: путь относителен корню зеркала (без внутреннего
     * абсолютного пути), message — safe-проекция, code — стабильный rule code
     * (ViolationCodes или internal_error), violations — wire-форма (может быть пусто).
     */
    public record RepairError(
            String path,
            String message,
            String code,
            List<Map<String, Object>> violations
    ) {
    }

    public enum RepairMode {
        PULL_REMOTE("pull_remote"),
        FULL_REPAIR("full_repair");

        private final String apiValue;

        RepairMode(String apiValue) {
            this.apiValue = apiValue;
        }

        public String apiValue() {
            return apiValue;
        }

        public static RepairMode from(String raw) {
            if (raw == null || raw.isBlank()) {
                return PULL_REMOTE;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "pull_remote", "pull-remote", "pull", "upsert" -> PULL_REMOTE;
                case "full_repair", "full-repair", "from_scratch", "from-scratch", "scratch", "reset" -> FULL_REPAIR;
                default -> throw new ValidationException("repair mode must be pull_remote or full_repair");
            };
        }
    }
}
