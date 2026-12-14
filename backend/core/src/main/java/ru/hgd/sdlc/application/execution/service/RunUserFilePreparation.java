package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository.LaunchInput;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Validates and converts launch attachments without accessing a run workspace. */
public class RunUserFilePreparation {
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
                    prepareEntries(name, extensionOf(name), original, claimedStoredNames)));
        }
        return List.copyOf(prepared);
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

    private static List<PreparedEntry> prepareEntries(
            String name, String extension, byte[] decoded, Set<String> claimedStoredNames) {
        if (TEXT_EXTENSIONS.contains(extension)) {
            PreparedEntry entry = new PreparedEntry(name, normalizedTextBytes(decoded, name));
            claimStoredName(entry.storedName(), claimedStoredNames, name);
            return List.of(entry);
        }
        if ("docx".equals(extension) || "doc".equals(extension)) {
            String markdown = wordMarkdown(name, extension, decoded);
            String storedName = baseOf(name, extension) + "." + extension + ".md";
            claimStoredName(storedName, claimedStoredNames, name);
            return List.of(new PreparedEntry(storedName, markdown.getBytes(StandardCharsets.UTF_8)));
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

    private static List<PreparedEntry> spreadsheetEntries(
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
        List<PreparedEntry> entries = new ArrayList<>(sheets.size());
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
            entries.add(new PreparedEntry(candidate, sheet.getValue().getBytes(StandardCharsets.UTF_8)));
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

    public static final class PreparedUserFile {
        private final String name;
        private final byte[] originalBytes;
        private final List<PreparedEntry> entries;

        private PreparedUserFile(String name, byte[] originalBytes, List<PreparedEntry> entries) {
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

        public List<PreparedEntry> entries() {
            return entries;
        }
    }

    public static final class PreparedEntry {
        private final String storedName;
        private final byte[] bytes;

        private PreparedEntry(String storedName, byte[] bytes) {
            this.storedName = storedName;
            this.bytes = bytes;
        }

        public String storedName() {
            return storedName;
        }

        public byte[] bytes() {
            return bytes.clone();
        }
    }
}
