package ru.hgd.sdlc.application.execution.service;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

class RunUserFileServiceTest {

    private static final String NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String NS_X = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    @TempDir
    Path tempDir;

    private final WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    private final RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

    private RunUserFileService service() {
        return new RunUserFileService(new WorkspaceFs(new DefaultWorkspaceAdapter()), workspacePort, runWorkspacePaths);
    }

    @Test
    void mdFileIsStoredNormalizedWithoutBomAndWithLfLineEndings() {
        byte[] raw = "\uFEFF# Spec\r\n\r\nBody\r\n".getBytes(StandardCharsets.UTF_8);

        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file("spec.md", raw)));

        Assertions.assertEquals(
                "# Spec\n\nBody\n",
                new String(readStoredFile("spec.md"), StandardCharsets.UTF_8)
        );
        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/spec.md"), stored.getFirst().entries());
        Assertions.assertEquals("spec.md", stored.getFirst().name());
        Assertions.assertEquals(raw.length, stored.getFirst().sizeBytes());
        Assertions.assertEquals(ChecksumUtil.sha256(raw), stored.getFirst().sha256());
    }

    @Test
    void preparationRetainsOriginalTextAndOfficeBytesWithoutWritingToTheWorkspace() throws Exception {
        byte[] text = "\uFEFF# Spec\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] docx = zip(entry("word/document.xml", docxBody("Requirements text")));
        byte[] xlsx = zip(
                entry("xl/workbook.xml", "<workbook xmlns=\"" + NS_X
                        + "\"><sheets><sheet name=\"Data\" sheetId=\"1\"/></sheets></workbook>"),
                entry("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"" + NS_X
                        + "\"><sheetData><row r=\"1\"><c r=\"A1\"><v>7</v></c></row></sheetData></worksheet>")
        );
        var service = service();
        var prepared = service.prepareUserFiles(List.of(
                file("spec.md", text), file("requirements.docx", docx), file("report.xlsx", xlsx)));

        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
        Assertions.assertEquals(List.of("spec.md", "requirements.docx", "report.xlsx"),
                prepared.stream().map(RunUserFileService.PreparedUserFile::name).toList());
        Assertions.assertArrayEquals(text, prepared.get(0).originalBytes());
        Assertions.assertArrayEquals(docx, prepared.get(1).originalBytes());
        Assertions.assertArrayEquals(xlsx, prepared.get(2).originalBytes());
        prepared.getFirst().originalBytes()[0] = 0;
        Assertions.assertArrayEquals(text, prepared.getFirst().originalBytes());

        var stored = service.materializeUserFiles(tempDir, prepared);
        Assertions.assertEquals(List.of(ChecksumUtil.sha256(text), ChecksumUtil.sha256(docx), ChecksumUtil.sha256(xlsx)),
                stored.stream().map(RunUserFileService.StoredUserFile::sha256).toList());
        Assertions.assertEquals("# Spec\n", new String(readStoredFile("spec.md"), StandardCharsets.UTF_8));
        Assertions.assertEquals("Requirements text\n\n",
                new String(readStoredFile("requirements.docx.md"), StandardCharsets.UTF_8));
        Assertions.assertEquals("7\n", new String(readStoredFile("Data.report.csv"), StandardCharsets.UTF_8));
    }

    @Test
    void textFamilyFormatsAreStoredAsNormalizedText() throws Exception {
        List<RunUserFileService.StoredUserFile> stored = service().storeUserFiles(tempDir, List.of(
                file("config.json", "{\"a\": 1}\r\n"),
                file("data.xml", "<root>\r\n</root>\n"),
                file("schema.xsd", "<xs:schema/>\n"),
                file("pipeline.yaml", "steps:\r\n  - run\n"),
                file("compose.yml", "version: '3'\n")
        ));

        Assertions.assertEquals("{\"a\": 1}\n",
                new String(readStoredFile("config.json"), StandardCharsets.UTF_8));
        Assertions.assertEquals("<root>\n</root>\n",
                new String(readStoredFile("data.xml"), StandardCharsets.UTF_8));
        Assertions.assertEquals("<xs:schema/>\n",
                new String(readStoredFile("schema.xsd"), StandardCharsets.UTF_8));
        Assertions.assertEquals("steps:\n  - run\n",
                new String(readStoredFile("pipeline.yaml"), StandardCharsets.UTF_8));
        Assertions.assertEquals("version: '3'\n",
                new String(readStoredFile("compose.yml"), StandardCharsets.UTF_8));
        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/config.json"), stored.get(0).entries());
    }

    @Test
    void invalidUtf8SpreadsheetLikeTextIsRejected() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(file("bad.xml",
                        new byte[] {'a', (byte) 0xc3, (byte) 0x28}))));

        Assertions.assertEquals("user file is not valid UTF-8 text: bad.xml", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void invalidUtf8TextIsRejectedWithoutTouchingTheFilesystem() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(file("bad.md",
                        new byte[] {'a', (byte) 0xc3, (byte) 0x28}))));

        Assertions.assertEquals("user file is not valid UTF-8 text: bad.md", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void docxIsStoredAsMarkdownExtractAndRawOriginalIsNotKept() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxBody("Requirements text")));

        service().storeUserFiles(tempDir, List.of(file("requirements.docx", docx)));

        Assertions.assertEquals("Requirements text\n\n",
                new String(readStoredFile("requirements.docx.md"), StandardCharsets.UTF_8));
        List<String> storedNames;
        try (var files = Files.list(tempDir.resolve(".hgsdlc/user_ctx"))) {
            storedNames = files.map(path -> path.getFileName().toString()).toList();
        }
        Assertions.assertEquals(List.of("requirements.docx.md"), storedNames);
    }

    @Test
    void docIsStoredAsMarkdownExtract() throws Exception {
        byte[] doc;
        try (var input = getClass().getResourceAsStream("/attachments/sample-word.doc")) {
            Assertions.assertNotNull(input);
            doc = input.readAllBytes();
        }

        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file("notes.doc", doc)));

        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/notes.doc.md"), stored.getFirst().entries());
        Assertions.assertTrue(new String(readStoredFile("notes.doc.md"), StandardCharsets.UTF_8)
                .contains("First heading line"));
    }

    @Test
    void xlsSheetsAreStoredAsPerSheetCsvs() throws Exception {
        byte[] xls = xlsWorkbook(workbook -> {
            workbook.createSheet("Data").createRow(0).createCell(0).setCellValue(42);
            workbook.createSheet("Calc").createRow(0).createCell(0).setCellValue("a,b");
        });

        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file("report.xls", xls)));

        Assertions.assertEquals(List.of(
                ".hgsdlc/user_ctx/Data.report.csv",
                ".hgsdlc/user_ctx/Calc.report.csv"
        ), stored.getFirst().entries());
        Assertions.assertEquals("42\n", new String(readStoredFile("Data.report.csv"), StandardCharsets.UTF_8));
        Assertions.assertEquals("\"a,b\"\n", new String(readStoredFile("Calc.report.csv"), StandardCharsets.UTF_8));
        Assertions.assertEquals("report.xls", stored.getFirst().name());
        Assertions.assertEquals(xls.length, stored.getFirst().sizeBytes());
    }

    @Test
    void xlsxSheetsAreStoredAsSanitizedPerSheetCsvs() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", "<workbook xmlns=\"" + NS_X
                        + "\"><sheets><sheet name=\"Re/port:1\" sheetId=\"1\"/></sheets></workbook>"),
                entry("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"" + NS_X
                        + "\"><sheetData><row r=\"1\"><c r=\"A1\"><v>7</v></c></row></sheetData></worksheet>")
        );

        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file("report.xlsx", xlsx)));

        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/Re_port_1.report.csv"),
                stored.getFirst().entries());
        Assertions.assertEquals("7\n",
                new String(readStoredFile("Re_port_1.report.csv"), StandardCharsets.UTF_8));
    }

    @Test
    void sanitizedSheetCollisionInsideOneWorkbookGetsSuffix() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", "<workbook xmlns=\"" + NS_X
                        + "\"><sheets><sheet name=\"A/\" sheetId=\"1\"/><sheet name=\"A:\" sheetId=\"2\"/>"
                        + "</sheets></workbook>"),
                entry("xl/worksheets/sheet1.xml", worksheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row>")),
                entry("xl/worksheets/sheet2.xml", worksheet("<row r=\"1\"><c r=\"A1\"><v>2</v></c></row>"))
        );

        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file("wb.xlsx", xlsx)));

        Assertions.assertEquals(List.of(
                ".hgsdlc/user_ctx/A_.wb.csv",
                ".hgsdlc/user_ctx/A_~2.wb.csv"
        ), stored.getFirst().entries());
        Assertions.assertEquals("2\n",
                new String(readStoredFile("A_~2.wb.csv"), StandardCharsets.UTF_8));
    }

    @Test
    void crossWorkbookSheetCollisionRejected() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", "<workbook xmlns=\"" + NS_X
                        + "\"><sheets><sheet name=\"Data\" sheetId=\"1\"/></sheets></workbook>"),
                entry("xl/worksheets/sheet1.xml", worksheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row>"))
        );
        byte[] xls = xlsWorkbook(workbook ->
                workbook.createSheet("Data").createRow(0).createCell(0).setCellValue(2));

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(
                        file("data.xlsx", xlsx),
                        file("data.xls", xls)
                )));

        Assertions.assertEquals("duplicate user file name: data.xls", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void workbookBaseTooLongForSheetArtifactsRejected() {
        String longBase = "b".repeat(195);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(file(longBase + ".xlsx",
                        zip(entry("xl/worksheets/sheet1.xml",
                                worksheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row>")))))));

        Assertions.assertEquals("user file name too long for worksheet artifacts: " + longBase,
                ex.getMessage());
    }

    @Test
    void sheetNameBudgetTruncatesInUtf16UnitsWithoutSplittingSurrogates() throws Exception {
        String base = "b".repeat(190);
        byte[] xlsx = zip(
                entry("xl/workbook.xml", "<workbook xmlns=\"" + NS_X
                        + "\"><sheets><sheet name=\"😀😀😀😀😀\" sheetId=\"1\"/></sheets></workbook>"),
                entry("xl/worksheets/sheet1.xml", worksheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row>"))
        );

        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file(base + ".xlsx", xlsx)));

        String storedName = stored.getFirst().entries().getFirst()
                .substring(".hgsdlc/user_ctx/".length());
        Assertions.assertTrue(storedName.length() <= 200, storedName);
        Assertions.assertTrue(storedName.startsWith("😀😀"), storedName);
        Assertions.assertEquals("1\n", new String(readStoredFile(storedName), StandardCharsets.UTF_8));
    }

    @Test
    void storedEntriesKeepRequestOrderPrefixAndExtractPaths() throws Exception {
        byte[] xlsx = zip(
                entry("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"" + NS_X
                        + "\"><sheetData><row r=\"1\"><c r=\"A1\"><v>1</v></c></row></sheetData></worksheet>")
        );

        List<RunUserFileService.StoredUserFile> stored = service().storeUserFiles(tempDir, List.of(
                file("b.txt", "two"),
                file("a.md", "# one"),
                file("c.xlsx", xlsx)
        ));

        Assertions.assertEquals(List.of(
                ".hgsdlc/user_ctx/b.txt",
                ".hgsdlc/user_ctx/a.md",
                ".hgsdlc/user_ctx/Sheet 1.c.csv"
        ), stored.stream().flatMap(file -> file.entries().stream()).toList());
        Assertions.assertEquals(List.of("b.txt", "a.md", "c.xlsx"),
                stored.stream().map(RunUserFileService.StoredUserFile::name).toList());
        Assertions.assertEquals(ChecksumUtil.sha256("two".getBytes(StandardCharsets.UTF_8)),
                stored.get(0).sha256());
    }

    @Test
    void tooManyFilesRejected() {
        List<UserFilePayload> files = new ArrayList<>();
        for (int index = 0; index < 11; index++) {
            files.add(file("f" + index + ".md", "x"));
        }

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, files));

        Assertions.assertEquals("too many user files (max 10)", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void oversizedBase64RejectedBeforeDecode() {
        UserFilePayload big = new UserFilePayload("big.md", "A".repeat(7_000_001));

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(big)));

        Assertions.assertEquals("user file too large: big.md (max 5 MB)", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void decodedFileAbovePerFileCapRejected() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir,
                        List.of(file("big.md", "a".repeat(5 * 1024 * 1024 + 1)))));

        Assertions.assertEquals("user file too large: big.md (max 5 MB)", ex.getMessage());
    }

    @Test
    void decodedTotalAboveCapRejected() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(
                        file("one.md", "a".repeat(4 * 1024 * 1024)),
                        file("two.md", "b".repeat(4 * 1024 * 1024)),
                        file("three.md", "c".repeat(3 * 1024 * 1024))
                )));

        Assertions.assertEquals("user files exceed total size limit (max 10 MB)", ex.getMessage());
    }

    @Test
    void unsupportedExtensionsRejected() {
        for (String name : List.of("virus.exe", "image.png", "noext")) {
            ValidationException ex = Assertions.assertThrows(ValidationException.class,
                    () -> service().storeUserFiles(tempDir, List.of(file(name, "x"))));
            Assertions.assertEquals(
                    "unsupported user file type: " + name
                            + " (allowed: md, txt, json, xml, xsd, yaml, yml, csv, docx, doc, xlsx, xls)",
                    ex.getMessage());
        }
    }

    @Test
    void csvAttachmentProducedBySpreadsheetFlatteningIsAccepted() {
        List<RunUserFileService.StoredUserFile> stored = service().storeUserFiles(tempDir,
                List.of(file("Sheet1.data.csv", "a,b\n1,2\n")));

        Assertions.assertEquals(1, stored.size());
        Assertions.assertEquals(".hgsdlc/user_ctx/Sheet1.data.csv", stored.getFirst().entries().getFirst());
    }

    @Test
    void invalidFileNamesRejected() {
        List<String> names = List.of(
                "a/b.md",
                "a\\b.md",
                ".",
                "..",
                ".hidden.md",
                "na\u0000me.md",
                "con\u0001trol.md",
                "cf\u200Emark.md",
                "bi\u061Cdi.md",
                "in:file.md",
                "x".repeat(201) + ".md"
        );
        for (String name : names) {
            ValidationException ex = Assertions.assertThrows(ValidationException.class,
                    () -> service().storeUserFiles(tempDir, List.of(file(name, "x"))));
            Assertions.assertEquals("invalid user file name: " + name, ex.getMessage());
        }
    }

    @Test
    void nfcAndNfdPairRejectedAsDuplicate() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(
                        file("caf\u00e9.md", "a"),
                        file("cafe\u0301.md", "b")
                )));

        Assertions.assertEquals("duplicate user file name: caf\u00e9.md", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void nfdNameIsStoredNormalizedToNfc() throws Exception {
        List<RunUserFileService.StoredUserFile> stored =
                service().storeUserFiles(tempDir, List.of(file("cafe\u0301.md", "a")));

        Assertions.assertEquals(".hgsdlc/user_ctx/caf\u00e9.md", stored.getFirst().entries().getFirst());
        Assertions.assertEquals("caf\u00e9.md", stored.getFirst().name());
        Assertions.assertTrue(Files.exists(tempDir.resolve(".hgsdlc/user_ctx/caf\u00e9.md")));
    }

    @Test
    void docxAndDerivedDocxMdRejectedAsDuplicate() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxBody("x")));

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(
                        file("a.docx", docx),
                        file("a.docx.md", "text")
                )));

        Assertions.assertEquals("duplicate user file name: a.docx.md", ex.getMessage());
    }

    @Test
    void undecodableOrNullBase64Rejected() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir,
                        List.of(new UserFilePayload("x.md", "!!!not-base64!!!"))));
        Assertions.assertEquals("invalid content_base64 for user file: x.md", ex.getMessage());

        ValidationException nullContent = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(new UserFilePayload("x.md", null))));
        Assertions.assertEquals("invalid content_base64 for user file: x.md", nullContent.getMessage());
    }

    @Test
    void emptyBase64RejectedInsteadOfCreatingZeroByteAttachment() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(new UserFilePayload("notes.md", ""))));

        Assertions.assertEquals("invalid content_base64 for user file: notes.md", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void nullUserFileEntryRejectedInsteadOfDropped() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, java.util.Arrays.asList(null, file("a.md", "x"))));

        Assertions.assertEquals("invalid content_base64 for user file: null", ex.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void nonPkOfficePayloadRejected() {
        byte[] ole2Magic = new byte[] {
                (byte) 0xD0, (byte) 0xCF, (byte) 0x11, (byte) 0xE0,
                (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0, 1, 2, 3};

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir,
                        List.of(file("notes.docx", "hello".getBytes(StandardCharsets.UTF_8)))));
        Assertions.assertEquals("user file is not a valid office document: notes.docx", ex.getMessage());

        ValidationException ole2InDocx = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(file("notes.docx", ole2Magic))));
        Assertions.assertEquals("user file is not a valid office document: notes.docx",
                ole2InDocx.getMessage());

        ValidationException zipInDoc = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(file("notes.doc",
                        new byte[] {'P', 'K', 3, 4, 0, 1, 2, 3}))));
        Assertions.assertEquals("user file is not a valid office document: notes.doc",
                zipInDoc.getMessage());
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void nullOrEmptyListWritesNothing() {
        Assertions.assertEquals(List.of(), service().storeUserFiles(tempDir, null));
        Assertions.assertEquals(List.of(), service().storeUserFiles(tempDir, List.of()));
        Assertions.assertTrue(Files.notExists(tempDir.resolve(".hgsdlc")));
    }

    @Test
    void parseManifestEntriesIsTolerant() {
        Assertions.assertEquals(List.of(), RunUserFileService.parseManifestEntries(null));
        Assertions.assertEquals(List.of(), RunUserFileService.parseManifestEntries(""));
        Assertions.assertEquals(List.of(), RunUserFileService.parseManifestEntries("   "));
        Assertions.assertEquals(List.of(), RunUserFileService.parseManifestEntries("not json"));
        Assertions.assertEquals(List.of(), RunUserFileService.parseManifestEntries("{\"a\":1}"));
        Assertions.assertEquals(List.of(".hgsdlc/user_ctx/a.md", "b"),
                RunUserFileService.parseManifestEntries(
                        "[\".hgsdlc/user_ctx/a.md\", 7, null, \"\", \"b\"]"));
    }

    @Test
    void resolvePromptEntriesInlinesSmallFile() {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/spec.md\"]");
        stubSecureRead(".hgsdlc/user_ctx/spec.md", 3000L, "content");

        List<RunUserFileService.UserFilePromptEntry> entries = service().resolvePromptEntries(run);

        Assertions.assertEquals(1, entries.size());
        RunUserFileService.UserFilePromptEntry entry = entries.getFirst();
        Assertions.assertEquals("spec.md", entry.name());
        Assertions.assertEquals(".hgsdlc/user_ctx/spec.md", entry.path());
        Assertions.assertEquals("content", entry.content());
        Assertions.assertEquals(3000L, entry.sizeBytes());
        Assertions.assertFalse(entry.truncated());
    }

    @Test
    void resolvePromptEntriesDegradesCappedReadToRefLine() {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/big.md\"]");
        // real adapter contract for an over-cap read: empty content, size = read limit + 1
        stubSecureRead(".hgsdlc/user_ctx/big.md", 32 * 1024 + 2L, "");

        RunUserFileService.UserFilePromptEntry entry =
                service().resolvePromptEntries(run).getFirst();

        Assertions.assertNull(entry.content());
        Assertions.assertEquals("big.md", entry.name());
        Assertions.assertEquals(".hgsdlc/user_ctx/big.md", entry.path());
        Assertions.assertFalse(entry.truncated());
    }

    @Test
    void resolvePromptEntriesTruncatesAt8192CharsWithoutSplittingSurrogatePairs() {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/big.md\"]");
        String text = "a".repeat(8191) + "😀" + "b".repeat(100);
        stubSecureRead(".hgsdlc/user_ctx/big.md", text.length(), text);

        RunUserFileService.UserFilePromptEntry entry =
                service().resolvePromptEntries(run).getFirst();

        Assertions.assertEquals("a".repeat(8191), entry.content());
        Assertions.assertTrue(entry.truncated());
    }

    @Test
    void resolvePromptEntriesDegradesToRefLinesWhenTotalBudgetIsExhausted() {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/a.md\", \".hgsdlc/user_ctx/b.md\", \".hgsdlc/user_ctx/c.md\"]");
        stubSecureRead(".hgsdlc/user_ctx/a.md", 16_400, "é".repeat(9_000));
        stubSecureRead(".hgsdlc/user_ctx/b.md", 100, "b".repeat(100));
        stubSecureRead(".hgsdlc/user_ctx/c.md", 10, "c");

        List<RunUserFileService.UserFilePromptEntry> entries = service().resolvePromptEntries(run);

        Assertions.assertEquals(3, entries.size());
        Assertions.assertEquals(8_192, entries.get(0).content().length());
        Assertions.assertTrue(entries.get(0).truncated());
        Assertions.assertNull(entries.get(1).content());
        Assertions.assertNull(entries.get(2).content());
        Assertions.assertEquals(".hgsdlc/user_ctx/b.md", entries.get(1).path());
    }

    @Test
    void resolvePromptEntriesSkipsEscapingManifestEntry() throws Exception {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/../../../../etc/passwd\"]");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.any(RunEntity.class)))
                .thenReturn(tempDir);

        List<RunUserFileService.UserFilePromptEntry> entries = service().resolvePromptEntries(run);

        Assertions.assertEquals(List.of(), entries);
        Mockito.verify(workspacePort, Mockito.never())
                .readFileSecurely(Mockito.any(), Mockito.any(), Mockito.anyLong());
    }

    @Test
    void resolvePromptEntriesFallsBackToRefLineWhenReadFails() throws Exception {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/spec.md\"]");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        Mockito.when(workspacePort.readFileSecurely(Mockito.eq(tempDir), Mockito.any(Path.class), Mockito.anyLong()))
                .thenThrow(new WorkspacePort.SecureFileAccessUnavailableException());

        RunUserFileService.UserFilePromptEntry entry =
                service().resolvePromptEntries(run).getFirst();

        Assertions.assertNull(entry.content());
        Assertions.assertEquals(".hgsdlc/user_ctx/spec.md", entry.path());
        Assertions.assertEquals("spec.md", entry.name());
    }

    @Test
    void resolvePromptEntriesIgnoresNonUserCtxManifestEntries() {
        RunEntity run = runWithManifest("[\"nodes/ai/spec.json\", \".hgsdlc/user_ctx/a.md\"]");
        stubSecureRead(".hgsdlc/user_ctx/a.md", 5, "abc");

        List<RunUserFileService.UserFilePromptEntry> entries = service().resolvePromptEntries(run);

        Assertions.assertEquals(1, entries.size());
        Assertions.assertEquals(".hgsdlc/user_ctx/a.md", entries.getFirst().path());
    }

    @Test
    void resolvePromptEntriesDerivesDisplayNamesFromExtractSuffixes() {
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/requirements.docx.txt\", \".hgsdlc/user_ctx/data.xlsx.csv\", "
                + "\".hgsdlc/user_ctx/spec.docx.md\", \".hgsdlc/user_ctx/notes.doc.md\", \".hgsdlc/user_ctx/Data.data.csv\"]");
        stubSecureRead(".hgsdlc/user_ctx/requirements.docx.txt", 10, "req");
        stubSecureRead(".hgsdlc/user_ctx/data.xlsx.csv", 10, "data");
        stubSecureRead(".hgsdlc/user_ctx/spec.docx.md", 10, "spec");
        stubSecureRead(".hgsdlc/user_ctx/notes.doc.md", 10, "notes");
        stubSecureRead(".hgsdlc/user_ctx/Data.data.csv", 10, "sheet");

        List<RunUserFileService.UserFilePromptEntry> entries = service().resolvePromptEntries(run);

        Assertions.assertEquals(List.of(
                        "requirements.docx", "data.xlsx", "spec.docx", "notes.doc", "Data.data.csv"),
                entries.stream().map(RunUserFileService.UserFilePromptEntry::name).toList());
    }

    private byte[] readStoredFile(String name) {
        try {
            return Files.readAllBytes(tempDir.resolve(".hgsdlc").resolve("user_ctx").resolve(name));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void stubSecureRead(String entry, long size, String content) {
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.any(RunEntity.class))).thenReturn(tempDir);
        try {
            Mockito.when(workspacePort.readFileSecurely(
                            tempDir,
                            tempDir.resolve(entry).normalize(),
                            32 * 1024 + 1L))
                    .thenReturn(new WorkspacePort.SecureReadResult(size, content.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private RunEntity runWithManifest(String manifestJson) {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .contextFileManifestJson(manifestJson)
                .build();
    }

    private static UserFilePayload file(String name, String content) {
        return file(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static UserFilePayload file(String name, byte[] content) {
        return new UserFilePayload(name, Base64.getEncoder().encodeToString(content));
    }

    private static String docxBody(String paragraphText) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<w:document xmlns:w=\"" + NS_W + "\"><w:body><w:p><w:r><w:t>"
                + paragraphText
                + "</w:t></w:r></w:p></w:body></w:document>";
    }

    private static String worksheet(String rows) {
        return "<worksheet xmlns=\"" + NS_X + "\"><sheetData>" + rows + "</sheetData></worksheet>";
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

    private record ZipEntryBytes(String name, byte[] content) {}

    private static ZipEntryBytes entry(String name, String content) {
        return new ZipEntryBytes(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] zip(ZipEntryBytes... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zipStream = new ZipOutputStream(out)) {
            for (ZipEntryBytes entry : entries) {
                zipStream.putNextEntry(new ZipEntry(entry.name()));
                zipStream.write(entry.content());
                zipStream.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
