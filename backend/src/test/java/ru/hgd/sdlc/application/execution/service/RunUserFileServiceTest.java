package ru.hgd.sdlc.application.execution.service;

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
        Assertions.assertEquals(".hgsdlc/user_ctx/spec.md", stored.getFirst().entry());
        Assertions.assertEquals("spec.md", stored.getFirst().name());
        Assertions.assertEquals(raw.length, stored.getFirst().sizeBytes());
        Assertions.assertEquals(ChecksumUtil.sha256(raw), stored.getFirst().sha256());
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
    void docxIsStoredAsTextExtractAndRawOriginalIsNotKept() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxBody("Requirements text")));

        service().storeUserFiles(tempDir, List.of(file("requirements.docx", docx)));

        Assertions.assertEquals("Requirements text\n",
                new String(readStoredFile("requirements.docx.txt"), StandardCharsets.UTF_8));
        List<String> storedNames;
        try (var files = Files.list(tempDir.resolve(".hgsdlc/user_ctx"))) {
            storedNames = files.map(path -> path.getFileName().toString()).toList();
        }
        Assertions.assertEquals(List.of("requirements.docx.txt"), storedNames);
    }

    @Test
    void xlsxIsStoredAsTsvExtract() throws Exception {
        byte[] xlsx = zip(
                entry("xl/workbook.xml", "<workbook xmlns=\"" + NS_X
                        + "\"><sheets><sheet name=\"Data\" sheetId=\"1\"/></sheets></workbook>"),
                entry("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"" + NS_X
                        + "\"><sheetData><row r=\"1\"><c r=\"A1\"><v>42</v></c></row></sheetData></worksheet>")
        );

        service().storeUserFiles(tempDir, List.of(file("data.xlsx", xlsx)));

        Assertions.assertEquals("## sheet: Data\n42\n",
                new String(readStoredFile("data.xlsx.csv"), StandardCharsets.UTF_8));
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
                ".hgsdlc/user_ctx/c.xlsx.csv"
        ), stored.stream().map(RunUserFileService.StoredUserFile::entry).toList());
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
        for (String name : List.of("virus.exe", "notes.doc", "noext")) {
            ValidationException ex = Assertions.assertThrows(ValidationException.class,
                    () -> service().storeUserFiles(tempDir, List.of(file(name, "x"))));
            Assertions.assertEquals(
                    "unsupported user file type: " + name + " (allowed: md, txt, docx, xlsx)",
                    ex.getMessage());
        }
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

        Assertions.assertEquals(".hgsdlc/user_ctx/caf\u00e9.md", stored.getFirst().entry());
        Assertions.assertEquals("caf\u00e9.md", stored.getFirst().name());
        Assertions.assertTrue(Files.exists(tempDir.resolve(".hgsdlc/user_ctx/caf\u00e9.md")));
    }

    @Test
    void docxAndDerivedDocxTxtRejectedAsDuplicate() throws Exception {
        byte[] docx = zip(entry("word/document.xml", docxBody("x")));

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir, List.of(
                        file("a.docx", docx),
                        file("a.docx.txt", "text")
                )));

        Assertions.assertEquals("duplicate user file name: a.docx.txt", ex.getMessage());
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
    void nonPkOfficePayloadRejected() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> service().storeUserFiles(tempDir,
                        List.of(file("notes.docx", "hello".getBytes(StandardCharsets.UTF_8)))));

        Assertions.assertEquals("user file is not a valid office document: notes.docx", ex.getMessage());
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
        RunEntity run = runWithManifest("[\".hgsdlc/user_ctx/requirements.docx.txt\", \".hgsdlc/user_ctx/data.xlsx.csv\"]");
        stubSecureRead(".hgsdlc/user_ctx/requirements.docx.txt", 10, "req");
        stubSecureRead(".hgsdlc/user_ctx/data.xlsx.csv", 10, "data");

        List<RunUserFileService.UserFilePromptEntry> entries = service().resolvePromptEntries(run);

        Assertions.assertEquals(List.of("requirements.docx", "data.xlsx"),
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
