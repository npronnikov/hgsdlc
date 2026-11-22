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
    private static final String FORM = """
            {"kind":"human-form","version":"1","title":"Question","fields":[
              {"id":"request","type":"text","label":"What?","required":true,"value":null}
            ]}
            """;

    @TempDir
    Path workspace;
    private final DefaultWorkspaceAdapter files = new DefaultWorkspaceAdapter();
    private final RunWorkspacePaths paths = new RunWorkspacePaths(null, new WorkspaceFs(files));
    private final AiClarificationPaths clarificationPaths = new AiClarificationPaths(paths, files, new ObjectMapper());

    @Test
    void resetsTurnFilesWithoutChangingTheAttemptOrProject() throws Exception {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity first = NodeExecutionEntity.builder().nodeId("implement").attemptNo(1).build();
        NodeExecutionEntity second = NodeExecutionEntity.builder().nodeId("implement").attemptNo(2).build();
        Path firstRoot = paths.resolveNodeExecutionRoot(run, first);
        Path secondRoot = paths.resolveNodeExecutionRoot(run, second);
        Path projectForm = paths.resolveProjectRoot(run).resolve(AiClarificationPaths.FORM_PATH);
        Files.createDirectories(projectForm.getParent());
        Files.writeString(projectForm, "project copy");

        clarificationPaths.prepareTurn(run, first);
        Files.writeString(firstRoot.resolve(AiClarificationPaths.FORM_PATH), FORM);
        Files.writeString(firstRoot.resolve("step-summary.json"), "{}");
        Files.writeString(firstRoot.resolve("product.json"), "{}");
        clarificationPaths.prepareTurn(run, second);

        assertThat(clarificationPaths.readForm(run, first).path("title").asText()).isEqualTo("Question");
        assertThat(secondRoot.resolve(AiClarificationPaths.FORM_PATH)).doesNotExist();
        clarificationPaths.prepareTurn(run, first);
        assertThat(firstRoot.resolve(AiClarificationPaths.FORM_PATH)).doesNotExist();
        assertThat(firstRoot.resolve("step-summary.json")).doesNotExist();
        assertThat(firstRoot.resolve("product.json")).exists();
        assertThat(projectForm).hasContent("project copy");
    }

    @Test
    void refusesANodeIdThatWouldTargetAnotherAttemptDirectory() {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().nodeId("../other/attempt-1").attemptNo(1).build();

        assertThat(clarificationPaths.workspaceAvailable(run, execution)).isFalse();
        assertThatThrownBy(() -> clarificationPaths.prepareTurn(run, execution))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void refusesSymlinksInTheFormPathAndAttemptDirectory() throws Exception {
        RunEntity run = RunEntity.builder().workspaceRoot(workspace.toString()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().nodeId("implement").attemptNo(1).build();
        Path attempt = paths.resolveNodeExecutionRoot(run, execution);
        Path otherForm = Files.writeString(workspace.resolve("other.form.json"), FORM);
        clarificationPaths.prepareTurn(run, execution);
        Path form = attempt.resolve(AiClarificationPaths.FORM_PATH);
        Files.createSymbolicLink(form, otherForm);

        assertThatThrownBy(() -> clarificationPaths.readForm(run, execution))
                .isInstanceOf(ValidationException.class);
        Files.delete(form);
        Files.delete(form.getParent());
        Files.createSymbolicLink(form.getParent(), workspace);
        assertThat(clarificationPaths.workspaceAvailable(run, execution)).isFalse();
        assertThatThrownBy(() -> clarificationPaths.prepareTurn(run, execution))
                .isInstanceOf(ValidationException.class);
        assertThat(otherForm).exists();
    }
}
