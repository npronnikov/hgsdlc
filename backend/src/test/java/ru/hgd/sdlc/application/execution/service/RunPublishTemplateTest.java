package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RunPublishTemplateTest {

    private String render(String template, RunEntity run) {
        return RunPublishService.renderTemplateStatic(template, run);
    }

    private RunEntity run(String taskRef, String branchPrefix) {
        RunEntity r = new RunEntity();
        r.setId(UUID.fromString("f29dd0a8-8198-438a-9b61-c5710d0d889f"));
        r.setFlowCanonicalName("flow@1.0");
        r.setWorkBranch("run/f29dd0a8-8198-438a-9b61-c5710d0d889f");
        r.setTargetBranch("release/18.002.00");
        r.setFeatureRequest("do stuff");
        r.setTaskRef(taskRef);
        r.setBranchPrefix(branchPrefix);
        return r;
    }

    private static final String TEMPLATE =
            "Runtime publish: run {{RUN_ID}}\n\nFlow: {{FLOW_CANONICAL_NAME}}\nTask: {{TASK_LABEL}}\n"
                    + "Work branch: {{WORK_BRANCH}}\nTarget branch: {{TARGET_BRANCH}}\n"
                    + "Initial user request:\n{{INITIAL_USER_REQUEST}}";

    @Test
    void includesTaskLineWhenTaskRefPresent() {
        String out = render(TEMPLATE, run("PROCREDIT-1234", "feature"));
        assertThat(out).contains("Task: feature/PROCREDIT-1234");
    }

    @Test
    void dropsTaskLineWhenTaskRefAbsent() {
        String out = render(TEMPLATE, run(null, null));
        assertThat(out).doesNotContain("Task:");
        assertThat(out).contains("Flow: flow@1.0");
    }
}
