package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.publication.CatalogGitClient;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.settings.CatalogRepairResult.RepairError;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

@Service
public class CatalogService implements CatalogRepairUseCase {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);
    private final SystemSettingStore settings;
    private final CatalogGitClient git;
    private final CatalogUpsertService catalogUpsertService;
    private final SkillPackageService skillPackageService;
    private final JdbcTemplate jdbcTemplate;
    private final CatalogOperations operations;
    private final CatalogScmProviderResolver scmProviders;
    private final TransactionTemplate transactions;
    private final CatalogExecutionSnapshots snapshots;

    public CatalogService(SystemSettingStore settings, CatalogGitClient git,
                          CatalogUpsertService catalogUpsertService, SkillPackageService skillPackageService,
                          JdbcTemplate jdbcTemplate, CatalogOperations operations, CatalogScmProviderResolver scmProviders,
                          PlatformTransactionManager transactions, CatalogExecutionSnapshots snapshots) {
        this.settings = settings;
        this.git = git;
        this.catalogUpsertService = catalogUpsertService;
        this.skillPackageService = skillPackageService;
        this.jdbcTemplate = jdbcTemplate;
        this.operations = operations;
        this.scmProviders = scmProviders;
        this.transactions = new TransactionTemplate(transactions);
        this.snapshots = snapshots;
    }

    @Override
    public CatalogRepairResult repairCatalog(RepairCatalogCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        Instant startedAt = Instant.now();
        String requestedBy = command.actorId() == null || command.actorId().isBlank() ? "system" : command.actorId();
        CatalogRepairMode mode = CatalogRepairMode.from(command.mode());
        var acquired = operations.tryAcquire(mode == CatalogRepairMode.FULL_REPAIR ? Kind.FULL_REPAIR : Kind.PULL_REMOTE);
        if (acquired.isEmpty()) {
            return CatalogRepairResult.running("The catalog is already in use", startedAt, requestedBy, mode);
        }
        var errors = new ArrayList<RepairError>();
        try (var lease = acquired.get()) {
            CatalogTarget target = transactions.execute(status -> {
                settings.lockExecutionRevision();
                operations.lockCurrent();
                return readTarget();
            });
            try (var checkout = git.checkout(target.repoUrl(), target.branch(), target.username(), target.token())) {
                List<Path> paths = scanMetadataFiles(checkout.path());
                paths.sort(Comparator.naturalOrder());
                Map<String, ParsedMetadata> parsed = new LinkedHashMap<>();
                Set<CatalogVersionKey> seen = new HashSet<>();
                for (Path path : paths) {
                    lease.check();
                    String relative = relativizeOrAbsolute(checkout.path(), path);
                    try {
                        ParsedMetadata metadata = parseMetadata(checkout.path(), path, target.verifyChecksum());
                        catalogUpsertService.validate(metadata, requestedBy);
                        if (!seen.add(new CatalogVersionKey(metadata.entityType(), metadata.id(), metadata.version()))) {
                            throw new ValidationException("Duplicate catalog version: " + metadata.canonicalName());
                        }
                        parsed.put(relative, metadata);
                    } catch (RuntimeException ex) {
                        errors.add(new RepairError(relative, ex.getMessage()));
                    }
                }
                int inserted = 0;
                int skipped = 0;
                int resetCount = 0;
                if (mode == CatalogRepairMode.FULL_REPAIR) {
                    if (!errors.isEmpty()) {
                        return CatalogRepairResult.failed("Catalog validation failed", startedAt, Instant.now(), requestedBy, errors, mode);
                    }
                    Reset reset = transactions.execute(status -> {
                        requireTarget(target);
                        snapshots.backfillMissing();
                        Reset removed = resetPublications(parsed.values());
                        purgeCatalogIndex();
                        for (ParsedMetadata metadata : parsed.values()) {
                            insertVersion(metadata, requestedBy);
                        }
                        return removed;
                    });
                    inserted = parsed.size();
                    resetCount = reset.requests();
                    log.info("Catalog full repair by {} reset {} publication request(s), known PR receipts {}",
                            requestedBy, resetCount, reset.prReceipts());
                } else {
                    for (var entry : parsed.entrySet()) {
                        lease.check();
                        try {
                            UpsertOutcome outcome = transactions.execute(status -> {
                                requireTarget(target);
                                return insertVersion(entry.getValue(), requestedBy);
                            });
                            inserted += outcome.inserted();
                            skipped += outcome.skipped();
                        } catch (ConflictException ex) {
                            throw ex;
                        } catch (RuntimeException ex) {
                            errors.add(new RepairError(entry.getKey(), ex.getMessage()));
                        }
                    }
                }
                String status = errors.isEmpty() ? "completed" : "completed_with_errors";
                String message = "Repair finished. scanned=" + paths.size() + ", inserted=" + inserted
                        + ", updated=0, skipped=" + skipped + ", errors=" + errors.size()
                        + (mode == CatalogRepairMode.FULL_REPAIR ? ", reset_publications=" + resetCount : "");
                return new CatalogRepairResult(status, message, startedAt, Instant.now(), mode.apiValue(), requestedBy,
                        scanned(parsed.values(), "skill"), scanned(parsed.values(), "subagent"), scanned(parsed.values(), "flow"),
                        inserted, 0, skipped, List.copyOf(errors));
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return CatalogRepairResult.failed("Catalog repair interrupted", startedAt, Instant.now(), requestedBy, errors, mode);
        } catch (Exception ex) {
            return CatalogRepairResult.failed("Catalog repair failed: " + ex.getMessage(), startedAt, Instant.now(), requestedBy, errors, mode);
        }
    }

    private CatalogTarget readTarget() {
        String url = settings.getCatalogRepoUrl().trim();
        String branch = settings.getCatalogDefaultBranch().trim();
        if (url.isBlank() || branch.isBlank()) {
            throw new ValidationException("Catalog repository URL and branch are required before repair");
        }
        ScmProviderConfig provider = settings.findSetting(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY)
                .map(setting -> setting.getSettingValue())
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim).map(UUID::fromString).map(scmProviders::resolveRequired).orElse(null);
        return new CatalogTarget(url, branch, settings.isCatalogVerifyChecksum(), provider == null ? null : provider.getId(),
                provider == null ? null : provider.getScmProvider(), provider == null ? null : provider.getApiBaseUrl(),
                provider == null ? null : provider.getUsername(), provider == null ? null : provider.getApiToken());
    }

    private void requireTarget(CatalogTarget expected) {
        settings.lockExecutionRevision();
        operations.lockCurrent();
        if (!expected.equals(readTarget())) {
            throw new ConflictException("Catalog settings changed during repair");
        }
    }

    private record CatalogTarget(String repoUrl, String branch, boolean verifyChecksum, UUID providerId,
                                 String providerType, String providerUrl, String username, String token) {}

    private UpsertOutcome insertVersion(ParsedMetadata metadata, String actor) {
        Integer pending = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM publication_requests WHERE entity_type = ? AND entity_id = ? AND version = ?
                AND status IN ('PENDING_APPROVAL', 'APPROVED', 'PUBLISHING', 'FAILED')
                """, Integer.class, metadata.entityType().toUpperCase(Locale.ROOT), metadata.id(), metadata.version());
        if (pending != null && pending > 0) {
            throw new ValidationException("Catalog version has an unfinished local publication: " + metadata.canonicalName());
        }
        return switch (metadata.entityType()) {
            case "skill" -> catalogUpsertService.upsertSkill(metadata, actor);
            case "subagent" -> catalogUpsertService.upsertSubagent(metadata, actor);
            case "flow" -> catalogUpsertService.upsertFlow(metadata, actor);
            default -> throw new ValidationException("Unsupported entity_type: " + metadata.entityType());
        };
    }

    private int scanned(Collection<ParsedMetadata> entries, String type) {
        return (int) entries.stream().filter(entry -> type.equals(entry.entityType())).count();
    }

    // ---- Scan & parse ----

    private List<Path> scanMetadataFiles(Path mirrorRoot) {
        List<Path> result = new ArrayList<>();
        for (String entityType : List.of("skills", "subagents", "flows")) {
            Path root = mirrorRoot.resolve(entityType);
            if (Files.isSymbolicLink(root)) {
                throw new ValidationException("Symbolic link in catalog: " + entityType);
            }
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (var stream = Files.walk(root)) {
                for (Path path : stream.toList()) {
                    if (Files.isSymbolicLink(path)) {
                        throw new ValidationException("Symbolic link in catalog: " + mirrorRoot.relativize(path));
                    }
                    if (path.getFileName().toString().equals("metadata.yaml")) {
                        Path relative = root.relativize(path);
                        if (relative.getNameCount() == 3) {
                            result.add(path);
                        } else if (relative.getNameCount() < 3 || !"skills".equals(entityType)
                                || !Files.isRegularFile(root.resolve(relative.subpath(0, 2)).resolve("metadata.yaml"))) {
                            throw new ValidationException("Invalid catalog metadata path: " + mirrorRoot.relativize(path));
                        }
                    }
                }
            } catch (IOException ex) {
                throw new ValidationException("Failed to scan " + entityType + ": " + ex.getMessage());
            }
        }
        return result;
    }

    private ParsedMetadata parseMetadata(Path mirrorRoot, Path metadataPath, boolean verifyChecksum) {
        Map<String, Object> metadata = parseYamlMap(readText(metadataPath), "metadata.yaml is not valid: " + metadataPath);
        Path versionDir = metadataPath.getParent();
        if (versionDir == null || versionDir.getParent() == null || versionDir.getParent().getParent() == null) {
            throw new ValidationException("Invalid catalog path: " + metadataPath);
        }
        String folderEntity = versionDir.getParent().getParent().getFileName().toString();
        String entityType = stringValue(metadata.get("entity_type"));
        if (entityType == null || entityType.isBlank()) {
            throw new ValidationException("metadata field is required: entity_type");
        }
        String id = requireString(metadata, "id");
        String version = requireString(metadata, "version");
        String canonicalName = requireString(metadata, "canonical_name");
        if (!versionDir.getParent().getFileName().toString().equals(id) || !versionDir.getFileName().toString().equals(version)) {
            throw new ValidationException("Catalog version metadata does not match its directory");
        }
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
            Path contentPath = versionDir.resolve(contentFileName).normalize();
            if (!contentPath.startsWith(versionDir) || Path.of(contentFileName).isAbsolute()) {
                throw new ValidationException("Definition file is outside the catalog version directory");
            }
            if (!Files.isRegularFile(contentPath, LinkOption.NOFOLLOW_LINKS)) {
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
        Set<String> paths = new HashSet<>();
        try (var stream = Files.walk(versionDir)) {
            List<Path> filePaths = stream
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> !path.equals(versionDir.resolve("metadata.yaml")))
                    .sorted()
                    .toList();
            for (Path filePath : filePaths) {
                String path = skillPackageService.normalizePath(versionDir.relativize(filePath).toString().replace('\\', '/'));
                if (!paths.add(path)) {
                    throw new ValidationException("duplicate skill package path: " + path);
                }
                var role = skillPackageService.inferRole(path);
                boolean executable = Files.isExecutable(filePath);
                String mediaType = skillPackageService.inferMediaType(path);
                String content = skillPackageService.normalizeText(readText(filePath));
                long sizeBytes = content.getBytes(StandardCharsets.UTF_8).length;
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

    private record CatalogVersionKey(String entityType, String entityId, String version) {}
    private record PublicationRow(UUID id, CatalogVersionKey key, String status) {}
    private record Reset(int requests, List<String> prReceipts) {}

    private Reset resetPublications(Collection<ParsedMetadata> incoming) {
        Map<CatalogVersionKey, ParsedMetadata> versions = new HashMap<>();
        for (ParsedMetadata metadata : incoming) {
            versions.put(new CatalogVersionKey(metadata.entityType().toUpperCase(Locale.ROOT), metadata.id(), metadata.version()), metadata);
        }
        Set<CatalogVersionKey> retained = new HashSet<>();
        jdbcTemplate.query("""
                SELECT 'SKILL' AS entity_type, skill_id AS entity_id, version, checksum, id FROM skills WHERE status = 'PUBLISHED'
                UNION ALL SELECT 'SUBAGENT', subagent_id, version, checksum, id FROM subagents WHERE status = 'PUBLISHED'
                UNION ALL SELECT 'FLOW', flow_id, version, checksum, id FROM flows WHERE status = 'PUBLISHED'
                """, rs -> {
            var key = new CatalogVersionKey(rs.getString(1), rs.getString(2), rs.getString(3));
            ParsedMetadata metadata = versions.get(key);
            if (metadata != null && metadata.checksum().equals(normalizeChecksum(rs.getString(4)))) {
                if (!"SKILL".equals(key.entityType()) || sameSkillFileModes(rs.getObject(5, UUID.class), metadata)) {
                    retained.add(key);
                }
            }
        });
        List<PublicationRow> requests = jdbcTemplate.query("""
                SELECT id, entity_type, entity_id, version, status FROM publication_requests
                """, (rs, row) -> new PublicationRow(rs.getObject(1, UUID.class),
                new CatalogVersionKey(rs.getString(2), rs.getString(3), rs.getString(4)), rs.getString(5)));
        List<String> receipts = new ArrayList<>();
        int removed = 0;
        for (PublicationRow request : requests) {
            if (!"PUBLISHED".equals(request.status()) || !retained.contains(request.key())) {
                receipts.addAll(jdbcTemplate.query("""
                        SELECT id, pr_number, pr_url FROM publication_jobs WHERE request_id = ?
                        AND (pr_number IS NOT NULL OR pr_url IS NOT NULL)
                        """, (rs, row) -> receipt(rs.getString(1), rs.getObject(2), rs.getString(3)), request.id()));
                removed += jdbcTemplate.update("DELETE FROM publication_requests WHERE id = ?", request.id());
            }
        }
        List<PublicationRow> direct = jdbcTemplate.query("""
                SELECT id, entity_type, entity_id, version, status FROM publication_jobs WHERE request_id IS NULL
                """, (rs, row) -> new PublicationRow(rs.getObject(1, UUID.class),
                new CatalogVersionKey(rs.getString(2), rs.getString(3), rs.getString(4)), rs.getString(5)));
        for (PublicationRow job : direct) {
            if (!"COMPLETED".equals(job.status()) || !retained.contains(job.key())) {
                jdbcTemplate.update("DELETE FROM publication_jobs WHERE id = ?", job.id());
            }
        }
        return new Reset(removed, List.copyOf(receipts));
    }

    private String receipt(String jobId, Object number, String url) {
        String receipt = jobId + (number == null ? "" : "#" + number);
        if (url == null || url.isBlank()) {
            return receipt;
        }
        try {
            URI uri = URI.create(url);
            if (uri.getHost() != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                return receipt + " " + new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null);
            }
        } catch (IllegalArgumentException | URISyntaxException ignored) {
            // Never disclose stored repository credentials or malformed receipt URLs in logs.
        }
        return receipt;
    }

    private boolean sameSkillFileModes(UUID versionId, ParsedMetadata metadata) {
        Map<String, Boolean> modes = new HashMap<>();
        jdbcTemplate.query("SELECT path, is_executable FROM skill_files WHERE skill_version_id = ?",
                rs -> { modes.put(rs.getString(1), rs.getBoolean(2)); }, versionId);
        return modes.size() == metadata.skillPackageFiles().size() && metadata.skillPackageFiles().stream()
                .allMatch(file -> Objects.equals(modes.get(file.path()), file.executable()));
    }

    private void purgeCatalogIndex() {
        boolean h2 = Boolean.TRUE.equals(jdbcTemplate.execute((ConnectionCallback<Boolean>) connection ->
                "H2".equals(connection.getMetaData().getDatabaseProductName())));
        if (h2) {
            jdbcTemplate.execute("DELETE FROM skill_files");
            jdbcTemplate.execute("DELETE FROM flows");
            jdbcTemplate.execute("DELETE FROM subagents");
            jdbcTemplate.execute("DELETE FROM skills");
        } else {
            jdbcTemplate.execute("TRUNCATE TABLE skill_files, flows, subagents, skills");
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
            throw new ValidationException(errorMessage + ": " + ex.getMessage());
        }
    }

    private String readText(Path path) {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new ValidationException("Invalid catalog file: " + path.getFileName());
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file: " + path + " (" + ex.getMessage() + ")");
        }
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
            return path.toAbsolutePath().normalize().toString();
        }
    }
}
