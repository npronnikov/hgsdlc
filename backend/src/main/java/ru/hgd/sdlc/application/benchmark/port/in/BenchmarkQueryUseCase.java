package ru.hgd.sdlc.application.benchmark.port.in;

import ru.hgd.sdlc.application.benchmark.BenchmarkDiffService;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;

import java.util.List;
import java.util.UUID;

public interface BenchmarkQueryUseCase {
    List<BenchmarkCaseEntity> listCases();

    List<BenchmarkRunEntity> listRunsByCase(UUID caseId);

    List<BenchmarkRunEntity> listAllRuns();

    BenchmarkRunEntity getBenchmarkRun(UUID benchmarkRunId);

    List<BenchmarkDiffService.FileComparisonEntry> getRunFileComparison(UUID benchmarkRunId);
}
