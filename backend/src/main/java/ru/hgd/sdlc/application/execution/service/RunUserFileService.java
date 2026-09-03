package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class RunUserFileService {

    public static final String USER_CTX_PREFIX = ".hgsdlc/user_ctx/";

    private static final Logger log = LoggerFactory.getLogger(RunUserFileService.class);
    private static final ObjectMapper MANIFEST_OBJECT_MAPPER = new ObjectMapper();

    private static final int MAX_FILES = 10;
    private static final int MAX_BASE64_CHARS = 7_000_000;
    private static final int MAX_DECODED_FILE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_DECODED_TOTAL_BYTES = 10 * 1024 * 1024;
    private static final int MAX_NAME_CHARS = 200;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("md", "txt", "docx", "xlsx");

    private static final int MAX_PROMPT_READ_BYTES = 32 * 1024;
    private static final int MAX_INLINE_CHARS = 8192;
    private static final int MAX_INLINE_TOTAL_BYTES = 16384;

    private final WorkspaceFs workspaceFs;
    private final WorkspacePort workspacePort;
    private final RunWorkspacePaths runWorkspacePaths;

    public RunUserFileService(
            WorkspaceFs workspaceFs,
            WorkspacePort workspacePort,
            RunWorkspacePaths runWorkspacePaths
    ) {
        this.workspaceFs = workspaceFs;
        this.workspacePort = workspacePort;
        this.runWorkspacePaths = runWorkspacePaths;
    }

    public List<StoredUserFile> storeUserFiles(Path runWorkspaceRoot, List<UserFilePayload> files) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        if (files.size() > MAX_FILES) {
            throw new ValidationException("too many user files (max 10)");
        }
        List<String> names = new ArrayList<>(files.size());
        List<byte[]> decodedFiles = new ArrayList<>(files.size());
        for (UserFilePayload file : files) {
            String name = file == null || file.name() == null
                    ? null
                    : Normalizer.normalize(file.name(), Normalizer.Form.NFC);
            names.add(name);
            String contentBase64 = file == null ? null : file.contentBase64();
            if (contentBase64 != null && contentBase64.length() > MAX_BASE64_CHARS) {
                throw new ValidationException("user file too large: " + name + " (max 5 MB)");
            }
            if (contentBase64 == null) {
                throw new ValidationException("invalid content_base64 for user file: " + name);
            }
            try {
                decodedFiles.add(Base64.getDecoder().decode(contentBase64));
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("invalid content_base64 for user file: " + name);
            }
        }
        long totalDecodedBytes = 0L;
        for (int index = 0; index < files.size(); index++) {
            byte[] decoded = decodedFiles.get(index);
            if (decoded.length > MAX_DECODED_FILE_BYTES) {
                throw new ValidationException("user file too large: " + names.get(index) + " (max 5 MB)");
            }
            totalDecodedBytes += decoded.length;
            if (totalDecodedBytes > MAX_DECODED_TOTAL_BYTES) {
                throw new ValidationException("user files exceed total size limit (max 10 MB)");
            }
        }
        for (int index = 0; index < files.size(); index++) {
            validateFileName(names.get(index));
        }
        List<String> storedNames = new ArrayList<>(files.size());
        for (int index = 0; index < files.size(); index++) {
            String name = names.get(index);
            String extension = extensionOf(name);
            if (!ALLOWED_EXTENSIONS.contains(extension)) {
                throw new ValidationException(
                        "unsupported user file type: " + name + " (allowed: md, txt, docx, xlsx)");
            }
            storedNames.add(storedNameOf(name, extension));
        }
        Set<String> seenStoredNames = new HashSet<>();
        for (int index = 0; index < files.size(); index++) {
            if (!seenStoredNames.add(storedNames.get(index).toLowerCase(Locale.ROOT))) {
                throw new ValidationException("duplicate user file name: " + names.get(index));
            }
        }
        List<byte[]> writePayloads = new ArrayList<>(files.size());
        for (int index = 0; index < files.size(); index++) {
            String name = names.get(index);
            byte[] decoded = decodedFiles.get(index);
            if ("md".equals(extensionOf(name)) || "txt".equals(extensionOf(name))) {
                writePayloads.add(normalizedTextBytes(decoded, name));
            } else {
                writePayloads.add(officeExtractBytes(decoded, name));
            }
        }
        List<StoredUserFile> stored = new ArrayList<>(files.size());
        Path userCtxDirectory = runWorkspaceRoot.resolve(".hgsdlc").resolve("user_ctx");
        for (int index = 0; index < files.size(); index++) {
            workspaceFs.writeFile(userCtxDirectory.resolve(storedNames.get(index)), writePayloads.get(index));
            stored.add(new StoredUserFile(
                    USER_CTX_PREFIX + storedNames.get(index),
                    names.get(index),
                    decodedFiles.get(index).length,
                    ChecksumUtil.sha256(decodedFiles.get(index))
            ));
        }
        return stored;
    }

    public List<UserFilePromptEntry> resolvePromptEntries(RunEntity run) {
        List<String> entries = parseUserFileEntries(run.getContextFileManifestJson());
        if (entries.isEmpty()) {
            return List.of();
        }
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run).toAbsolutePath().normalize();
        long maxReadBytes = MAX_PROMPT_READ_BYTES + 1L;
        List<UserFilePromptEntry> result = new ArrayList<>(entries.size());
        long inlineBytesUsed = 0L;
        boolean inlineBudgetExhausted = false;
        for (String entry : entries) {
            Path resolved = root.resolve(entry).normalize();
            if (!resolved.startsWith(root)) {
                continue;
            }
            String storedName = entry.substring(USER_CTX_PREFIX.length());
            WorkspacePort.SecureReadResult file;
            try {
                file = workspacePort.readFileSecurely(root, resolved, maxReadBytes);
            } catch (IOException ex) {
                log.warn("Failed to read user file for prompt: {}", entry, ex);
                result.add(new UserFilePromptEntry(displayUserName(storedName), entry, null, 0L, false));
                continue;
            }
            // readFileSecurely is all-or-nothing: an over-cap read returns empty content — degrade to a REF line
            if (file.size() > maxReadBytes) {
                result.add(new UserFilePromptEntry(displayUserName(storedName), entry, null, file.size(), false));
                continue;
            }
            String content = new String(file.content(), StandardCharsets.UTF_8);
            boolean truncated = content.length() > MAX_INLINE_CHARS;
            if (!inlineBudgetExhausted) {
                String shown = truncateInlineChars(content);
                long inlineBytes = shown.getBytes(StandardCharsets.UTF_8).length;
                if (inlineBytesUsed + inlineBytes > MAX_INLINE_TOTAL_BYTES) {
                    inlineBudgetExhausted = true;
                } else {
                    inlineBytesUsed += inlineBytes;
                    result.add(new UserFilePromptEntry(
                            displayUserName(storedName), entry, shown, file.size(), truncated));
                    continue;
                }
            }
            result.add(new UserFilePromptEntry(displayUserName(storedName), entry, null, file.size(), false));
        }
        return result;
    }

    public static List<String> parseUserFileEntries(String manifestJson) {
        return parseManifestEntries(manifestJson).stream()
                .filter(entry -> entry.startsWith(USER_CTX_PREFIX))
                .toList();
    }

    public static List<String> parseManifestEntries(String manifestJson) {
        if (manifestJson == null || manifestJson.isBlank()) {
            return List.of();
        }
        try {
            List<?> values = MANIFEST_OBJECT_MAPPER.readValue(manifestJson, List.class);
            List<String> result = new ArrayList<>();
            for (Object value : values) {
                if (value instanceof String stringValue && !stringValue.isBlank()) {
                    result.add(stringValue);
                }
            }
            return result;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static void validateFileName(String name) {
        if (name == null || name.isEmpty()
                || name.length() > MAX_NAME_CHARS
                || name.equals(".") || name.equals("..")
                || name.startsWith(".")) {
            throw new ValidationException("invalid user file name: " + name);
        }
        for (int index = 0; index < name.length(); index++) {
            char c = name.charAt(index);
            if (c == '/' || c == '\\' || c == ':' || Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT
                    || c == '\u061C' || c == '\u200E' || c == '\u200F') {
                throw new ValidationException("invalid user file name: " + name);
            }
        }
    }

    private static String extensionOf(String name) {
        int dotIndex = name.lastIndexOf('.');
        return dotIndex < 0 ? "" : name.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
    }

    private static String storedNameOf(String name, String extension) {
        return switch (extension) {
            case "md", "txt" -> name;
            case "docx" -> name.substring(0, name.length() - ".docx".length()) + ".docx.txt";
            case "xlsx" -> name.substring(0, name.length() - ".xlsx".length()) + ".xlsx.csv";
            default -> throw new ValidationException(
                    "unsupported user file type: " + name + " (allowed: md, txt, docx, xlsx)");
        };
    }

    private static byte[] normalizedTextBytes(byte[] decoded, String name) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(decoded))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new ValidationException("user file is not valid UTF-8 text: " + name);
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] officeExtractBytes(byte[] decoded, String name) {
        if (!OfficeTextExtractor.isOfficeDocument(decoded)) {
            throw new ValidationException("user file is not a valid office document: " + name);
        }
        String extension = extensionOf(name);
        try {
            String text = "docx".equals(extension)
                    ? OfficeTextExtractor.docxToText(decoded)
                    : OfficeTextExtractor.xlsxToTsv(decoded);
            return text.getBytes(StandardCharsets.UTF_8);
        } catch (ValidationException ex) {
            throw new ValidationException(ex.getMessage() + ": " + name);
        }
    }

    private static String truncateInlineChars(String text) {
        if (text.length() <= MAX_INLINE_CHARS) {
            return text;
        }
        int cut = MAX_INLINE_CHARS;
        if (Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return text.substring(0, cut);
    }

    private static String displayUserName(String storedName) {
        if (storedName.endsWith(".docx.txt")) {
            return storedName.substring(0, storedName.length() - ".txt".length());
        }
        if (storedName.endsWith(".xlsx.csv")) {
            return storedName.substring(0, storedName.length() - ".csv".length());
        }
        return storedName;
    }

    public record StoredUserFile(String entry, String name, long sizeBytes, String sha256) {}

    public record UserFilePromptEntry(String name, String path, String content, long sizeBytes, boolean truncated) {}
}
