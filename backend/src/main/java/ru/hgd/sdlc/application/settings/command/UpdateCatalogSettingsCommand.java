package ru.hgd.sdlc.application.settings.command;

import java.util.UUID;

public record UpdateCatalogSettingsCommand(
        String catalogRepoUrl,
        String catalogDefaultBranch,
        Boolean catalogVerifyChecksum,
        String publishMode,
        String gitSshPrivateKey,
        String gitSshPublicKey,
        String gitSshPassphrase,
        String gitCertificate,
        String gitCertificateKey,
        UUID catalogScmProviderId,
        String localGitUsername,
        String localGitEmail,
        String actorId
) {
}
