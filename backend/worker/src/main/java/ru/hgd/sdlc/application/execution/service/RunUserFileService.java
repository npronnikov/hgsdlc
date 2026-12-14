package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation.PreparedUserFile;
import ru.hgd.sdlc.application.execution.support.RunUserFileManifest;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import static ru.hgd.sdlc.application.execution.support.RunUserFileManifest.USER_CTX_PREFIX;

@Service
public class RunUserFileService {

    private static final Logger log = LoggerFactory.getLogger(RunUserFileService.class);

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
            List<String> manifestEntries = new ArrayList<>(file.entries().size());
            for (var entry : file.entries()) {
                write.accept(userCtxDirectory.resolve(entry.storedName()), entry.bytes());
                manifestEntries.add(USER_CTX_PREFIX + entry.storedName());
            }
            byte[] originalBytes = file.originalBytes();
            stored.add(new StoredUserFile(manifestEntries, file.name(), originalBytes.length,
                    ChecksumUtil.sha256(originalBytes)));
        }
        return stored;
    }

    public List<UserFilePromptEntry> resolvePromptEntries(RunEntity run) {
        List<String> entries = RunUserFileManifest.parseUserFileEntries(run.getContextFileManifestJson());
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

    public record StoredUserFile(List<String> entries, String name, long sizeBytes, String sha256) {}

    public record UserFilePromptEntry(String name, String path, String content, long sizeBytes, boolean truncated) {}
}
