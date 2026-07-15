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
        String gitUsername,
        String gitPasswordOrPat,
        UUID catalogScmProviderId,
        String scmProvider,
        String scmApiBaseUrl,
        String scmApiToken,
        String localGitUsername,
        String localGitEmail,
        String actorId
) {
}
