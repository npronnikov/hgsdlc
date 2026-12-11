package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkGateOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeCatalog;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeExecution;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeResources;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportPublication;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCheckout;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository;
import ru.hgd.sdlc.application.execution.service.GateReworkInstructionService;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Import({BenchmarkJudgeCatalog.class, BenchmarkJudgeExecution.class, BenchmarkJudgeResources.class, BenchmarkWorkDispatcher.class,
        OwnedBenchmarkJudgeRepository.class, OwnedBenchmarkJudge.class, OwnedBenchmarkEvidenceService.class,
        OwnedBenchmarkCheckout.class, OwnedBenchmarkDispatchRepository.class, OwnedBenchmarkDispatcher.class,
        BenchmarkRunQueries.class, BenchmarkJudgeDefaults.class, BenchmarkReportPublication.class,
        BenchmarkGateOwnership.class, OwnedBenchmarkGateDispatch.class, OwnedGateAdmission.class,
        GateReworkInstructionService.class, GateReviewInstructionBuilder.class, GateReviewDiscussionSnapshot.class})
public class WorkerBenchmarkExecutionConfiguration {
    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    WorkerBenchmarkReportTimer workerBenchmarkReportTimer(BenchmarkReportPublication reports,
            WorkerScheduleLeadership leadership) {
        return new WorkerBenchmarkReportTimer(reports, leadership);
    }
}
