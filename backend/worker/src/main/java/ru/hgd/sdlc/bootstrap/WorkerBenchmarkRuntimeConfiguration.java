package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkGateOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeCatalog;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeExecution;
import ru.hgd.sdlc.application.benchmark.WorkerBenchmarkJudgeOperations;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeResources;
import ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCheckout;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository;
import ru.hgd.sdlc.application.benchmark.WorkerBenchmarkEvidenceCollector;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository;
import ru.hgd.sdlc.application.execution.service.GateReworkInstructionService;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.execution.support.BenchmarkCandidateWorkspace;
import ru.hgd.sdlc.application.execution.support.BenchmarkJudgeAcpTurn;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})
@Import({BenchmarkJudgeCatalog.class, BenchmarkJudgeExecution.class, WorkerBenchmarkJudgeOperations.class, BenchmarkJudgeResources.class, BenchmarkWorkDispatcher.class,
        OwnedBenchmarkJudgeRepository.class, OwnedBenchmarkJudge.class, OwnedBenchmarkEvidenceRepository.class, WorkerBenchmarkEvidenceCollector.class, OwnedBenchmarkEvidenceService.class,
        OwnedBenchmarkCheckout.class, OwnedBenchmarkDispatchRepository.class, OwnedBenchmarkDispatcher.class,
        BenchmarkCandidateWorkspace.class, BenchmarkJudgeAcpTurn.class,
        BenchmarkJudgeDefaults.class, WorkerBenchmarkReportReadsConfiguration.class, WorkerBenchmarkReportConfiguration.class,
        BenchmarkGateOwnership.class, OwnedBenchmarkGateDispatch.class, OwnedGateAdmission.class,
        GateReworkInstructionService.class, GateReviewInstructionBuilder.class, GateReviewDiscussionSnapshot.class})
public class WorkerBenchmarkRuntimeConfiguration {
}
