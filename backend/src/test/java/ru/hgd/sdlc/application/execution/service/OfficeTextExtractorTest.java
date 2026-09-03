package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

class OfficeTextExtractorTest {

    private static final String NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String NS_X = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String TRUNCATION_MARKER = "\n[extracted text truncated]";

    @Test
    void docxExtractsTextParagraphsTabsAndBreaks() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxDocument("""
                <w:p><w:r><w:t>First</w:t><w:tab/><w:t>line</w:t></w:r></w:p>\
                <w:p><w:r><w:t>Second</w:t><w:br/><w:t>part</w:t><w:cr/></w:r></w:p>
                """)));

        String text = OfficeTextExtractor.docxToText(docx);

        Assertions.assertEquals("First\tline\nSecond\npart\n\n", text);
    }

    @Test
    void xlsxExtractsSharedInlineAndNumericCellsAcrossTwoSheets() throws Exception {
        byte[] xlsx = zip(
                entry("xl/sharedStrings.xml", """
                        <sst xmlns="%s"><si><t>Alpha</t></si>\
                        <si><r><t>Beta</t></r><r><t>Gamma</t></r></si></sst>
                        """.formatted(NS_X)),
                entry("xl/workbook.xml", """
                        <workbook xmlns="%s"><sheets>\
                        <sheet name="Data" sheetId="1"/><sheet name="Calc" sheetId="2"/></sheets></workbook>
                        """.formatted(NS_X)),
                entry("xl/worksheets/sheet1.xml", sheet("""
                        <row r="1"><c r="A1" t="s"><v>0</v></c>\
                        <c r="B1" t="inlineStr"><is><t>In line</t></is></c><c r="C1"><v>42</v></c></row>
                        """)),
                entry("xl/worksheets/sheet2.xml", sheet("""
                        <row r="1"><c r="A1" t="s"><v>1</v></c>\
                        <c r="B1" t="inlineStr"><is><t>a\tb</t></is></c></row>
                        """))
        );

        String tsv = OfficeTextExtractor.xlsxToTsv(xlsx);

        Assertions.assertEquals(
                "## sheet: Data\nAlpha\tIn line\t42\n## sheet: Calc\nBetaGamma\ta b\n",
                tsv
        );
    }

    @Test
    void xlsxFallsBackToPositionalSheetNamesWhenWorkbookMissingOrUnnamed() throws Exception {
        byte[] withoutWorkbook = zip(
                entry("xl/worksheets/sheet1.xml", sheet("<row r=\"1\"><c><v>1</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", sheet("<row r=\"1\"><c><v>2</v></c></row>"))
        );
        byte[] withUnnamedSheet = zip(
                entry("xl/workbook.xml", """
                        <workbook xmlns="%s"><sheets><sheet sheetId="1"/><sheet name="Named" sheetId="2"/>\
                        </sheets></workbook>
                        """.formatted(NS_X)),
                entry("xl/worksheets/sheet1.xml", sheet("<row r=\"1\"><c><v>1</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", sheet("<row r=\"1\"><c><v>2</v></c></row>"))
        );

        Assertions.assertEquals("## sheet: Sheet 1\n1\n## sheet: Sheet 2\n2\n",
                OfficeTextExtractor.xlsxToTsv(withoutWorkbook));
        Assertions.assertEquals("## sheet: Sheet 1\n1\n## sheet: Named\n2\n",
                OfficeTextExtractor.xlsxToTsv(withUnnamedSheet));
    }

    @Test
    void docxExtractionIsTruncatedAt256KbWithMarker() throws Exception {
        byte[] docx = zip(entry("word/document.xml",
                docxDocument("<w:p><w:r><w:t>" + "a".repeat(300_000) + "</w:t></w:r></w:p>")));

        String text = OfficeTextExtractor.docxToText(docx);

        Assertions.assertEquals(256 * 1024 + TRUNCATION_MARKER.length(), text.length());
        Assertions.assertTrue(text.endsWith(TRUNCATION_MARKER));
        Assertions.assertEquals("a".repeat(256 * 1024), text.substring(0, 256 * 1024));
    }

    @Test
    void docxExtractionTruncationCountsUtf8BytesNotChars() throws Exception {
        byte[] docx = zip(entry("word/document.xml",
                docxDocument("<w:p><w:r><w:t>" + "あ".repeat(100_000) + "</w:t></w:r></w:p>")));

        String text = OfficeTextExtractor.docxToText(docx);

        Assertions.assertTrue(text.endsWith(TRUNCATION_MARKER));
        String truncated = text.substring(0, text.length() - TRUNCATION_MARKER.length());
        Assertions.assertEquals("あ".repeat(256 * 1024 / 3), truncated);
        Assertions.assertTrue(truncated.getBytes(StandardCharsets.UTF_8).length <= 256 * 1024);
    }

    @Test
    void zipBombEntryExceedsExtractionLimits() throws Exception {
        byte[] docx = zip(entry("word/document.xml",
                docxDocument("<w:p><w:r><w:t>" + "a".repeat(11 * 1024 * 1024) + "</w:t></w:r></w:p>")));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToText(docx)
        );
        Assertions.assertEquals("user file exceeds extraction limits", ex.getMessage());
    }

    @Test
    void moreThanTwoHundredZipEntriesExceedsExtractionLimits() throws Exception {
        List<ZipEntryBytes> entries = new ArrayList<>();
        for (int index = 0; index <= 200; index++) {
            entries.add(entry("filler/" + index, "x"));
        }
        byte[] docx = zip(entries.toArray(ZipEntryBytes[]::new));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToText(docx)
        );
        Assertions.assertEquals("user file exceeds extraction limits", ex.getMessage());
    }

    @Test
    void missingWordDocumentXmlCannotExtract() throws Exception {
        byte[] docx = zip(entry("[Content_Types].xml", "<Types/>"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToText(docx)
        );
        Assertions.assertEquals("cannot extract text from user file", ex.getMessage());
    }

    @Test
    void xlsxWithoutWorksheetsCannotExtract() throws Exception {
        byte[] xlsx = zip(entry("xl/sharedStrings.xml",
                "<sst xmlns=\"" + NS_X + "\"><si><t>Alpha</t></si></sst>"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.xlsxToTsv(xlsx)
        );
        Assertions.assertEquals("cannot extract text from user file", ex.getMessage());
    }

    @Test
    void corruptZipCannotExtract() {
        byte[] corrupt = new byte[] {'P', 'K', 3, 4, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9};

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToText(corrupt)
        );
        Assertions.assertEquals("cannot extract text from user file", ex.getMessage());
    }

    @Test
    void doctypeDeclarationIsInert() throws Exception {
        byte[] docx = zip(entry("word/document.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE w:document [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <w:document xmlns:w="%s"><w:body><w:p><w:r><w:t>Safe text</w:t></w:r></w:p></w:body></w:document>
                """.formatted(NS_W)));

        String text = OfficeTextExtractor.docxToText(docx);

        Assertions.assertEquals("Safe text\n", text);
    }

    @Test
    void nonPkPayloadIsNotAValidOfficeDocument() {
        byte[] plain = "just plain text".getBytes(StandardCharsets.UTF_8);

        Assertions.assertEquals("user file is not a valid office document",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.docxToText(plain)).getMessage());
        Assertions.assertEquals("user file is not a valid office document",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.xlsxToTsv(plain)).getMessage());
    }

    private static String docxDocument(String body) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<w:document xmlns:w=\"" + NS_W + "\"><w:body>" + body + "</w:body></w:document>";
    }

    private static String sheet(String rows) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<worksheet xmlns=\"" + NS_X + "\"><sheetData>" + rows + "</sheetData></worksheet>";
    }

    private record ZipEntryBytes(String name, byte[] content) {}

    private static ZipEntryBytes entry(String name, String content) {
        return new ZipEntryBytes(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] zip(ZipEntryBytes... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ZipEntryBytes entry : entries) {
                zip.putNextEntry(new ZipEntry(entry.name()));
                zip.write(entry.content());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
