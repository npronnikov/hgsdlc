package ru.hgd.sdlc.application.benchmark;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;

import java.util.UUID;

public class BenchmarkJudgeLogService implements BenchmarkJudgeLogUseCase {
    private final BenchmarkJudgeLogLookup lookup;
    private final ObjectProvider<BenchmarkJudgeLogReader> remoteReaders;
    private final ObjectProvider<BenchmarkLocalJudgeLogReader> localReaders;

    public BenchmarkJudgeLogService(BenchmarkJudgeLogLookup lookup,
            ObjectProvider<BenchmarkJudgeLogReader> remoteReaders, ObjectProvider<BenchmarkLocalJudgeLogReader> localReaders) {
        this.lookup = lookup;
        this.remoteReaders = remoteReaders;
        this.localReaders = localReaders;
    }

    @Override
    public BenchmarkJudgeLogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset) {
        return read(runId, caseId, evaluationId, source, offset, null);
    }

    public BenchmarkJudgeLogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset,
            String callerCredential) {
        var location = lookup.locate(runId, caseId, evaluationId, source, offset);
        if (lookup.ownerSchemaEnabled()) {
            var remote = remoteReaders.getIfAvailable();
            if (remote != null) {
                return remote.readLog(location.workerId(), runId, caseId, evaluationId, source, offset, callerCredential);
            }
        }
        var local = localReaders.getIfAvailable();
        if (local == null) {
            throw new RunWorkerUnavailableException("The assigned benchmark case worker is unavailable");
        }
        return local.readLocal(runId, location, source, offset);
    }
}
