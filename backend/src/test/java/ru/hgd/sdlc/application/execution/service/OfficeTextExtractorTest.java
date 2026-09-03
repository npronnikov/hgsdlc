package ru.hgd.sdlc.application.execution.service;

import org.apache.poi.hssf.usermodel.HSSFCell;
import org.apache.poi.hssf.usermodel.HSSFCellStyle;
import org.apache.poi.hssf.usermodel.HSSFRow;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

class OfficeTextExtractorTest {

    private static final String NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String NS_X = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String NS_MATH = "http://schemas.openxmlformats.org/officeDocument/2006/math";
    private static final String NS_R = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String NS_OR = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String TRUNCATION_MARKER = "\n[extracted text truncated]";

    @Test
    void docxExtractsTextParagraphsTabsAndBreaks() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxDocument("""
                <w:p><w:r><w:t>First</w:t><w:tab/><w:t>line</w:t></w:r></w:p>\
                <w:p><w:r><w:t>Second</w:t><w:br/><w:t>part</w:t><w:cr/></w:r></w:p>
                """)));

        String markdown = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals("First\tline\n\nSecond\npart\n\n", markdown);
    }

    @Test
    void docxConvertsHeadingsEmphasisListsTablesAndLinksToMarkdown() throws Exception {
        byte[] docx = zip(
                entry("word/document.xml", docxDocument("""
                        <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Title</w:t></w:r></w:p>\
                        <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr>\
                        <w:r><w:rPr><w:b/></w:rPr><w:t>bold item</w:t></w:r></w:p>\
                        <w:p><w:r><w:rPr><w:b/><w:i/></w:rPr><w:t>both</w:t></w:r><w:r><w:t> plain</w:t></w:r>\
                        <w:r><w:rPr><w:b w:val="0"/></w:rPr><w:t> off</w:t></w:r></w:p>\
                        <w:tbl><w:tr><w:tc><w:p><w:r><w:t>H1</w:t></w:r></w:p></w:tc>\
                        <w:tc><w:p><w:r><w:t>H|2</w:t></w:r></w:p></w:tc></w:tr>\
                        <w:tr><w:tc><w:p><w:r><w:t>a</w:t></w:r></w:p></w:tc>\
                        <w:tc><w:p><w:r><w:t>b, c</w:t></w:r></w:p></w:tc></w:tr></w:tbl>\
                        <w:p><w:hyperlink r:id="rId7"><w:r><w:t>docs</w:t></w:r></w:hyperlink> \
                        <w:hyperlink r:id="rId8"><w:r><w:t>spacey</w:t></w:r></w:hyperlink></w:p>
                        """)),
                entry("word/_rels/document.xml.rels", rels(
                        rel("rId7", "https://example.com/docs")
                                + rel("rId8", "https://example.com/a b"))));

        String markdown = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals(
                "# Title\n\n"
                        + "- **bold item**\n\n"
                        + "***both*** plain off\n\n"
                        + "| H1 | H\\|2 |\n"
                        + "| --- | --- |\n"
                        + "| a | b, c |\n\n"
                        + "[docs](https://example.com/docs)[spacey](<https://example.com/a b>)\n\n",
                markdown);
    }

    @Test
    void docxSkipsEmptyParagraphs() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxDocument(
                "<w:p><w:r><w:t>a</w:t></w:r></w:p><w:p/><w:p><w:r><w:t> </w:t></w:r></w:p>"
                        + "<w:p><w:r><w:t>b</w:t></w:r></w:p>")));

        String markdown = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals("a\n\nb\n\n", markdown);
    }

    @Test
    void docxFlattensNestedTablesIntoTheOuterCellWithoutLosingSiblingCells() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxDocument("""
                <w:tbl>\
                <w:tr><w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc>\
                <w:tc><w:p><w:r><w:t>before</w:t></w:r></w:p>\
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>inner-1</w:t></w:r></w:p></w:tc>\
                <w:tc><w:p><w:r><w:t>inner-2</w:t></w:r></w:p></w:tc></w:tr></w:tbl>\
                <w:p><w:r><w:t>after</w:t></w:r></w:p></w:tc>\
                <w:tc><w:p><w:r><w:t>C1</w:t></w:r></w:p></w:tc></w:tr>\
                <w:tr><w:tc><w:p><w:r><w:t>A2</w:t></w:r></w:p></w:tc>\
                <w:tc><w:p><w:r><w:t>B2</w:t></w:r></w:p></w:tc>\
                <w:tc><w:p><w:r><w:t>C2</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """)));

        String markdown = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals(
                "| A1 | before inner-1 inner-2 after | C1 |\n"
                        + "| --- | --- | --- |\n"
                        + "| A2 | B2 | C2 |\n\n",
                markdown);
    }

    @Test
    void docxHarvestsMathRunText() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxDocument(
                "<w:p><w:r><w:t>Energy is </w:t></w:r>"
                        + "<m:oMath xmlns:m=\"" + NS_MATH + "\"><m:r><m:t>E=mc</m:t></m:r>"
                        + "<m:r><m:t>2</m:t></m:r></m:oMath>"
                        + "<w:r><w:t> per docs</w:t></w:r></w:p>")));

        String markdown = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals("Energy is E=mc2 per docs\n\n", markdown);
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
                        <c r="B1" t="inlineStr"><is><t>a,b</t></is></c></row>
                        """))
        );

        var sheets = OfficeTextExtractor.xlsxSheetsToCsvs(xlsx);

        Assertions.assertEquals(List.of("Data", "Calc"), List.copyOf(sheets.keySet()));
        Assertions.assertEquals("Alpha,In line,42\n", sheets.get("Data"));
        Assertions.assertEquals("BetaGamma,\"a,b\"\n", sheets.get("Calc"));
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

        Assertions.assertEquals(List.of("Sheet 1", "Sheet 2"),
                List.copyOf(OfficeTextExtractor.xlsxSheetsToCsvs(withoutWorkbook).keySet()));
        Assertions.assertEquals(List.of("Sheet 1", "Named"),
                List.copyOf(OfficeTextExtractor.xlsxSheetsToCsvs(withUnnamedSheet).keySet()));
    }

    @Test
    void xlsxResolvesSheetNamesThroughWorkbookRelsNotZipOrder() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", workbook(
                        "<sheet name=\"Summary\" sheetId=\"2\" r:id=\"rId1\"/>"
                                + "<sheet name=\"Raw\" sheetId=\"1\" r:id=\"rId2\"/>")),
                entry("xl/_rels/workbook.xml.rels", rels(
                        rel("rId1", "/xl/worksheets/sheet2.xml") + rel("rId2", "worksheets/sheet1.xml"))),
                entry("xl/worksheets/sheet1.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>111</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>222</v></c></row>"))
        );

        var sheets = OfficeTextExtractor.xlsxSheetsToCsvs(xlsx);

        Assertions.assertEquals(List.of("Summary", "Raw"), List.copyOf(sheets.keySet()));
        Assertions.assertEquals("222\n", sheets.get("Summary"));
        Assertions.assertEquals("111\n", sheets.get("Raw"));
    }

    @Test
    void xlsxChartsheetConsumesNoSheetNameSlotWhenRelsResolveParts() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", workbook(
                        "<sheet name=\"Chart1\" sheetId=\"3\" r:id=\"rId1\"/>"
                                + "<sheet name=\"S2\" sheetId=\"1\" r:id=\"rId2\"/>"
                                + "<sheet name=\"S3\" sheetId=\"2\" r:id=\"rId3\"/>")),
                entry("xl/_rels/workbook.xml.rels", rels(
                        rel("rId1", "chartsheets/chart1.xml")
                                + rel("rId2", "worksheets/sheet1.xml")
                                + rel("rId3", "worksheets/sheet2.xml"))),
                entry("xl/chartsheets/chart1.xml", "<chartsheet/>"),
                entry("xl/worksheets/sheet1.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>2</v></c></row>"))
        );

        Assertions.assertEquals(List.of("S2", "S3"),
                List.copyOf(OfficeTextExtractor.xlsxSheetsToCsvs(xlsx).keySet()));
    }

    @Test
    void xlsxMarksHiddenSheetsWhenRelsResolveParts() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", workbook(
                        "<sheet name=\"Secret\" sheetId=\"1\" state=\"hidden\" r:id=\"rId1\"/>"
                                + "<sheet name=\"Open\" sheetId=\"2\" r:id=\"rId2\"/>")),
                entry("xl/_rels/workbook.xml.rels", rels(
                        rel("rId1", "worksheets/sheet1.xml") + rel("rId2", "worksheets/sheet2.xml"))),
                entry("xl/worksheets/sheet1.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>42</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>7</v></c></row>"))
        );

        Assertions.assertEquals(List.of("Secret (hidden)", "Open"),
                List.copyOf(OfficeTextExtractor.xlsxSheetsToCsvs(xlsx).keySet()));
    }

    @Test
    void xlsxPadsOmittedEmptyCellsByCellReference() throws Exception {
        byte[] xlsx = zip(
                entry("xl/worksheets/sheet1.xml", sheet(
                        "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>name</t></is></c>"
                                + "<c r=\"C1\" t=\"inlineStr\"><is><t>amount</t></is></c></row>"
                                + "<row r=\"2\"><c r=\"B2\" t=\"inlineStr\"><is><t>shifted</t></is></c></row>"))
        );

        Assertions.assertEquals("name,,amount\n,shifted\n",
                OfficeTextExtractor.xlsxSheetsToCsvs(xlsx).get("Sheet 1"));
    }

    @Test
    void xlsxQuotesCellsContainingCommasQuotesOrNewlines() throws Exception {
        byte[] xlsx = zip(
                entry("xl/worksheets/sheet1.xml", sheet("""
                        <row r="1"><c r="A1" t="inlineStr"><is><t>plain</t></is></c>\
                        <c r="B1" t="inlineStr"><is><t>with,comma</t></is></c>\
                        <c r="C1" t="inlineStr"><is><t>with "quote"</t></is></c>\
                        <c r="D1" t="inlineStr"><is><t>line&#10;break</t></is></c></row>
                        """))
        );

        Assertions.assertEquals("plain,\"with,comma\",\"with \"\"quote\"\"\",\"line\nbreak\"\n",
                OfficeTextExtractor.xlsxSheetsToCsvs(xlsx).get("Sheet 1"));
    }

    @Test
    void xlsxSkipsPhoneticRunTextInSharedStrings() throws Exception {
        byte[] xlsx = zip(
                entry("xl/sharedStrings.xml",
                        "<sst xmlns=\"" + NS_X + "\"><si><r><t>kanji</t></r>"
                                + "<rPh><t>PHONETIC-JUNK</t></rPh></si></sst>"),
                entry("xl/worksheets/sheet1.xml",
                        sheet("<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c></row>"))
        );

        Assertions.assertEquals("kanji\n", OfficeTextExtractor.xlsxSheetsToCsvs(xlsx).get("Sheet 1"));
    }

    @Test
    void xlsExtractsSheetsWithTypedCellsAndQuoting() throws Exception {
        byte[] xls = xlsWorkbook(workbook -> {
            HSSFSheet data = workbook.createSheet("Data");
            HSSFRow header = data.createRow(0);
            header.createCell(0).setCellValue("name");
            header.createCell(1).setCellValue("amount");
            HSSFRow values = data.createRow(1);
            values.createCell(0).setCellValue("a,b");
            values.createCell(1).setCellValue(42);
            values.createCell(2).setCellValue(3.5);
            HSSFSheet calc = workbook.createSheet("Calc");
            HSSFRow flags = calc.createRow(0);
            flags.createCell(0).setCellValue(true);
            HSSFCell date = calc.createRow(1).createCell(0);
            date.setCellValue(LocalDate.of(2026, 9, 1));
            HSSFCellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("m/d/yy"));
            date.setCellStyle(dateStyle);
            HSSFCell formula = calc.createRow(2).createCell(0);
            formula.setCellFormula("1+1");
            workbook.getCreationHelper().createFormulaEvaluator().evaluateAll();
        });

        var sheets = OfficeTextExtractor.xlsSheetsToCsvs(xls);

        Assertions.assertEquals(List.of("Data", "Calc"), List.copyOf(sheets.keySet()));
        Assertions.assertEquals("name,amount\n\"a,b\",42,3.5\n", sheets.get("Data"));
        Assertions.assertEquals("true\n2026-09-01\n2\n", sheets.get("Calc"));
    }

    @Test
    void duplicateDisplaySheetNamesGetSuffixKeys() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", workbook(
                        "<sheet name=\"X (hidden)\" sheetId=\"1\" r:id=\"rId1\"/>"
                                + "<sheet name=\"X\" sheetId=\"2\" state=\"hidden\" r:id=\"rId2\"/>")),
                entry("xl/_rels/workbook.xml.rels", rels(
                        rel("rId1", "worksheets/sheet1.xml") + rel("rId2", "worksheets/sheet2.xml"))),
                entry("xl/worksheets/sheet1.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", sheet("<row r=\"1\"><c r=\"A1\"><v>2</v></c></row>"))
        );

        var sheets = OfficeTextExtractor.xlsxSheetsToCsvs(xlsx);

        Assertions.assertEquals(List.of("X (hidden)", "X (hidden) ~2"), List.copyOf(sheets.keySet()));
        Assertions.assertEquals("1\n", sheets.get("X (hidden)"));
        Assertions.assertEquals("2\n", sheets.get("X (hidden) ~2"));
    }

    @Test
    void moreThanOneHundredSheetsExceedsExtractionLimits() throws Exception {
        List<ZipEntryBytes> entries = new ArrayList<>();
        for (int index = 1; index <= 101; index++) {
            entries.add(entry("xl/worksheets/sheet" + index + ".xml",
                    sheet("<row r=\"1\"><c r=\"A1\"><v>" + index + "</v></c></row>")));
        }
        byte[] xlsx = zip(entries.toArray(ZipEntryBytes[]::new));

        ValidationException xlsxEx = Assertions.assertThrows(ValidationException.class,
                () -> OfficeTextExtractor.xlsxSheetsToCsvs(xlsx));
        Assertions.assertEquals("user file exceeds extraction limits", xlsxEx.getMessage());

        byte[] xls = xlsWorkbook(workbook -> {
            for (int index = 0; index <= 100; index++) {
                workbook.createSheet("S" + index);
            }
        });

        ValidationException xlsEx = Assertions.assertThrows(ValidationException.class,
                () -> OfficeTextExtractor.xlsSheetsToCsvs(xls));
        Assertions.assertEquals("user file exceeds extraction limits", xlsEx.getMessage());
    }

    @Test
    void docFixtureConvertsParagraphsToMarkdown() throws Exception {
        byte[] doc;
        try (var input = getClass().getResourceAsStream("/attachments/sample-word.doc")) {
            Assertions.assertNotNull(input);
            doc = input.readAllBytes();
        }

        String markdown = OfficeTextExtractor.docToMarkdown(doc);

        Assertions.assertTrue(
                markdown.contains("First heading line") && markdown.contains("Second paragraph with text."),
                markdown);
    }

    @Test
    void docTableFixtureExtractsCellsWithoutControlMarks() throws Exception {
        byte[] doc;
        try (var input = getClass().getResourceAsStream("/attachments/sample-word-table.doc")) {
            Assertions.assertNotNull(input);
            doc = input.readAllBytes();
        }

        String markdown = OfficeTextExtractor.docToMarkdown(doc);

        for (String expected : List.of("Intro line", "Alpha", "Beta", "Gamma", "Delta", "Outro line")) {
            Assertions.assertTrue(markdown.contains(expected), expected + " missing in: " + markdown);
        }
        Assertions.assertFalse(markdown.chars().anyMatch(c -> c < 32 && c != '\n' && c != '\t'),
                "control character leaked into: " + markdown);
    }

    @Test
    void directoryMarkedZipEntriesCountTowardsDecompressionLimits() throws Exception {
        byte[] docx = zip(
                entry("b0/", "a".repeat(11 * 1024 * 1024)),
                entry("word/document.xml", docxDocument("<w:p><w:r><w:t>safe</w:t></w:r></w:p>"))
        );

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToMarkdown(docx)
        );
        Assertions.assertEquals("user file exceeds extraction limits", ex.getMessage());
    }

    @Test
    void docxExtractionIsTruncatedAt256KbWithMarker() throws Exception {
        byte[] docx = zip(entry("word/document.xml",
                docxDocument("<w:p><w:r><w:t>" + "a".repeat(300_000) + "</w:t></w:r></w:p>")));

        String text = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals(256 * 1024 + TRUNCATION_MARKER.length(), text.length());
        Assertions.assertTrue(text.endsWith(TRUNCATION_MARKER));
        Assertions.assertEquals("a".repeat(256 * 1024), text.substring(0, 256 * 1024));
    }

    @Test
    void docxExtractionTruncationCountsUtf8BytesNotChars() throws Exception {
        byte[] docx = zip(entry("word/document.xml",
                docxDocument("<w:p><w:r><w:t>" + "あ".repeat(100_000) + "</w:t></w:r></w:p>")));

        String text = OfficeTextExtractor.docxToMarkdown(docx);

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
                () -> OfficeTextExtractor.docxToMarkdown(docx)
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
                () -> OfficeTextExtractor.docxToMarkdown(docx)
        );
        Assertions.assertEquals("user file exceeds extraction limits", ex.getMessage());
    }

    @Test
    void missingWordDocumentXmlCannotExtract() throws Exception {
        byte[] docx = zip(entry("[Content_Types].xml", "<Types/>"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToMarkdown(docx)
        );
        Assertions.assertEquals("cannot extract text from user file", ex.getMessage());
    }

    @Test
    void xlsxWithoutWorksheetsCannotExtract() throws Exception {
        byte[] xlsx = zip(entry("xl/sharedStrings.xml",
                "<sst xmlns=\"" + NS_X + "\"><si><t>Alpha</t></si></sst>"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.xlsxSheetsToCsvs(xlsx)
        );
        Assertions.assertEquals("cannot extract text from user file", ex.getMessage());
    }

    @Test
    void corruptZipCannotExtract() {
        byte[] corrupt = new byte[] {'P', 'K', 3, 4, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9};

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> OfficeTextExtractor.docxToMarkdown(corrupt)
        );
        Assertions.assertEquals("cannot extract text from user file", ex.getMessage());
    }

    @Test
    void corruptOle2CannotExtract() {
        byte[] corrupt = new byte[] {
                (byte) 0xD0, (byte) 0xCF, (byte) 0x11, (byte) 0xE0,
                (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0, 1, 2, 3, 4, 5, 6, 7};

        Assertions.assertEquals("cannot extract text from user file",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.docToMarkdown(corrupt)).getMessage());
        Assertions.assertEquals("cannot extract text from user file",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.xlsSheetsToCsvs(corrupt)).getMessage());
    }

    @Test
    void doctypeDeclarationIsInert() throws Exception {
        byte[] docx = zip(entry("word/document.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE w:document [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <w:document xmlns:w="%s"><w:body><w:p><w:r><w:t>Safe text</w:t></w:r></w:p></w:body></w:document>
                """.formatted(NS_W)));

        String markdown = OfficeTextExtractor.docxToMarkdown(docx);

        Assertions.assertEquals("Safe text\n\n", markdown);
    }

    @Test
    void nonPkPayloadIsNotAValidOfficeDocument() {
        byte[] plain = "just plain text".getBytes(StandardCharsets.UTF_8);
        byte[] zipMagic = new byte[] {'P', 'K', 3, 4};

        Assertions.assertEquals("user file is not a valid office document",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.docxToMarkdown(plain)).getMessage());
        Assertions.assertEquals("user file is not a valid office document",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.xlsxSheetsToCsvs(plain)).getMessage());
        Assertions.assertEquals("user file is not a valid office document",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.docToMarkdown(zipMagic)).getMessage());
        Assertions.assertEquals("user file is not a valid office document",
                Assertions.assertThrows(ValidationException.class,
                        () -> OfficeTextExtractor.xlsSheetsToCsvs(zipMagic)).getMessage());
    }

    private interface WorkbookBuilder {
        void build(HSSFWorkbook workbook) throws Exception;
    }

    private static byte[] xlsWorkbook(WorkbookBuilder builder) throws Exception {
        try (HSSFWorkbook workbook = new HSSFWorkbook()) {
            builder.build(workbook);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static String docxDocument(String body) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<w:document xmlns:w=\"" + NS_W + "\" xmlns:r=\"" + NS_OR + "\"><w:body>"
                + body + "</w:body></w:document>";
    }

    private static String sheet(String rows) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<worksheet xmlns=\"" + NS_X + "\"><sheetData>" + rows + "</sheetData></worksheet>";
    }

    private static String workbook(String sheets) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<workbook xmlns=\"" + NS_X + "\" xmlns:r=\"" + NS_OR + "\"><sheets>"
                + sheets + "</sheets></workbook>";
    }

    private static String rels(String relationships) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Relationships xmlns=\"" + NS_R + "\">" + relationships + "</Relationships>";
    }

    private static String rel(String id, String target) {
        return "<Relationship Id=\"" + id + "\""
                + " Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\""
                + " Target=\"" + target + "\"/>";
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
