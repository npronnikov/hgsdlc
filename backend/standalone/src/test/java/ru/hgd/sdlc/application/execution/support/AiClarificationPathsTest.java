package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiClarificationPathsTest {
    private static final String SUMMARY = """
            {"step_id":"implement","attempt":1,"status":"needs_input","actions":[],
             "clarification":{"form":{"kind":"human-form","version":"1","title":"Question","fields":[
               {"id":"request","type":"text","label":"What?","required":true,"value":null}
             ]}}}
            """;

    @TempDir
    Path workspace;
    private final DefaultWorkspaceAdapter files = new DefaultWorkspaceAdapter();
    private final RunWorkspacePaths paths = new RunWorkspacePaths(null, new WorkspaceFs(files));
    private final AiClarificationPaths clarificationPaths = new AiClarificationPaths(paths, files, new ObjectMapper());

    @Test
    void resetsOnlyTheCurrentAttemptSummary() throws Exception {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity first = NodeExecutionEntity.builder().nodeId("implement").attemptNo(1).build();
        NodeExecutionEntity second = NodeExecutionEntity.builder().nodeId("implement").attemptNo(2).build();
        Path firstRoot = paths.resolveNodeExecutionRoot(run, first);
        Path secondRoot = paths.resolveNodeExecutionRoot(run, second);
        Path projectSummary = paths.resolveProjectRoot(run).resolve("step-summary.json");
        Files.createDirectories(projectSummary.getParent());
        Files.writeString(projectSummary, "project copy");
        Path spec = firstRoot.resolve("clarification/spec.md");
        Files.createDirectories(spec.getParent());
        Files.writeString(spec, "Flow artifact");
        Files.writeString(firstRoot.resolve("step-summary.json"), SUMMARY);
        Files.writeString(secondRoot.resolve("step-summary.json"), "{}");

        clarificationPaths.prepareTurn(run, second);

        assertThat(clarificationPaths.readSummaryIfPresent(run, first).at("/clarification/form/title").asText())
                .isEqualTo("Question");
        assertThat(clarificationPaths.readSummaryIfPresent(run, second)).isNull();
        assertThat(secondRoot.resolve("clarification")).doesNotExist();
        clarificationPaths.prepareTurn(run, first);
        assertThat(firstRoot.resolve("step-summary.json")).doesNotExist();
        assertThat(spec).hasContent("Flow artifact");
        assertThat(projectSummary).hasContent("project copy");
    }

    @Test
    void refusesANodeIdThatWouldTargetAnotherAttemptDirectory() {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().nodeId("../other/attempt-1").attemptNo(1).build();

        assertThatThrownBy(() -> clarificationPaths.prepareTurn(run, execution))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void refusesSymlinksInTheSummaryPathAndAttemptDirectory() throws Exception {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().nodeId("implement").attemptNo(1).build();
        Path attempt = paths.resolveNodeExecutionRoot(run, execution);
        Path otherSummary = Files.writeString(workspace.resolve("step-summary.json"), SUMMARY);
        Path summary = attempt.resolve("step-summary.json");
        Files.createSymbolicLink(summary, otherSummary);

        assertThatThrownBy(() -> clarificationPaths.readSummaryIfPresent(run, execution))
                .isInstanceOf(ValidationException.class);
        clarificationPaths.prepareTurn(run, execution);
        Files.delete(attempt);
        Files.createSymbolicLink(attempt, workspace);
        assertThatThrownBy(() -> clarificationPaths.readSummaryIfPresent(run, execution))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> clarificationPaths.prepareTurn(run, execution))
                .isInstanceOf(ValidationException.class);
        assertThat(otherSummary).hasContent(SUMMARY);
    }

    @Test
    void enforcesOrdinarySummaryLimit() throws Exception {
        String summary = """
                {"step_id":"implement","attempt":1,"status":"done","actions":[]}
                """;
        assertSummarySizeLimit(summary, 1536 * 1024, "1.5 MiB");
    }

    @Test
    void allowsLargerSummaryForAnEmbeddedClarification() throws Exception {
        assertSummarySizeLimit(SUMMARY, 3 * 1024 * 1024, "3 MiB");
    }

    private void assertSummarySizeLimit(String json, int limit, String limitDescription) throws Exception {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().nodeId("implement").attemptNo(1).build();
        Path summary = paths.resolveNodeExecutionRoot(run, execution).resolve("step-summary.json");
        String atLimit = json + " ".repeat(limit - json.length());
        Files.writeString(summary, atLimit);
        assertThat(clarificationPaths.readSummaryIfPresent(run, execution)).isNotNull();

        Files.writeString(summary, atLimit + " ");
        assertThatThrownBy(() -> clarificationPaths.readSummaryIfPresent(run, execution))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining(limitDescription);
    }
}
