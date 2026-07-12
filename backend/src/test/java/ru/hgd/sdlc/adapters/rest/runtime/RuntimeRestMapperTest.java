package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapper;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

class RuntimeRestMapperTest {
    private final RuntimeRestMapper mapper = new RuntimeRestMapper(new ObjectMapper());

    @Test
    void mapsRepositorySelectionFieldsIntoCreateRunCommand() {
        UUID projectId = UUID.randomUUID();
        RuntimeController.RunCreateRequest request = new RuntimeController.RunCreateRequest(
                projectId,
                "main",
                "flow@1.0",
                "Do work",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                null,
                Map.of(),
                List.of(),
                false,
                List.of("main", "api"),
                Map.of("backend", "api"),
                "api",
                Map.of("api", "release/api")
        );

        var command = mapper.toCreateRunCommand(request, projectId, RunLaunchSource.RUN_CONSOLE);

        Assertions.assertEquals(List.of("main", "api"), command.repositoryAliases());
        Assertions.assertEquals(Map.of("backend", "api"), command.repositoryAliasMapping());
        Assertions.assertEquals("api", command.flowRepositoryAlias());
        Assertions.assertEquals(Map.of("api", "release/api"), command.repositoryBranchOverrides());
    }
}
