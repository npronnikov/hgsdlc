package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerWorkspaceLeaseTest {
    @TempDir
    Path volume;
    private final UUID volumeId = UUID.randomUUID();

    @BeforeEach
    void provisionFixture() throws IOException {
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
    }

    @Test
    void differentWorkerCanUseTheSameVolumeAndWrongVolumeCannotAcquireALease() throws IOException {
        assertThrows(IOException.class, () -> WorkerWorkspaceLease.acquire(volume, UUID.randomUUID(), "worker-0"));
        try (var first = WorkerWorkspaceLease.acquire(volume, volumeId, "dc1/hgsdlc/worker-0");
             var second = WorkerWorkspaceLease.acquire(volume, volumeId, "dc1/hgsdlc/worker-1")) {
            assertTrue(first.isHeld());
            assertTrue(second.isHeld());
            assertFalse(first.launchDirectory().equals(second.launchDirectory()));
            assertThrows(IOException.class,
                    () -> WorkerWorkspaceLease.acquire(volume, volumeId, "dc1/hgsdlc/worker-0"));
        }
    }

    @Test
    void refusesAReplacedRootEvenWhenTheCopiedVolumeMarkerAndOriginalLeaseStillExist() throws IOException {
        Path mount = Files.createDirectory(volume.resolve("mounted"));
        Files.writeString(mount.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(mount, volumeId, "worker-0")) {
            assertTrue(lease.verifyMountedVolume());
            var oldMount = volume.resolve("original");
            Files.move(mount, oldMount);
            Files.createDirectory(mount);
            Files.writeString(mount.resolve(".hgsdlc-volume-id"), volumeId.toString());
            assertTrue(lease.isHeld());
            assertFalse(lease.verifyMountedVolume());
        }
    }

    @Test
    void replacementRequiresTheOriginalVolumeAcrossLeases() throws IOException {
        var mount = Files.createDirectory(volume.resolve("mounted"));
        Files.writeString(mount.resolve(".hgsdlc-volume-id"), volumeId.toString());
        UUID binding;
        try (var first = WorkerWorkspaceLease.acquire(mount, volumeId, "worker-0")) {
            binding = first.bindWorkspace(null, false);
        }
        try (var original = WorkerWorkspaceLease.acquire(mount, volumeId, "worker-0")) {
            assertEquals(binding, original.bindWorkspace(binding, true));
        }

        Files.move(mount, volume.resolve("original"));
        Files.createDirectory(mount);
        // The init container can generate exactly this logical marker on a replacement volume.
        Files.writeString(mount.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var replacement = WorkerWorkspaceLease.acquire(mount, volumeId, "worker-0")) {
            assertThrows(IOException.class, () -> replacement.bindWorkspace(binding, true));
            Files.createDirectory(replacement.launchDirectory());
            // Even the launch directory left by a failed older startup is not a trusted binding.
            assertThrows(IOException.class, () -> replacement.bindWorkspace(null, true));
        }
    }

    @Test
    void refusesAnUnmatchedMarkerOnTheSameRoot() throws IOException {
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, "worker-0")) {
            assertTrue(lease.verifyMountedVolume());
            Files.writeString(volume.resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());
            assertFalse(lease.verifyMountedVolume());
        }
    }

    @Test
    void holdsTheNameAcrossJvmProcessesAndRecoversAfterForcedExit() throws Exception {
        Path ready = volume.resolve("child-ready");
        String classpath = String.join(File.pathSeparator, classLocation(Probe.class),
                classLocation(WorkerWorkspaceLease.class), classLocation(ChecksumUtil.class));
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, Probe.class.getName(), volume.toString(), volumeId.toString(), ready.toString())
                .redirectError(volume.resolve("child-error.log").toFile()).start();
        try {
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                    .until(() -> Files.exists(ready) || !child.isAlive());
            assertTrue(child.isAlive(), () -> readError());
            assertThrows(IOException.class, () -> WorkerWorkspaceLease.acquire(volume, volumeId, "worker-0"));
            try (var other = WorkerWorkspaceLease.acquire(volume, volumeId, "worker-1")) {
                assertTrue(other.isHeld());
            }
        } finally {
            child.destroyForcibly();
            assertTrue(child.waitFor(5, TimeUnit.SECONDS));
        }

        try (var replacement = WorkerWorkspaceLease.acquire(volume, volumeId, "worker-0")) {
            assertTrue(replacement.isHeld());
            assertEquals(volume.toRealPath(), replacement.launchDirectory().getParent().getParent().getParent());
        }
    }

    private String readError() {
        try {
            return Files.readString(volume.resolve("child-error.log"));
        } catch (IOException failure) {
            return failure.getMessage();
        }
    }

    private String classLocation(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    public static final class Probe {
        public static void main(String[] args) throws Exception {
            try (var lease = WorkerWorkspaceLease.acquire(Path.of(args[0]), UUID.fromString(args[1]), "worker-0")) {
                if (!lease.isHeld()) {
                    throw new IllegalStateException("Child did not acquire the workspace lease");
                }
                Files.createFile(Path.of(args[2]));
                System.in.read();
            }
        }
    }
}
