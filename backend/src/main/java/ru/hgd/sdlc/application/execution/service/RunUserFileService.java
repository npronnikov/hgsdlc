package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository.LaunchInput;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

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
    private static final Set<String> TEXT_EXTENSIONS = Set.of("md", "txt", "json", "xml", "xsd", "yaml", "yml", "csv");
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "md", "txt", "json", "xml", "xsd", "yaml", "yml", "csv", "docx", "doc", "xlsx", "xls");
    // csv не пользовательский формат загрузок — его сама платформа производит из xlsx/xls (per-sheet csv)
    private static final String ALLOWED_EXTENSIONS_TEXT =
            "md, txt, json, xml, xsd, yaml, yml, csv, docx, doc, xlsx, xls";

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
        return materializeUserFiles(runWorkspaceRoot, prepareUserFiles(files));
    }

    /** Validate and convert in memory so input errors are reported before the workspace is written. */
    public List<PreparedUserFile> prepareUserFiles(List<UserFilePayload> files) {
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
            if (contentBase64 == null || contentBase64.isEmpty()) {
                throw new ValidationException("invalid content_base64 for user file: " + name);
            }
            try {
                decodedFiles.add(Base64.getDecoder().decode(contentBase64));
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("invalid content_base64 for user file: " + name);
            }
        }
        return prepareDecodedFiles(names, decodedFiles);
    }

    public List<PreparedUserFile> prepareRunInputs(List<LaunchInput> inputs) {
        if (inputs.size() > MAX_FILES) {
            throw new ValidationException("too many user files (max 10)");
        }
        List<String> names = new ArrayList<>(inputs.size());
        List<byte[]> bytes = new ArrayList<>(inputs.size());
        for (var input : inputs) {
            if (input.ordinal() != bytes.size()) {
                throw new ValidationException("Run attachment numbering is incomplete");
            }
            names.add(input.name());
            bytes.add(input.content());
        }
        return prepareDecodedFiles(names, bytes);
    }

    private List<PreparedUserFile> prepareDecodedFiles(List<String> names, List<byte[]> decodedFiles) {
        long totalDecodedBytes = 0L;
        for (int index = 0; index < names.size(); index++) {
            byte[] decoded = decodedFiles.get(index);
            if (decoded.length > MAX_DECODED_FILE_BYTES) {
                throw new ValidationException("user file too large: " + names.get(index) + " (max 5 MB)");
            }
            totalDecodedBytes += decoded.length;
            if (totalDecodedBytes > MAX_DECODED_TOTAL_BYTES) {
                throw new ValidationException("user files exceed total size limit (max 10 MB)");
            }
        }
        for (int index = 0; index < names.size(); index++) {
            validateFileName(names.get(index));
        }
        for (int index = 0; index < names.size(); index++) {
            String name = names.get(index);
            if (!ALLOWED_EXTENSIONS.contains(extensionOf(name))) {
                throw new ValidationException(
                        "unsupported user file type: " + name + " (allowed: " + ALLOWED_EXTENSIONS_TEXT + ")");
            }
        }
        Set<String> claimedStoredNames = new HashSet<>();
        List<PreparedUserFile> prepared = new ArrayList<>(names.size());
        for (int index = 0; index < names.size(); index++) {
            String name = names.get(index);
            byte[] original = decodedFiles.get(index);
            prepared.add(new PreparedUserFile(name, original,
                    writeEntriesFor(name, extensionOf(name), original, claimedStoredNames)));
        }
        return List.copyOf(prepared);
    }

    public List<StoredUserFile> materializeUserFiles(Path runWorkspaceRoot, List<PreparedUserFile> files) {
        return materializeUserFiles(runWorkspaceRoot, files, workspaceFs::writeFile);
    }

    public List<StoredUserFile> materializeRunInputs(Path runWorkspaceRoot, List<PreparedUserFile> files) {
        return materializeUserFiles(runWorkspaceRoot, files, workspaceFs::writeAtomicFile);
    }

    private List<StoredUserFile> materializeUserFiles(Path runWorkspaceRoot, List<PreparedUserFile> files,
            BiConsumer<Path, byte[]> write) {
        if (files.isEmpty()) {
            return List.of();
        }
        List<StoredUserFile> stored = new ArrayList<>(files.size());
        Path userCtxDirectory = runWorkspaceRoot.resolve(".hgsdlc").resolve("user_ctx");
        for (var file : files) {
            List<String> manifestEntries = new ArrayList<>(file.entries.size());
            for (WriteEntry entry : file.entries) {
                write.accept(userCtxDirectory.resolve(entry.storedName()), entry.bytes());
                manifestEntries.add(USER_CTX_PREFIX + entry.storedName());
            }
            stored.add(new StoredUserFile(manifestEntries, file.name, file.originalBytes.length,
                    ChecksumUtil.sha256(file.originalBytes)));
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

    private static List<WriteEntry> writeEntriesFor(
            String name, String extension, byte[] decoded, Set<String> claimedStoredNames) {
        if (TEXT_EXTENSIONS.contains(extension)) {
            WriteEntry entry = new WriteEntry(name, normalizedTextBytes(decoded, name));
            claimStoredName(entry.storedName(), claimedStoredNames, name);
            return List.of(entry);
        }
        if ("docx".equals(extension) || "doc".equals(extension)) {
            String markdown = wordMarkdown(name, extension, decoded);
            String storedName = baseOf(name, extension) + "." + extension + ".md";
            claimStoredName(storedName, claimedStoredNames, name);
            return List.of(new WriteEntry(storedName, markdown.getBytes(StandardCharsets.UTF_8)));
        }
        return spreadsheetEntries(name, extension, decoded, claimedStoredNames);
    }

    private static String wordMarkdown(String name, String extension, byte[] decoded) {
        boolean zipContainer = "docx".equals(extension);
        if (zipContainer ? !OfficeTextExtractor.isZipDocument(decoded)
                : !OfficeTextExtractor.isOle2Document(decoded)) {
            throw new ValidationException("user file is not a valid office document: " + name);
        }
        try {
            return zipContainer
                    ? OfficeTextExtractor.docxToMarkdown(decoded)
                    : OfficeTextExtractor.docToMarkdown(decoded);
        } catch (ValidationException ex) {
            throw new ValidationException(ex.getMessage() + ": " + name);
        }
    }

    private static List<WriteEntry> spreadsheetEntries(
            String name, String extension, byte[] decoded, Set<String> claimedStoredNames) {
        boolean zipContainer = "xlsx".equals(extension);
        if (zipContainer ? !OfficeTextExtractor.isZipDocument(decoded)
                : !OfficeTextExtractor.isOle2Document(decoded)) {
            throw new ValidationException("user file is not a valid office document: " + name);
        }
        LinkedHashMap<String, String> sheets;
        try {
            sheets = zipContainer
                    ? OfficeTextExtractor.xlsxSheetsToCsvs(decoded)
                    : OfficeTextExtractor.xlsSheetsToCsvs(decoded);
        } catch (ValidationException ex) {
            throw new ValidationException(ex.getMessage() + ": " + name);
        }
        String base = baseOf(name, extension);
        // sanitized collisions inside one workbook get a ~N suffix; collisions across uploads are rejected
        Set<String> workbookClaims = new HashSet<>();
        List<WriteEntry> entries = new ArrayList<>(sheets.size());
        int ordinal = 0;
        for (Map.Entry<String, String> sheet : sheets.entrySet()) {
            ordinal++;
            String part = sheetNamePart(sheet.getKey(), base, ordinal);
            String candidate = part + "." + base + ".csv";
            int attempt = 1;
            while (true) {
                String key = candidate.toLowerCase(Locale.ROOT);
                if (!claimedStoredNames.contains(key)) {
                    claimedStoredNames.add(key);
                    workbookClaims.add(key);
                    break;
                }
                if (!workbookClaims.contains(key)) {
                    throw new ValidationException("duplicate user file name: " + name);
                }
                attempt++;
                candidate = part + "~" + attempt + "." + base + ".csv";
            }
            entries.add(new WriteEntry(candidate, sheet.getValue().getBytes(StandardCharsets.UTF_8)));
        }
        return entries;
    }

    private static void claimStoredName(String storedName, Set<String> claimedStoredNames, String name) {
        if (!claimedStoredNames.add(storedName.toLowerCase(Locale.ROOT))) {
            throw new ValidationException("duplicate user file name: " + name);
        }
    }

    // <sheet>.<workbook-base>.csv; the sheet part is sanitized to filename rules and length-capped
    // in UTF-16 chars to match MAX_NAME_CHARS, without splitting a surrogate pair
    private static String sheetNamePart(String sheetName, String base, int ordinal) {
        int budget = MAX_NAME_CHARS - base.length() - ".csv".length() - 1;
        if (budget < 1) {
            throw new ValidationException("user file name too long for worksheet artifacts: " + base);
        }
        return truncateChars(sanitizeSheetPart(sheetName, ordinal), budget);
    }

    private static String sanitizeSheetPart(String sheetName, int ordinal) {
        String normalized = Normalizer.normalize(sheetName == null ? "" : sheetName, Normalizer.Form.NFC);
        StringBuilder cleaned = new StringBuilder(normalized.length());
        for (int index = 0; index < normalized.length(); index++) {
            char c = normalized.charAt(index);
            boolean invalid = c == '/' || c == '\\' || c == ':' || Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT
                    || c == '\u061C' || c == '\u200E' || c == '\u200F';
            cleaned.append(invalid ? '_' : c);
        }
        String result = cleaned.toString().replaceAll("^[.\\s]+", "").replaceAll("[.\\s]+$", "");
        return result.isEmpty() ? "Sheet " + ordinal : result;
    }

    private static String truncateChars(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int cut = maxLength;
        if (Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return text.substring(0, cut);
    }

    private static String baseOf(String name, String extension) {
        return name.substring(0, name.length() - extension.length() - 1);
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
            // legacy extracts from pre-split manifests
            return storedName.substring(0, storedName.length() - ".txt".length());
        }
        if (storedName.endsWith(".xlsx.csv")) {
            // legacy extracts from pre-split manifests
            return storedName.substring(0, storedName.length() - ".csv".length());
        }
        if (storedName.endsWith(".docx.md") || storedName.endsWith(".doc.md")) {
            return storedName.substring(0, storedName.length() - ".md".length());
        }
        return storedName;
    }

    private record WriteEntry(String storedName, byte[] bytes) {}

    public static final class PreparedUserFile {
        private final String name;
        private final byte[] originalBytes;
        private final List<WriteEntry> entries;

        private PreparedUserFile(String name, byte[] originalBytes, List<WriteEntry> entries) {
            this.name = name;
            this.originalBytes = originalBytes;
            this.entries = List.copyOf(entries);
        }

        public String name() {
            return name;
        }

        public byte[] originalBytes() {
            return originalBytes.clone();
        }
    }

    public record StoredUserFile(List<String> entries, String name, long sizeBytes, String sha256) {}

    public record UserFilePromptEntry(String name, String path, String content, long sizeBytes, boolean truncated) {}
}
