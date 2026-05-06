package ru.hgd.sdlc.application.benchmark.port.in;

import ru.hgd.sdlc.application.benchmark.command.*;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;

public interface BenchmarkCommandUseCase {
    BenchmarkCaseEntity createCase(CreateBenchmarkCaseCommand command);

    void deleteCase(DeleteBenchmarkCaseCommand command);

    BenchmarkRunEntity startRun(StartBenchmarkRunCommand command);

    BenchmarkRunEntity rerun(RerunBenchmarkRunCommand command);

    BenchmarkRunEntity submitVerdict(SubmitBenchmarkVerdictCommand command);
}
