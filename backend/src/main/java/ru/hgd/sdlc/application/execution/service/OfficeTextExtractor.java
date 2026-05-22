package ru.hgd.sdlc.application.execution.service;

import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import ru.hgd.sdlc.domain.shared.ValidationException;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class OfficeTextExtractor {

    private static final int MAX_ZIP_ENTRIES = 200;
    private static final long MAX_ENTRY_DECOMPRESSED_BYTES = 10L * 1024 * 1024;
    private static final long MAX_TOTAL_DECOMPRESSED_BYTES = 50L * 1024 * 1024;
    private static final int MAX_EXTRACT_BYTES = 256 * 1024;
    private static final int MAX_COLUMNS = 16384;
    private static final int MAX_SHEETS = 100;
    private static final String TRUNCATION_MARKER = "\n[extracted text truncated]";
    private static final String MSG_CANNOT_EXTRACT = "cannot extract text from user file";
    private static final String MSG_EXTRACTION_LIMITS = "user file exceeds extraction limits";
    private static final String MSG_NOT_OFFICE = "user file is not a valid office document";
    private static final String NS_WORDPROCESSING = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String NS_SPREADSHEET = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String NS_MATH = "http://schemas.openxmlformats.org/officeDocument/2006/math";
    private static final String NS_OFFICE_RELATIONSHIPS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String NS_PACKAGE_RELATIONSHIPS = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final byte[] OLE2_MAGIC = {
            (byte) 0xD0, (byte) 0xCF, (byte) 0x11, (byte) 0xE0,
            (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };
    // style ids: "Heading1" (Word), "Heading 1" (some producers); localized ids stay unmatched (lossy)
    private static final Pattern HEADING_STYLE = Pattern.compile("(?i:heading\\s*([1-6]))");

    private OfficeTextExtractor() {
    }

    public static boolean isZipDocument(byte[] bytes) {
        return bytes != null
                && bytes.length >= 4
                && bytes[0] == 'P'
                && bytes[1] == 'K'
                && bytes[2] == 3
                && bytes[3] == 4;
    }

    public static boolean isOle2Document(byte[] bytes) {
        if (bytes == null || bytes.length < OLE2_MAGIC.length) {
            return false;
        }
        for (int index = 0; index < OLE2_MAGIC.length; index++) {
            if (bytes[index] != OLE2_MAGIC[index]) {
                return false;
            }
        }
        return true;
    }

    public static String docxToMarkdown(byte[] bytes) {
        requireZipDocument(bytes);
        byte[] documentXml;
        byte[] documentRels;
        try {
            Map<String, byte[]> entries = scanZip(bytes, name -> name.equals("word/document.xml")
                    || name.equals("word/_rels/document.xml.rels"));
            documentXml = entries.get("word/document.xml");
            documentRels = entries.get("word/_rels/document.xml.rels");
        } catch (IOException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        if (documentXml == null) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        Map<String, String> linkTargets = documentRels == null
                ? Map.of()
                : parseSafely(() -> parseRelationshipTargets(documentRels));
        try {
            return truncate(extractDocxMarkdown(documentXml, linkTargets));
        } catch (XMLStreamException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
    }

    public static String docToMarkdown(byte[] bytes) {
        requireOle2Document(bytes);
        try (WordExtractor extractor = new WordExtractor(new HWPFDocument(new ByteArrayInputStream(bytes)))) {
            StringBuilder markdown = new StringBuilder();
            for (String paragraph : extractor.getParagraphText()) {
                // \r = HWPF paragraph terminator, \u0007 = table cell/row end mark
                String text = paragraph.replace('\r', '\n').replace("\u0007", "").strip();
                if (!text.isEmpty()) {
                    markdown.append(text).append("\n\n");
                }
            }
            return truncate(markdown.toString());
        } catch (IOException | RuntimeException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
    }

    public static LinkedHashMap<String, String> xlsxSheetsToCsvs(byte[] bytes) {
        requireZipDocument(bytes);
        Map<String, byte[]> entries;
        try {
            entries = scanZip(bytes, name -> name.equals("xl/sharedStrings.xml")
                    || name.equals("xl/workbook.xml")
                    || name.equals("xl/_rels/workbook.xml.rels")
                    || (name.startsWith("xl/worksheets/") && name.endsWith(".xml")));
        } catch (IOException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        List<String> sharedStrings = entries.containsKey("xl/sharedStrings.xml")
                ? parseSafely(() -> parseSharedStrings(entries.get("xl/sharedStrings.xml")))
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
        List<SheetPart> ordered = orderedSheetParts(entries, sheets);
        if (ordered.size() > MAX_SHEETS) {
            throw new ValidationException(MSG_EXTRACTION_LIMITS);
        }
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (SheetPart part : ordered) {
            result.put(uniqueSheetKey(part.name(), result), truncate(sheetRowsCsv(part.xml(), sharedStrings)));
        }
        return result;
    }

    public static LinkedHashMap<String, String> xlsSheetsToCsvs(byte[] bytes) {
        requireOle2Document(bytes);
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        try (HSSFWorkbook workbook = new HSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (workbook.getNumberOfSheets() > MAX_SHEETS) {
                throw new ValidationException(MSG_EXTRACTION_LIMITS);
            }
            for (int index = 0; index < workbook.getNumberOfSheets(); index++) {
                HSSFSheet sheet = workbook.getSheetAt(index);
                String name = workbook.getSheetName(index)
                        + (workbook.isSheetHidden(index) ? " (hidden)" : "");
                result.put(uniqueSheetKey(name, result), truncate(sheetRowsCsv(sheet)));
            }
        } catch (ValidationException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        if (result.isEmpty()) {
            throw new ValidationException(MSG_CANNOT_EXTRACT);
        }
        return result;
    }

    private static void requireZipDocument(byte[] bytes) {
        if (!isZipDocument(bytes)) {
            throw new ValidationException(MSG_NOT_OFFICE);
        }
    }

    private static void requireOle2Document(byte[] bytes) {
        if (!isOle2Document(bytes)) {
            throw new ValidationException(MSG_NOT_OFFICE);
        }
    }

    // duplicate display names (e.g. sheet "X" hidden + sheet "X (hidden)" visible) must not
    // overwrite each other: the key feeds the stored csv name, so uniqueness is load-bearing
    private static String uniqueSheetKey(String candidate, Map<String, String> taken) {
        String key = candidate;
        int suffix = 2;
        while (taken.containsKey(key)) {
            key = candidate + " ~" + suffix++;
        }
        return key;
    }

    // Decompression counters are streamed per read: entry headers carry attacker-controlled sizes.
    // Every entry (directory-marked included) goes through the counting loop: a '/'-suffixed name
    // can still carry payload, and closeEntry() would inflate it uncounted.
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
                ByteArrayOutputStream out = keepFilter.test(entry.getName())
                        ? new ByteArrayOutputStream()
                        : null;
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
                    if (out != null) {
                        out.write(buffer, 0, read);
                    }
                }
                if (out != null && out.size() > 0) {
                    kept.put(entry.getName(), out.toByteArray());
                }
                zip.closeEntry();
            }
        }
        return kept;
    }

    private static String extractDocxMarkdown(byte[] documentXml, Map<String, String> linkTargets)
            throws XMLStreamException {
        XMLStreamReader reader = xmlReader(documentXml);
        try {
            StringBuilder markdown = new StringBuilder();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (isElement(reader, NS_WORDPROCESSING, "p")) {
                        appendParagraph(markdown, readParagraph(reader, linkTargets));
                    } else if (isElement(reader, NS_WORDPROCESSING, "tbl")) {
                        appendTable(markdown, readTable(reader));
                    }
                }
            }
            return markdown.toString();
        } finally {
            reader.close();
        }
    }

    // consumes events through the END of w:p
    private static void appendParagraph(StringBuilder markdown, Paragraph paragraph) {
        String text = paragraph.inline().strip();
        if (text.isEmpty()) {
            return;
        }
        String heading = headingPrefix(paragraph.style());
        if (heading != null) {
            markdown.append(heading).append(text).append("\n\n");
        } else if (paragraph.numbered()) {
            markdown.append("- ").append(text).append("\n\n");
        } else {
            markdown.append(text).append("\n\n");
        }
    }

    private static String headingPrefix(String style) {
        if (style == null) {
            return null;
        }
        String normalized = style.strip();
        if (normalized.equalsIgnoreCase("Title")) {
            return "# ";
        }
        if (normalized.equalsIgnoreCase("Subtitle")) {
            return "## ";
        }
        java.util.regex.Matcher matcher = HEADING_STYLE.matcher(normalized);
        return matcher.matches() ? "#".repeat(Integer.parseInt(matcher.group(1))) + " " : null;
    }

    private static Paragraph readParagraph(XMLStreamReader reader, Map<String, String> linkTargets)
            throws XMLStreamException {
        String style = null;
        boolean numbered = false;
        StringBuilder inline = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                if (isElement(reader, NS_WORDPROCESSING, "pStyle")) {
                    style = reader.getAttributeValue(null, "val");
                    depth++;
                } else if (isElement(reader, NS_WORDPROCESSING, "numPr")) {
                    numbered = true;
                    depth++;
                } else if (isElement(reader, NS_WORDPROCESSING, "hyperlink")) {
                    String rid = reader.getAttributeValue(NS_OFFICE_RELATIONSHIPS, "id");
                    if (rid == null) {
                        rid = reader.getAttributeValue(null, "id");
                    }
                    inline.append(readHyperlink(reader, rid, linkTargets));
                } else if (isElement(reader, NS_WORDPROCESSING, "r")) {
                    inline.append(readRun(reader));
                } else if (isElement(reader, NS_MATH, "r")) {
                    inline.append(readMathRun(reader));
                } else {
                    depth++;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
        return new Paragraph(style, numbered, inline.toString());
    }

    // consumes events through the END of w:r; w:t uses getElementText which eats its own END
    private static String readRun(XMLStreamReader reader) throws XMLStreamException {
        boolean bold = false;
        boolean italic = false;
        StringBuilder text = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (isElement(reader, NS_WORDPROCESSING, "t")) {
                    text.append(reader.getElementText());
                    depth--;
                } else if (isElement(reader, NS_WORDPROCESSING, "tab")) {
                    text.append('\t');
                } else if (isElement(reader, NS_WORDPROCESSING, "br")
                        || isElement(reader, NS_WORDPROCESSING, "cr")) {
                    text.append('\n');
                } else if (isElement(reader, NS_WORDPROCESSING, "b")) {
                    bold = flagOn(reader);
                } else if (isElement(reader, NS_WORDPROCESSING, "i")) {
                    italic = flagOn(reader);
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
        return wrapEmphasis(text.toString(), bold, italic);
    }

    private static boolean flagOn(XMLStreamReader reader) {
        String value = reader.getAttributeValue(null, "val");
        return value == null || !("0".equals(value) || "false".equalsIgnoreCase(value) || "off".equalsIgnoreCase(value));
    }

    // consumes events through the END of m:r; plain text only — OMML structure (fractions, radicals) flattens
    private static String readMathRun(XMLStreamReader reader) throws XMLStreamException {
        StringBuilder text = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (isElement(reader, NS_MATH, "t")) {
                    text.append(reader.getElementText());
                    depth--;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
        return text.toString();
    }

    // markers hug the text so leading/trailing whitespace cannot break the emphasis span
    private static String wrapEmphasis(String text, boolean bold, boolean italic) {
        if (!bold && !italic) {
            return text;
        }
        int start = 0;
        int end = text.length();
        while (start < end && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        if (start >= end) {
            return text;
        }
        String core = text.substring(start, end);
        String marker = bold && italic ? "***" : bold ? "**" : "*";
        return text.substring(0, start) + marker + core + marker + text.substring(end);
    }

    // consumes events through the END of w:hyperlink; plain text only (emphasis inside links is dropped)
    private static String readHyperlink(XMLStreamReader reader, String rid, Map<String, String> linkTargets)
            throws XMLStreamException {
        StringBuilder text = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (isElement(reader, NS_WORDPROCESSING, "t")) {
                    text.append(reader.getElementText());
                    depth--;
                } else if (isElement(reader, NS_WORDPROCESSING, "tab")) {
                    text.append(' ');
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
        String target = rid == null ? null : linkTargets.get(rid);
        if (target == null || target.startsWith("#") || text.toString().isBlank()) {
            return text.toString();
        }
        String url = target.contains(" ") || target.contains(")") ? "<" + target + ">" : target;
        return "[" + text + "](" + url + ")";
    }

    // consumes events through the END of w:tbl; nested structures inside a cell flatten to text.
    // END w:tc/w:tr are matched at the depth they opened — a nested table's own tc/tr must not
    // close the outer cell/row (that silently dropped outer text and shifted columns).
    private static List<List<String>> readTable(XMLStreamReader reader) throws XMLStreamException {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = null;
        StringBuilder cell = null;
        int depth = 1;
        int cellEndDepth = -1;
        int rowEndDepth = -1;
        while (depth > 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (cell != null) {
                    if (isElement(reader, NS_WORDPROCESSING, "t")) {
                        cell.append(reader.getElementText());
                        depth--;
                    } else if (isElement(reader, NS_WORDPROCESSING, "tab")
                            || isElement(reader, NS_WORDPROCESSING, "br")
                            || isElement(reader, NS_WORDPROCESSING, "cr")) {
                        cell.append(' ');
                    } else if (isElement(reader, NS_MATH, "t")) {
                        cell.append(reader.getElementText());
                        depth--;
                    }
                } else if (isElement(reader, NS_WORDPROCESSING, "tr")) {
                    row = new ArrayList<>();
                    rowEndDepth = depth;
                } else if (isElement(reader, NS_WORDPROCESSING, "tc")) {
                    cell = new StringBuilder();
                    cellEndDepth = depth;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (cell != null && depth == cellEndDepth && isElement(reader, NS_WORDPROCESSING, "tc")) {
                    if (row != null) {
                        row.add(cell.toString().strip()
                                .replace("\r", " ").replace("\n", " ").replace("|", "\\|"));
                    }
                    cell = null;
                    cellEndDepth = -1;
                } else if (row != null && depth == rowEndDepth && isElement(reader, NS_WORDPROCESSING, "tr")) {
                    if (!row.isEmpty()) {
                        rows.add(row);
                    }
                    row = null;
                    rowEndDepth = -1;
                } else if (cell != null && isElement(reader, NS_WORDPROCESSING, "p")) {
                    cell.append(' ');
                }
                depth--;
            }
        }
        return rows;
    }

    private static void appendTable(StringBuilder markdown, List<List<String>> rows) {
        if (rows.isEmpty()) {
            return;
        }
        int columns = Math.max(1, rows.get(0).size());
        for (int index = 0; index < rows.size(); index++) {
            List<String> row = rows.get(index);
            while (row.size() < columns) {
                row.add("");
            }
            markdown.append("| ").append(String.join(" | ", row)).append(" |\n");
            if (index == 0) {
                markdown.append('|').append(" --- |".repeat(columns)).append('\n');
            }
        }
        markdown.append('\n');
    }

    private static List<String> parseSharedStrings(byte[] sharedStringsXml) throws XMLStreamException {
        XMLStreamReader reader = xmlReader(sharedStringsXml);
        try {
            List<String> strings = new ArrayList<>();
            StringBuilder current = null;
            boolean inPhoneticRun = false;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "si")) {
                        current = new StringBuilder();
                    } else if (isElement(reader, NS_SPREADSHEET, "rPh")) {
                        // phonetic annotation (furigana reading hints), not part of the displayed value
                        inPhoneticRun = true;
                    } else if (current != null && !inPhoneticRun && isElement(reader, NS_SPREADSHEET, "t")) {
                        current.append(reader.getElementText());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "rPh")) {
                        inPhoneticRun = false;
                    } else if (isElement(reader, NS_SPREADSHEET, "si") && current != null) {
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

    // sheet parts pair to names only via workbook rels: workbook.xml order and zip order are both unreliable
    private static List<SheetPart> orderedSheetParts(Map<String, byte[]> entries, Map<String, byte[]> sheets) {
        List<WorkbookSheet> workbookSheets = entries.containsKey("xl/workbook.xml")
                ? parseSafely(() -> parseWorkbookSheets(entries.get("xl/workbook.xml")))
                : List.of();
        Map<String, String> relTargets = entries.containsKey("xl/_rels/workbook.xml.rels")
                ? parseSafely(() -> parseRelationshipTargets(entries.get("xl/_rels/workbook.xml.rels")))
                : Map.of();
        List<SheetPart> ordered = new ArrayList<>();
        if (!relTargets.isEmpty()) {
            boolean resolvedAny = false;
            int ordinal = 1;
            for (WorkbookSheet sheet : workbookSheets) {
                byte[] sheetXml = sheets.remove(relTargetToEntryName(relTargets.get(sheet.rid())));
                if (sheetXml == null) {
                    // chartsheet or non-worksheet part: not extracted, consumes no name slot
                    continue;
                }
                ordered.add(new SheetPart(sheetDisplayName(sheet, "Sheet " + ordinal), sheetXml));
                ordinal++;
                resolvedAny = true;
            }
            if (resolvedAny) {
                int unlisted = 1;
                for (byte[] sheetXml : sheets.values()) {
                    ordered.add(new SheetPart("Sheet (unlisted " + unlisted++ + ")", sheetXml));
                }
                return ordered;
            }
        }
        int index = 0;
        for (byte[] sheetXml : sheets.values()) {
            String name = index < workbookSheets.size()
                    ? sheetDisplayName(workbookSheets.get(index), "Sheet " + (index + 1))
                    : "Sheet " + (index + 1);
            ordered.add(new SheetPart(name, sheetXml));
            index++;
        }
        return ordered;
    }

    private static String sheetDisplayName(WorkbookSheet sheet, String fallbackName) {
        String name = sheet.name() != null ? sheet.name() : fallbackName;
        return sheet.hidden() ? name + " (hidden)" : name;
    }

    private static List<WorkbookSheet> parseWorkbookSheets(byte[] workbookXml) throws XMLStreamException {
        XMLStreamReader reader = xmlReader(workbookXml);
        try {
            List<WorkbookSheet> sheets = new ArrayList<>();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT && isElement(reader, NS_SPREADSHEET, "sheet")) {
                    String state = reader.getAttributeValue(null, "state");
                    String rid = reader.getAttributeValue(NS_OFFICE_RELATIONSHIPS, "id");
                    if (rid == null) {
                        rid = reader.getAttributeValue(null, "id");
                    }
                    sheets.add(new WorkbookSheet(
                            reader.getAttributeValue(null, "name"),
                            rid,
                            "hidden".equals(state) || "veryHidden".equals(state)));
                }
            }
            return sheets;
        } finally {
            reader.close();
        }
    }

    private static Map<String, String> parseRelationshipTargets(byte[] relsXml) throws XMLStreamException {
        XMLStreamReader reader = xmlReader(relsXml);
        try {
            Map<String, String> targets = new LinkedHashMap<>();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT
                        && isElement(reader, NS_PACKAGE_RELATIONSHIPS, "Relationship")) {
                    String id = reader.getAttributeValue(null, "Id");
                    String target = reader.getAttributeValue(null, "Target");
                    if (id != null && target != null) {
                        targets.put(id, target);
                    }
                }
            }
            return targets;
        } finally {
            reader.close();
        }
    }

    private static String relTargetToEntryName(String target) {
        if (target == null) {
            return null;
        }
        String normalized = target.replace('\\', '/');
        if (normalized.startsWith("/")) {
            return normalized.substring(1);
        }
        return normalized.startsWith("xl/") ? normalized : "xl/" + normalized;
    }

    private static String sheetRowsCsv(byte[] sheetXml, List<String> sharedStrings) {
        return parseSafely(() -> extractSheetRows(sheetXml, sharedStrings));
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
                        // empty unstyled cells have no <c> element: pad by column letters so values stay aligned
                        int column = columnIndex(reader.getAttributeValue(null, "r"));
                        if (column >= 0) {
                            while (cells.size() < column) {
                                cells.add("");
                            }
                        }
                        cells.add(csvValue(readCellValue(reader, sharedStrings)));
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    if (isElement(reader, NS_SPREADSHEET, "row") && cells != null) {
                        rows.append(String.join(",", cells)).append('\n');
                        cells = null;
                    }
                }
            }
            return rows.toString();
        } finally {
            reader.close();
        }
    }

    private static String sheetRowsCsv(HSSFSheet sheet) {
        StringBuilder csv = new StringBuilder();
        for (Row row : sheet) {
            int last = row.getLastCellNum();
            List<String> cells = new ArrayList<>(Math.max(0, last));
            for (int column = 0; column < last; column++) {
                cells.add(csvValue(hssfCellValue(row.getCell(column, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL))));
            }
            while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) {
                cells.remove(cells.size() - 1);
            }
            if (cells.isEmpty()) {
                csv.append('\n');
            } else {
                csv.append(String.join(",", cells)).append('\n');
            }
        }
        return csv.toString();
    }

    private static String hssfCellValue(Cell cell) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            type = cell.getCachedFormulaResultType();
        }
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case NUMERIC -> hssfNumericText(cell);
            default -> "";
        };
    }

    private static String hssfNumericText(Cell cell) {
        if (DateUtil.isCellDateFormatted(cell)) {
            LocalDateTime value = cell.getLocalDateTimeCellValue();
            return value.toLocalTime().equals(LocalTime.MIDNIGHT)
                    ? value.toLocalDate().toString()
                    : value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        return BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
    }

    // RFC 4180: quote a value that would otherwise break the field
    private static String csvValue(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        boolean needsQuoting = value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        return needsQuoting ? '"' + value.replace("\"", "\"\"") + '"' : value;
    }

    // 0-based column index from a cell reference like "BC12"; -1 when absent or beyond the Excel column cap
    private static int columnIndex(String cellRef) {
        if (cellRef == null) {
            return -1;
        }
        int index = 0;
        boolean hasLetters = false;
        for (int position = 0; position < cellRef.length(); position++) {
            char c = cellRef.charAt(position);
            if (c >= 'A' && c <= 'Z') {
                index = index * 26 + (c - 'A' + 1);
                hasLetters = true;
            } else if (c >= 'a' && c <= 'z') {
                index = index * 26 + (c - 'a' + 1);
                hasLetters = true;
            }
        }
        return hasLetters && index <= MAX_COLUMNS ? index - 1 : -1;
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
        if (shared) {
            return sharedStringValue(raw, sharedStrings);
        }
        if (inline) {
            return inlineText.toString();
        }
        return raw == null ? "" : raw;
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

    private record Paragraph(String style, boolean numbered, String inline) {}

    private record WorkbookSheet(String name, String rid, boolean hidden) {}

    private record SheetPart(String name, byte[] xml) {}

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
