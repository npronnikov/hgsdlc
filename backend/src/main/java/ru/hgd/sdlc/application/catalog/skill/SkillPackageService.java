package ru.hgd.sdlc.application.catalog.skill;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileRole;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class SkillPackageService {
    private static final long DEFAULT_MAX_FILE_BYTES = 300L * 1024L;
    private static final String SKILL_ENTRYPOINT = "SKILL.md";

    private static ValidationException structured(String legacyMessage, ValidationViolation... violations) {
        return new ValidationException(legacyMessage, List.of(legacyMessage), List.of(violations), false);
    }

    public PreparedPackage prepareForSave(List<SkillFilePayload> requestFiles) {
        if (requestFiles == null || requestFiles.isEmpty()) {
            throw new ValidationException("files are required");
        }

        List<PreparedSkillFile> files = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        int skillMdCount = 0;

        for (int index = 0; index < requestFiles.size(); index++) {
            SkillFilePayload requestFile = requestFiles.get(index);
            String itemPath = StorageConstraints.pointer("files", String.valueOf(index));
            if (requestFile == null) {
                // V12: null внутри обязательного списка — 400 с индексом элемента, не NPE.
                throw structured("file item is required", ValidationViolation.body(
                        ViolationCodes.REQUIRED, itemPath, "files[" + index + "] is required"));
            }
            if (requestFile.path() != null
                    && requestFile.path().trim().length() > CatalogStorageRules.SKILL_FILE_PATH_MAX) {
                throw structured("file path must be at most " + CatalogStorageRules.SKILL_FILE_PATH_MAX + " characters",
                        ValidationViolation.body(ViolationCodes.MAX_LENGTH, itemPath + "/path",
                                "file path must be at most " + CatalogStorageRules.SKILL_FILE_PATH_MAX
                                        + " " + StorageConstraints.UNIT_CHARACTERS,
                                Map.of("max", CatalogStorageRules.SKILL_FILE_PATH_MAX,
                                        "unit", StorageConstraints.UNIT_CHARACTERS)));
            }
            String path = normalizePath(requestFile.path());
            if ("metadata.yaml".equals(path)) {
                throw new ValidationException("metadata.yaml in the package root is reserved for catalog metadata");
            }
            if (!paths.add(path)) {
                throw new ValidationException("duplicate file path: " + path);
            }
            SkillFileRole role = inferRole(path);
            if (SKILL_ENTRYPOINT.equals(path)) {
                skillMdCount += 1;
            }

            boolean executable = Boolean.TRUE.equals(requestFile.executable());

            String textContent = normalizeText(requestFile.textContent());
            long sizeBytes = textContent.getBytes(StandardCharsets.UTF_8).length;
            if (sizeBytes > DEFAULT_MAX_FILE_BYTES) {
                throw new ValidationException("file too large: " + path);
            }
            files.add(new PreparedSkillFile(
                    path,
                    role,
                    inferMediaType(path),
                    executable,
                    textContent,
                    sizeBytes
            ));
        }

        if (skillMdCount != 1) {
            throw new ValidationException("package must contain exactly one SKILL.md in root");
        }
        String packageChecksum = computePackageChecksum(files);
        return new PreparedPackage(files, packageChecksum);
    }

    public String computePackageChecksum(List<PreparedSkillFile> files) {
        List<PreparedSkillFile> sorted = files.stream()
                .sorted(Comparator.comparing(PreparedSkillFile::path))
                .toList();
        StringBuilder canonical = new StringBuilder();
        for (PreparedSkillFile file : sorted) {
            String fileChecksum = ChecksumUtil.sha256(normalizeText(file.textContent()));
            canonical.append(file.path())
                    .append('\0')
                    .append(fileChecksum)
                    .append('\n');
        }
        return ChecksumUtil.sha256(canonical.toString());
    }

    public String normalizeText(String value) {
        String safe = value == null ? "" : value;
        return safe.replace("\r\n", "\n").replace('\r', '\n');
    }

    public String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new ValidationException("file path is required");
        }
        if (rawPath.indexOf('\0') >= 0) {
            throw new ValidationException("file path contains null byte");
        }
        String path = rawPath.trim();
        if (path.startsWith("/")) {
            throw new ValidationException("absolute paths are forbidden: " + path);
        }
        if (path.contains("\\")) {
            throw new ValidationException("backslashes are forbidden in path: " + path);
        }

        String[] parts = path.split("/");
        List<String> normalizedParts = new ArrayList<>();
        for (String part : parts) {
            if (part == null || part.isBlank()) {
                throw new ValidationException("invalid path segment in: " + path);
            }
            if (".".equals(part) || "..".equals(part)) {
                throw new ValidationException("path traversal is forbidden: " + path);
            }
            if (part.startsWith(".git") || part.startsWith(".svn")) {
                throw new ValidationException("vcs paths are forbidden: " + path);
            }
            for (int i = 0; i < part.length(); i += 1) {
                if (Character.isISOControl(part.charAt(i))) {
                    throw new ValidationException("control characters are forbidden in path: " + path);
                }
            }
            normalizedParts.add(part);
        }
        return String.join("/", normalizedParts);
    }

    public SkillFileRole inferRole(String path) {
        if (SKILL_ENTRYPOINT.equals(path)) {
            return SkillFileRole.INSTRUCTION;
        }
        if (path.startsWith("scripts/")) {
            return SkillFileRole.SCRIPT;
        }
        if (path.startsWith("templates/")) {
            return SkillFileRole.TEMPLATE;
        }
        if (path.startsWith("assets/")) {
            return SkillFileRole.ASSET;
        }
        return SkillFileRole.ASSET;
    }

    public String inferMediaType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".md")) {
            return "text/markdown";
        }
        if (lower.endsWith(".yaml") || lower.endsWith(".yml")) {
            return "text/yaml";
        }
        if (lower.endsWith(".json")) {
            return "application/json";
        }
        if (lower.endsWith(".sh")) {
            return "text/x-shellscript";
        }
        if (lower.endsWith(".xml")) {
            return "application/xml";
        }
        if (lower.endsWith(".txt")) {
            return "text/plain";
        }
        return "text/plain";
    }

    public record PreparedSkillFile(
            String path,
            SkillFileRole role,
            String mediaType,
            boolean executable,
            String textContent,
            long sizeBytes
    ) {
    }

    public record PreparedPackage(List<PreparedSkillFile> files, String packageChecksum) {
    }
}
