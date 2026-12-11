package ru.hgd.sdlc.adapters.plugin.shared;

import java.time.Instant;

record PosixProcessIdentity(int pid, int groupId, long birthSeconds, int birthNanos) {
    PosixProcessIdentity(int pid, int groupId, Instant birth) {
        this(pid, groupId, birth.getEpochSecond(), birth.getNano());
    }

    PosixProcessIdentity {
        if (pid <= 1 || pid != groupId || birthNanos < 0 || birthNanos >= 1_000_000_000) {
            throw new IllegalArgumentException("Invalid POSIX process group identity");
        }
    }

    Instant birth() {
        return Instant.ofEpochSecond(birthSeconds, birthNanos);
    }
}
