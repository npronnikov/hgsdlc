package ru.hgd.sdlc.application.settings.command;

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
        String scmProvider,
        String scmApiBaseUrl,
        String scmApiToken,
        String localGitUsername,
        String localGitEmail,
        String actorId
) {
}
