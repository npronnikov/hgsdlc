package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RunPublishNamingTest {

    private static final UUID RUN_ID = UUID.fromString("f29dd0a8-8198-438a-9b61-c5710d0d889f");

    @Test
    void branchName_prefixAndTaskRef() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "feature", "PROCREDIT-1234"))
                .isEqualTo("feature/PROCREDIT-1234-f29dd0a8");
    }

    @Test
    void branchName_taskRefWithoutPrefix() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "  ", "PROCREDIT-1234"))
                .isEqualTo("PROCREDIT-1234-f29dd0a8");
    }

    @Test
    void branchName_prefixWithoutTaskRef() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "feature", null))
                .isEqualTo("feature/f29dd0a8");
    }

    @Test
    void branchName_neither_keepsWorkBranch() {
        assertThat(RunPublishNaming.effectiveBranchName("custom/branch", RUN_ID, null, ""))
                .isEqualTo("custom/branch");
    }

    @Test
    void branchName_sanitizesIllegalChars() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "feature/x", "PRO CRED~it:1"))
                .isEqualTo("feature-x/PRO-CRED-it-1-f29dd0a8");
    }

    @Test
    void taskLabel_variants() {
        assertThat(RunPublishNaming.taskLabel("feature", "PROCREDIT-1234")).isEqualTo("feature/PROCREDIT-1234");
        assertThat(RunPublishNaming.taskLabel(null, "PROCREDIT-1234")).isEqualTo("PROCREDIT-1234");
        assertThat(RunPublishNaming.taskLabel("feature", "  ")).isNull();
        assertThat(RunPublishNaming.taskLabel(null, null)).isNull();
    }

    @Test
    void taskLabel_collapsesEmbeddedNewlines() {
        assertThat(RunPublishNaming.taskLabel("feature", "PRO\nCRED-1")).isEqualTo("feature/PRO CRED-1");
    }
}
