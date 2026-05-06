package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.BenchmarkDiffService;
import ru.hgd.sdlc.application.benchmark.command.*;

import java.util.List;

@Component
public class BenchmarkRestMapper {
    public CreateBenchmarkCaseCommand toCreateCaseCommand(
            BenchmarkController.CreateCaseRequest request,
            String actor
    ) {
        return new CreateBenchmarkCaseCommand(
                request.instruction(),
                request.projectId(),
                request.name(),
                request.artifactType(),
                request.artifactId(),
                request.artifactTypeB(),
                request.artifactIdB(),
                actor
        );
    }

    public DeleteBenchmarkCaseCommand toDeleteCaseCommand(java.util.UUID caseId) {
        return new DeleteBenchmarkCaseCommand(caseId);
    }

    public StartBenchmarkRunCommand toStartRunCommand(
            BenchmarkController.StartRunRequest request,
            String actor
    ) {
        return new StartBenchmarkRunCommand(
                request.caseId(),
                request.instructionOverride(),
                request.projectIdOverride(),
                request.codingAgent(),
                request.artifactVersionIdOverride(),
                request.artifactVersionIdBOverride(),
                actor
        );
    }

    public RerunBenchmarkRunCommand toRerunCommand(
            java.util.UUID runId,
            BenchmarkController.RerunRequest request,
            String actor
    ) {
        return new RerunBenchmarkRunCommand(
                runId,
                request.instructionOverride(),
                request.projectIdOverride(),
                request.codingAgent(),
                request.artifactVersionIdOverride(),
                request.artifactVersionIdBOverride(),
                actor
        );
    }

    public SubmitBenchmarkVerdictCommand toSubmitVerdictCommand(
            java.util.UUID runId,
            BenchmarkController.VerdictRequest request,
            String actor
    ) {
        return new SubmitBenchmarkVerdictCommand(
                runId,
                request.verdict(),
                actor,
                request.reviewComment(),
                request.lineCommentsJson(),
                request.decisionScoresJson()
        );
    }

    public BenchmarkController.FileComparisonResponse toFileComparisonResponse(
            java.util.UUID runId,
            List<BenchmarkDiffService.FileComparisonEntry> entries
    ) {
        List<BenchmarkController.FileComparisonItemResponse> items = entries.stream()
                .map(BenchmarkController.FileComparisonItemResponse::from)
                .toList();
        return new BenchmarkController.FileComparisonResponse(runId, items);
    }
}
