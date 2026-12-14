package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ActiveArtifactVersionResolverQueryCountTest {
    @Test
    void producedVersionsResolveCurrentExecutionOncePerNode() {
        UUID runId = UUID.randomUUID();
        UUID firstCurrent = UUID.randomUUID();
        UUID secondCurrent = UUID.randomUUID();
        ExecutionArtifactVersionRepository versions = Mockito.mock(ExecutionArtifactVersionRepository.class);
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        CurrentRunLineService currentLine = Mockito.mock(CurrentRunLineService.class);
        Mockito.when(runs.findById(runId)).thenReturn(Optional.of(
                RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").build()));
        Mockito.when(currentLine.latestActiveSucceeded(runId, "first"))
                .thenReturn(Optional.of(NodeExecutionEntity.builder().id(firstCurrent).build()));
        Mockito.when(currentLine.latestActiveSucceeded(runId, "second"))
                .thenReturn(Optional.of(NodeExecutionEntity.builder().id(secondCurrent).build()));
        List<ArtifactVersionEntity> candidates = new ArrayList<>();
        for (int i = 0; i < 512; i++) {
            candidates.add(ArtifactVersionEntity.builder().nodeId("first").nodeExecutionId(firstCurrent).build());
            candidates.add(ArtifactVersionEntity.builder().nodeId("second").nodeExecutionId(secondCurrent).build());
        }
        Mockito.when(versions.findActiveProducedByRunId(runId)).thenReturn(candidates);

        assertEquals(1024, new ActiveArtifactVersionResolver(versions, runs, currentLine)
                .activeProducedByRun(runId).size());
        Mockito.verify(currentLine).latestActiveSucceeded(runId, "first");
        Mockito.verify(currentLine).latestActiveSucceeded(runId, "second");
    }

    @Test
    void keyLookupResolvesCurrentExecutionOnceWhenOlderVersionsShareProducer() {
        UUID runId = UUID.randomUUID();
        UUID currentId = UUID.randomUUID();
        ExecutionArtifactVersionRepository versions = Mockito.mock(ExecutionArtifactVersionRepository.class);
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        CurrentRunLineService currentLine = Mockito.mock(CurrentRunLineService.class);
        Mockito.when(runs.findById(runId)).thenReturn(Optional.of(
                RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").build()));
        Mockito.when(currentLine.latestActiveSucceeded(runId, "writer"))
                .thenReturn(Optional.of(NodeExecutionEntity.builder().id(currentId).build()));
        ArtifactVersionEntity old = ArtifactVersionEntity.builder().nodeId("writer")
                .nodeExecutionId(UUID.randomUUID()).build();
        ArtifactVersionEntity selected = ArtifactVersionEntity.builder().nodeId("writer")
                .nodeExecutionId(currentId).build();
        Mockito.when(versions.findActiveByRunIdAndArtifactKey(runId, "report"))
                .thenReturn(List.of(old, selected));

        assertEquals(selected, new ActiveArtifactVersionResolver(versions, runs, currentLine)
                .latestActiveByKey(runId, "report").orElseThrow());
        Mockito.verify(currentLine).latestActiveSucceeded(runId, "writer");
    }
}
