package ru.hgd.sdlc.application.repochat.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.repochat.service.RepoChatGitService.RemoteBranches;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RepoChatDefaultBranchTest {
    @Test
    void keepsConfiguredBranchThatExistsInRemote() {
        assertThat(RepoChatService.pickDefaultBranch("dev", new RemoteBranches("master", List.of("master", "dev"))))
                .isEqualTo("dev");
    }

    @Test
    void staleConfiguredBranchFallsBackToRemoteHead() {
        assertThat(RepoChatService.pickDefaultBranch("main", new RemoteBranches("master", List.of("master"))))
                .isEqualTo("master");
        assertThat(RepoChatService.pickDefaultBranch(null, new RemoteBranches("master", List.of("master"))))
                .isEqualTo("master");
    }

    @Test
    void usesConfiguredOrMainWhenRemoteIsUnavailable() {
        assertThat(RepoChatService.pickDefaultBranch("dev", new RemoteBranches(null, List.of()))).isEqualTo("dev");
        assertThat(RepoChatService.pickDefaultBranch(null, new RemoteBranches(null, List.of()))).isEqualTo("main");
    }

    @Test
    void acceptsBranchNamesThatGitAccepts() {
        for (String branch : List.of("main", "feature/#123-login", "fix+x", "release/1.2", "задача/42", "user@host")) {
            assertThat(RepoChatService.isValidBranchName(branch)).as(branch).isTrue();
        }
    }

    @Test
    void rejectsBranchNamesThatGitRejectsOrReadsAsOptions() {
        for (String branch : List.of("", "-x", "/main", "main/", "a..b", "a//b", "a b", "a~1", "a^", "a:b", "a?",
                "a*", "a[b", "a\\b", "a@{1}", "@", ".hidden", "x/.y", "a.lock", "x/y.lock", "end.", "a\tb",
                "x".repeat(256))) {
            assertThat(RepoChatService.isValidBranchName(branch)).as(branch).isFalse();
        }
    }
}
