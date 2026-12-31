package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public record GateDiffResult(
        UUID gateId,
        UUID runId,
        String path,
        String patch,
        String originalContent,
        String modifiedContent,
        boolean binary,
        boolean tooLarge,
        boolean deleted,
        String repositoryAlias,
        String filePath,
        String baseSha,
        String headSha,
        boolean workingTree,
        RunArtifactContext artifactContext
) {
    public static final class ReviewHeadChanged extends RuntimeException {
        public ReviewHeadChanged() {
            super("Review comparison changed");
        }
    }

    public static String runScopePath(String path) {
        return path.startsWith(".hgsdlc/") ? path : ".hgsdlc/" + path;
    }

    public GateDiffResult withFlags(boolean isBinary, boolean isDeleted) {
        return new GateDiffResult(gateId, runId, path, patch, originalContent, modifiedContent, isBinary, tooLarge,
                isDeleted, repositoryAlias, filePath, baseSha, headSha, workingTree, artifactContext);
    }

    /** Hash the same full BASE/HEAD text used by comment selection, independently of patch truncation. */
    public String contentSha256() {
        return binary || tooLarge || deleted ? null : ChecksumUtil.sha256(modifiedContent);
    }

    public String baseContentSha256() {
        return binary || tooLarge || repositoryAlias == null ? null : ChecksumUtil.sha256(originalContent);
    }

    public record BoundedPatch(String text, boolean truncated) {}

    public BoundedPatch boundedPatch(boolean binaryChange) {
        if (binaryChange || tooLarge) return new BoundedPatch("", tooLarge);
        String text = patch == null ? "" : patch;
        if (artifactContext != null && text.isEmpty() && modifiedContent != null) {
            // Run-scope files have a snapshot but no Git patch. Expose source lines with no synthetic offsets.
            text = modifiedContent;
        }
        int limit = 128 * 1024;
        if (text.getBytes(StandardCharsets.UTF_8).length <= limit) return new BoundedPatch(text, false);
        int start = 0;
        while (start < text.length()) {
            int newline = text.indexOf('\n', start);
            if (newline < 0 || newline - start >= limit) break;
            int bytes = text.substring(start, newline + 1).getBytes(StandardCharsets.UTF_8).length;
            if (bytes > limit) break;
            limit -= bytes;
            start = newline + 1;
        }
        return new BoundedPatch(text.substring(0, start), true);
    }

    public GateDiffResult(UUID gateId, UUID runId, String path, String patch,
            String originalContent, String modifiedContent, boolean binary, boolean tooLarge, boolean deleted,
            String repositoryAlias, String filePath, String baseSha, String headSha, boolean workingTree) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, binary, tooLarge, deleted,
                repositoryAlias, filePath, baseSha, headSha, workingTree, null);
    }

    public GateDiffResult(UUID gateId, UUID runId, String path, String patch,
            String originalContent, String modifiedContent, boolean binary, boolean tooLarge, boolean deleted) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, binary, tooLarge, deleted,
                null, null, null, null, false);
    }

    public GateDiffResult(
            UUID gateId,
            UUID runId,
            String path,
            String patch,
            String originalContent,
            String modifiedContent
    ) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, false, false, false);
    }

    public GateDiffResult(
            UUID gateId,
            UUID runId,
            String path,
            String patch,
            String originalContent,
            String modifiedContent,
            boolean binary,
            boolean tooLarge
    ) {
        this(gateId, runId, path, patch, originalContent, modifiedContent, binary, tooLarge, false);
    }
}
