package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class WorkspaceFs {
    // Keep checksum memory bounded even when run-scope artifacts are large.
    private static final int CHECKSUM_CHUNK_BYTES = 65_536;
    private static final String RAW_CHECKSUM_PREFIX = "sha256-bytes-v1:";
    private static final String LEGACY_CHECKSUM_SEPARATOR = ":sha256-utf8-v0:";
    private static final Pattern RUN_SCOPE_CHECKSUM_PATTERN = Pattern.compile(
            "^sha256-bytes-v1:([0-9a-fA-F]{64}):sha256-utf8-v0:([0-9a-fA-F]{64})$"
    );
    private static final Pattern UNVERSIONED_CHECKSUM_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    private final WorkspacePort workspacePort;

    public WorkspaceFs(WorkspacePort workspacePort) {
        this.workspacePort = workspacePort;
    }

    public boolean exists(Path path) {
        return workspacePort.exists(path);
    }

    public String fileChecksumOrNull(Path path) {
        if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long offset = 0L;
            while (true) {
                WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(path, offset, CHECKSUM_CHUNK_BYTES);
                if (chunk.bytesRead() <= 0) {
                    break;
                }
                digest.update(chunk.data(), 0, chunk.bytesRead());
                offset = chunk.normalizedOffset() + chunk.bytesRead();
                if (offset >= chunk.fileLength()) {
                    break;
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file checksum: " + path);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    /**
     * Versioned run-scope checksum. The raw digest is authoritative for newly captured snapshots; the legacy
     * decoded-UTF-8 digest is retained only so in-flight snapshots written by older releases remain comparable.
     * Both digests are calculated in bounded chunks.
     */
    public String runScopeChecksumOrNull(Path path) {
        if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return null;
        }
        try {
            MessageDigest rawDigest = MessageDigest.getInstance("SHA-256");
            MessageDigest legacyUtf8Digest = MessageDigest.getInstance("SHA-256");
            var decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            ByteBuffer undecoded = ByteBuffer.allocate(CHECKSUM_CHUNK_BYTES + 4);
            long offset = 0L;
            while (true) {
                WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(path, offset, CHECKSUM_CHUNK_BYTES);
                if (chunk.bytesRead() <= 0) {
                    break;
                }
                rawDigest.update(chunk.data(), 0, chunk.bytesRead());
                undecoded.put(chunk.data(), 0, chunk.bytesRead());
                undecoded.flip();
                updateDecodedUtf8Digest(decoder, undecoded, false, legacyUtf8Digest);
                undecoded.compact();
                offset = chunk.normalizedOffset() + chunk.bytesRead();
                if (offset >= chunk.fileLength()) {
                    break;
                }
            }
            undecoded.flip();
            updateDecodedUtf8Digest(decoder, undecoded, true, legacyUtf8Digest);
            flushDecodedUtf8Digest(decoder, legacyUtf8Digest);
            return RAW_CHECKSUM_PREFIX + HexFormat.of().formatHex(rawDigest.digest())
                    + LEGACY_CHECKSUM_SEPARATOR + HexFormat.of().formatHex(legacyUtf8Digest.digest());
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file checksum: " + path);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    public static boolean runScopeChecksumsMatch(String baselineChecksum, String currentChecksum) {
        if (baselineChecksum == null || currentChecksum == null) {
            return baselineChecksum == null && currentChecksum == null;
        }
        if (!baselineChecksum.equals(baselineChecksum.strip())
                || !currentChecksum.equals(currentChecksum.strip())
                || baselineChecksum.isBlank()
                || currentChecksum.isBlank()) {
            return false;
        }
        VersionedRunScopeChecksum baseline = parseRunScopeChecksum(baselineChecksum);
        VersionedRunScopeChecksum current = parseRunScopeChecksum(currentChecksum);
        if (baseline != null && current != null) {
            return baseline.rawBytes().equalsIgnoreCase(current.rawBytes());
        }
        if (baseline != null) {
            return baseline.matchesLegacyToken(currentChecksum);
        }
        if (current != null) {
            return current.matchesLegacyToken(baselineChecksum);
        }
        return UNVERSIONED_CHECKSUM_PATTERN.matcher(baselineChecksum).matches()
                && UNVERSIONED_CHECKSUM_PATTERN.matcher(currentChecksum).matches()
                && baselineChecksum.equalsIgnoreCase(currentChecksum);
    }

    private static VersionedRunScopeChecksum parseRunScopeChecksum(String checksum) {
        Matcher matcher = RUN_SCOPE_CHECKSUM_PATTERN.matcher(checksum);
        return matcher.matches() ? new VersionedRunScopeChecksum(matcher.group(1), matcher.group(2)) : null;
    }

    private static void updateDecodedUtf8Digest(
            java.nio.charset.CharsetDecoder decoder,
            ByteBuffer input,
            boolean endOfInput,
            MessageDigest digest
    ) {
        while (true) {
            CharBuffer decoded = CharBuffer.allocate(CHECKSUM_CHUNK_BYTES);
            CoderResult result = decoder.decode(input, decoded, endOfInput);
            decoded.flip();
            if (decoded.hasRemaining()) {
                digest.update(StandardCharsets.UTF_8.encode(decoded));
            }
            if (!result.isOverflow()) {
                if (result.isError()) {
                    throw new IllegalStateException("UTF-8 decoder rejected configured replacement input");
                }
                return;
            }
        }
    }

    private static void flushDecodedUtf8Digest(
            java.nio.charset.CharsetDecoder decoder,
            MessageDigest digest
    ) {
        while (true) {
            CharBuffer decoded = CharBuffer.allocate(CHECKSUM_CHUNK_BYTES);
            CoderResult result = decoder.flush(decoded);
            decoded.flip();
            if (decoded.hasRemaining()) {
                digest.update(StandardCharsets.UTF_8.encode(decoded));
            }
            if (!result.isOverflow()) {
                if (result.isError()) {
                    throw new IllegalStateException("UTF-8 decoder failed to flush");
                }
                return;
            }
        }
    }

    private record VersionedRunScopeChecksum(String rawBytes, String legacyUtf8) {
        private boolean matchesLegacyToken(String checksum) {
            return UNVERSIONED_CHECKSUM_PATTERN.matcher(checksum).matches()
                    && (rawBytes.equalsIgnoreCase(checksum) || legacyUtf8.equalsIgnoreCase(checksum));
        }
    }

    public long fileSize(Path path) {
        try {
            return workspacePort.exists(path) ? workspacePort.size(path) : 0L;
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file size: " + path);
        }
    }

    public void writeFile(Path path, byte[] bytes) {
        createDirectories(path.getParent());
        try {
            workspacePort.write(path, bytes);
        } catch (IOException ex) {
            throw new ValidationException("Failed to write file: " + path);
        }
    }

    public void writeAtomicFile(Path path, byte[] bytes) {
        createDirectories(path.getParent());
        try {
            workspacePort.writeAtomically(path, bytes);
        } catch (IOException ex) {
            throw new ValidationException("Failed to persist file: " + path);
        }
    }

    public void createDirectories(Path path) {
        try {
            workspacePort.createDirectories(path);
        } catch (IOException ex) {
            throw new ValidationException("Failed to create directories: " + path);
        }
    }

    public String readFileContent(Path path) {
        try {
            byte[] bytes = workspacePort.readAllBytes(path);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file: " + path);
        }
    }
}
