package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapper;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.time.Instant;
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

    @Test
    void hidesAcpProcessMetadataWhenCallerIsNotPlatformOperator() {
        RunEntity run = runWithAcpProcessMetadata();

        RuntimeController.RunResponse response = mapper.toRunResponse(
                run,
                null,
                null,
                null,
                List.of(),
                false
        );

        Assertions.assertNull(response.acpProcessStatus());
        Assertions.assertNull(response.acpProcessStartedAt());
        Assertions.assertNull(response.acpProcessLastSeenAt());
        Assertions.assertNull(response.acpProcessCommand());
        Assertions.assertNull(response.acpProcessPid());
    }

    @Test
    void includesAcpProcessMetadataWhenCallerIsPlatformOperator() {
        RunEntity run = runWithAcpProcessMetadata();

        RuntimeController.RunResponse response = mapper.toRunResponse(
                run,
                null,
                null,
                null,
                List.of(),
                true
        );

        Assertions.assertEquals("active", response.acpProcessStatus());
        Assertions.assertEquals(Instant.parse("2026-07-16T00:00:00Z"), response.acpProcessStartedAt());
        Assertions.assertEquals(Instant.parse("2026-07-16T00:00:10Z"), response.acpProcessLastSeenAt());
        Assertions.assertEquals("qwen --acp", response.acpProcessCommand());
        Assertions.assertEquals(1234L, response.acpProcessPid());
    }

    private RunEntity runWithAcpProcessMetadata() {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .flowCanonicalName("flow@1.0")
                .status(ru.hgd.sdlc.domain.execution.RunStatus.RUNNING)
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .acpProcessStartedAt(Instant.parse("2026-07-16T00:00:00Z"))
                .acpProcessLastSeenAt(Instant.parse("2026-07-16T00:00:10Z"))
                .acpProcessCommand("qwen --acp")
                .acpProcessPid(1234L)
                .build();
    }
}
