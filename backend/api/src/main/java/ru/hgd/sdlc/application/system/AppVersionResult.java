package ru.hgd.sdlc.application.system;

public record AppVersionResult(
        String version,
        boolean nightly,
        String releaseNotes,
        String commitSha,
        String commitShaShort
) {
}
