package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.shared.ValidationException;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class OfficeTextExtractor {

    private static final int MAX_ZIP_ENTRIES = 200;
    private static final long MAX_ENTRY_DECOMPRESSED_BYTES = 10L * 1024 * 1024;
    private static final long MAX_TOTAL_DECOMPRESSED_BYTES = 50L * 1024 * 1024;
    private static final int MAX_EXTRACT_BYTES = 256 * 1024;
    private static final String TRUNCATION_MARKER = "\n[extracted text truncated]";
    private static final String MSG_CANNOT_EXTRACT = "cannot extract text from user file";
    private static final String MSG_EXTRACTION_LIMITS = "user file exceeds extraction limits";
    private static final String MSG_NOT_OFFICE = "user file is not a valid office document";
    private static final String NS_WORDPROCESSING = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String NS_SPREADSHEET = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    private OfficeTextExtractor() {
    }

    public static boolean isOfficeDocument(byte[] bytes) {
        return bytes != null
                && bytes.length >= 4
                && bytes[0] == 'P'
                && bytes[1] == 'K'
                && bytes[2] == 3
                && bytes[3] == 4;
    }

    public static String docxToText(byte[] bytes) {
        requireOfficeDocument(bytes);
        byte[] documentXml;
        try {
            documentXml = scanZip(bytes, name -> name.equals("word/document.xml")).get("word/document.xml");
        } catch (IOException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        if (documentXml == null) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        try {
            return truncate(extractDocxText(documentXml));
        } catch (XMLStreamException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
    }

    public static String xlsxToTsv(byte[] bytes) {
        requireOfficeDocument(bytes);
        Map<String, byte[]> entries;
        try {
            entries = scanZip(bytes, name -> name.equals("xl/sharedStrings.xml")
                    || name.equals("xl/workbook.xml")
                    || (name.startsWith("xl/worksheets/") && name.endsWith(".xml")));
        } catch (IOException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        List<String> sharedStrings = entries.containsKey("xl/sharedStrings.xml")
                ? parseSafely(() -> parseSharedStrings(entries.get("xl/sharedStrings.xml")))
                : List.of();
        List<String> sheetNames = entries.containsKey("xl/workbook.xml")
                ? parseSafely(() -> parseWorkbookSheetNames(entries.get("xl/workbook.xml")))
                : List.of();
        Map<String, byte[]> sheets = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            if (entry.getKey().startsWith("xl/worksheets/")) {
                sheets.put(entry.getKey(), entry.getValue());
            }
        }
        if (sheets.isEmpty()) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        StringBuilder tsv = new StringBuilder();
        int index = 0;
        for (byte[] sheetXml : sheets.values()) {
            String name = index < sheetNames.size() && sheetNames.get(index) != null
                    ? sheetNames.get(index)
                    : "Sheet " + (index + 1);
            appendSheetRows(tsv, sheetXml, name, sharedStrings);
            index++;
        }
        return truncate(tsv.toString());
    }

    private static void requireOfficeDocument(byte[] bytes) {
        if (!isOfficeDocument(bytes)) {
            throw new ValidationException(MSG_NOT_OFFICE);
        }
    }

    // Decompression counters are streamed per read: entry headers carry attacker-controlled sizes.
    private static Map<String, byte[]> scanZip(byte[] bytes, Predicate<String> keepFilter) throws IOException {
        Map<String, byte[]> kept = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int entryCount = 0;
            long totalDecompressed = 0L;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new ValidationException(MSG_EXTRACTION_LIMITS);
                }
                if (!entry.isDirectory()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    long entryBytes = 0L;
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = zip.read(buffer)) != -1) {
                        entryBytes += read;
                        totalDecompressed += read;
                        if (entryBytes > MAX_ENTRY_DECOMPRESSED_BYTES
                                || totalDecompressed > MAX_TOTAL_DECOMPRESSED_BYTES) {
                            throw new ValidationException(MSG_EXTRACTION_LIMITS);
                        }
                        if (keepFilter.test(entry.getName())) {
                            out.write(buffer, 0, read);
                        }
                    }
                    if (out.size() > 0) {
                        kept.put(entry.getName(), out.toByteArray());
                    }
                }
                zip.closeEntry();
            }
        }
        return kept;
    }

    private static String extractDocxText(byte[] documentXml) throws XMLStreamException {
        XMLStreamReader reader = xmlReader(documentXml);
        try {
            StringBuilder text = new StringBuilder();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (isElement(reader, NS_WORDPROCESSING, "t")) {
                        text.append(reader.getElementText());
                    } else if (isElement(reader, NS_WORDPROCESSING, "tab")) {
                        text.append('\t');
                    } else if (isElement(reader, NS_WORDPROCESSING, "br")
                            || isElement(reader, NS_WORDPROCESSING, "cr")) {
                        text.append('\n');
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT
                        && isElement(reader, NS_WORDPROCESSING, "p")) {
                    text.append('\n');
                }
            }
            return text.toString();
        } finally {
            reader.close();
        }
    }

    private static List<String> parseSharedStrings(byte[] sharedStringsXml) throws XMLStreamException {
        XMLStreamReader reader = xmlReader(sharedStringsXml);
        try {
            List<String> strings = new ArrayList<>();
            StringBuilder current = null;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "si")) {
                        current = new StringBuilder();
                    } else if (current != null && isElement(reader, NS_SPREADSHEET, "t")) {
                        current.append(reader.getElementText());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "si") && current != null) {
                        strings.add(current.toString());
                        current = null;
                    }
                }
            }
            return strings;
        } finally {
            reader.close();
        }
    }

    private static List<String> parseWorkbookSheetNames(byte[] workbookXml) throws XMLStreamException {
        XMLStreamReader reader = xmlReader(workbookXml);
        try {
            List<String> names = new ArrayList<>();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT && isElement(reader, NS_SPREADSHEET, "sheet")) {
                    names.add(reader.getAttributeValue(null, "name"));
                }
            }
            return names;
        } finally {
            reader.close();
        }
    }

    private static void appendSheetRows(
            StringBuilder tsv,
            byte[] sheetXml,
            String sheetName,
            List<String> sharedStrings
    ) {
        String rows = parseSafely(() -> extractSheetRows(sheetXml, sharedStrings));
        tsv.append("## sheet: ").append(sheetName).append('\n').append(rows);
    }

    private static String extractSheetRows(byte[] sheetXml, List<String> sharedStrings)
            throws XMLStreamException {
        XMLStreamReader reader = xmlReader(sheetXml);
        try {
            StringBuilder rows = new StringBuilder();
            List<String> cells = null;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "row")) {
                        cells = new ArrayList<>();
                    } else if (cells != null && isElement(reader, NS_SPREADSHEET, "c")) {
                        cells.add(readCellValue(reader, sharedStrings));
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "row") && cells != null) {
                        rows.append(String.join("\t", cells)).append('\n');
                        cells = null;
                    }
                }
            }
            return rows.toString();
        } finally {
            reader.close();
        }
    }

    private static String readCellValue(XMLStreamReader reader, List<String> sharedStrings)
            throws XMLStreamException {
        String type = reader.getAttributeValue(null, "t");
        boolean shared = "s".equals(type);
        boolean inline = "inlineStr".equals(type);
        String raw = null;
        StringBuilder inlineText = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (isElement(reader, NS_SPREADSHEET, "v")) {
                    raw = reader.getElementText();
                    depth--;
                } else if (inline && isElement(reader, NS_SPREADSHEET, "t")) {
                    inlineText.append(reader.getElementText());
                    depth--;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
        String value;
        if (shared) {
            value = sharedStringValue(raw, sharedStrings);
        } else if (inline) {
            value = inlineText.toString();
        } else {
            value = raw == null ? "" : raw;
        }
        return value.replace("\t", " ").replace("\n", " ").replace("\r", " ");
    }

    private static String sharedStringValue(String raw, List<String> sharedStrings) {
        if (raw == null) {
            return "";
        }
        try {
            int index = Integer.parseInt(raw.trim());
            return index >= 0 && index < sharedStrings.size() ? sharedStrings.get(index) : "";
        } catch (NumberFormatException ex) {
            return "";
        }
    }

    // the on-disk cap is 256 KB of UTF-8, so multi-byte content cuts at fewer characters
    private static String truncate(String text) {
        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            int width = codePoint <= 0x7F ? 1 : codePoint <= 0x7FF ? 2 : codePoint <= 0xFFFF ? 3 : 4;
            if (bytes + width > MAX_EXTRACT_BYTES) {
                return text.substring(0, end) + TRUNCATION_MARKER;
            }
            bytes += width;
            end += Character.charCount(codePoint);
        }
        return text;
    }

    private static boolean isElement(XMLStreamReader reader, String namespace, String localName) {
        if (!localName.equals(reader.getLocalName())) {
            return false;
        }
        String uri = reader.getNamespaceURI();
        return uri == null || uri.isEmpty() || namespace.equals(uri);
    }

    private static XMLStreamReader xmlReader(byte[] xml) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory.createXMLStreamReader(new ByteArrayInputStream(xml));
    }

    private interface Parser<T> {
        T parse() throws XMLStreamException;
    }

    private static <T> T parseSafely(Parser<T> parser) {
        try {
            return parser.parse();
        } catch (XMLStreamException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
    }
}
