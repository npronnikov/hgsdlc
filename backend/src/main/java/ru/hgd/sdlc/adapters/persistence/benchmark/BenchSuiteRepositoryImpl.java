package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunJpaRepository;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteTaskAttachmentEntity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
@Transactional
public class BenchSuiteRepositoryImpl implements BenchSuiteRepository {
    private final BenchSuiteJpaRepository suiteRepository;
    private final BenchCellJpaRepository cellRepository;
    private final RunJpaRepository runRepository;
    private final BenchSuiteTaskAttachmentJpaRepository attachmentRepository;

    public BenchSuiteRepositoryImpl(
            BenchSuiteJpaRepository suiteRepository,
            BenchCellJpaRepository cellRepository,
            RunJpaRepository runRepository,
            BenchSuiteTaskAttachmentJpaRepository attachmentRepository
    ) {
        this.suiteRepository = suiteRepository;
        this.cellRepository = cellRepository;
        this.runRepository = runRepository;
        this.attachmentRepository = attachmentRepository;
    }

    @Override
    public BenchSuiteEntity saveSuite(BenchSuiteEntity suite) {
        return suiteRepository.save(suite);
    }

    @Override
    public Optional<BenchSuiteEntity> findSuiteById(UUID id) {
        return suiteRepository.findById(id);
    }

    @Override
    public Optional<BenchSuiteEntity> findSuiteByIdForUpdate(UUID id) {
        return suiteRepository.findWithLockingById(id);
    }

    @Override
    public List<BenchSuiteEntity> findSuites(BenchSuiteStatus status, UUID projectId) {
        if (status != null && projectId != null) {
            return suiteRepository.findByStatusAndProjectIdOrderByCreatedAtDesc(status, projectId);
        }
        if (status != null) {
            return suiteRepository.findByStatusOrderByCreatedAtDesc(status);
        }
        if (projectId != null) {
            return suiteRepository.findByProjectIdOrderByCreatedAtDesc(projectId);
        }
        return suiteRepository.findAllByOrderByCreatedAtDesc();
    }

    @Override
    public BenchCellEntity saveCell(BenchCellEntity cell) {
        return cellRepository.save(cell);
    }

    @Override
    public List<BenchCellEntity> saveCells(Iterable<BenchCellEntity> cells) {
        return cellRepository.saveAll(cells);
    }

    @Override
    public Optional<BenchCellEntity> findCellById(UUID id) {
        return cellRepository.findById(id);
    }

    @Override
    public Optional<BenchCellEntity> findCellBySuiteIdAndId(UUID suiteId, UUID id) {
        return cellRepository.findBySuiteIdAndId(suiteId, id);
    }

    @Override
    public List<BenchCellEntity> findCellsBySuiteId(UUID suiteId) {
        return cellRepository.findBySuiteId(suiteId);
    }

    @Override
    public List<BenchCellEntity> findCellsBySuiteIdIn(Collection<UUID> suiteIds) {
        return suiteIds == null || suiteIds.isEmpty() ? List.of() : cellRepository.findBySuiteIdIn(suiteIds);
    }

    @Override
    public List<BenchCellEntity> findCellsByStatusIn(Collection<BenchCellStatus> statuses) {
        return statuses == null || statuses.isEmpty() ? List.of() : cellRepository.findByStatusIn(statuses);
    }

    @Override
    public Optional<BenchCellEntity> findCellByRunId(UUID runId) {
        return cellRepository.findFirstByRunId(runId);
    }

    @Override
    public void saveSuiteTaskAttachments(Collection<SuiteTaskAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return;
        }
        List<BenchSuiteTaskAttachmentEntity> entities = new ArrayList<>(attachments.size());
        for (SuiteTaskAttachment attachment : attachments) {
            entities.add(BenchSuiteTaskAttachmentEntity.builder()
                    .id(UUID.randomUUID())
                    .suiteId(attachment.suiteId())
                    .taskId(attachment.taskId())
                    .fileName(attachment.fileName())
                    .contentBase64(attachment.contentBase64())
                    .build());
        }
        attachmentRepository.saveAll(entities);
    }

    @Override
    public List<SuiteTaskAttachment> findSuiteTaskAttachments(UUID suiteId, UUID taskId) {
        return attachmentRepository.findBySuiteIdAndTaskIdOrderByFileNameAsc(suiteId, taskId).stream()
                .map(entity -> new SuiteTaskAttachment(
                        entity.getSuiteId(), entity.getTaskId(), entity.getFileName(), entity.getContentBase64()))
                .toList();
    }

    @Override
    public int casMarkCellRunning(UUID id) {
        return cellRepository.casMarkRunning(id);
    }

    @Override
    public int casLinkCellRun(UUID id, UUID runId) {
        return cellRepository.casLinkRun(id, runId);
    }

    @Override
    public int casLinkCellJudgeRun(UUID id, UUID judgeRunId) {
        return cellRepository.casLinkJudgeRun(id, judgeRunId);
    }

    @Override
    public int casSkipPendingCells(UUID suiteId, String errorCode) {
        return cellRepository.casSkipPendingBySuiteId(suiteId, errorCode);
    }

    @Override
    public Set<UUID> findReferencedRunIds() {
        Set<UUID> ids = new LinkedHashSet<>(cellRepository.findRunIds());
        ids.addAll(cellRepository.findJudgeRunIds());
        return ids;
    }

    @Override
    public Set<UUID> findTaskIdsReferencedByCells() {
        return new LinkedHashSet<>(cellRepository.findTaskIds());
    }

    @Override
    public List<JudgeRunTokens> findJudgeRunTokens(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return List.of();
        }
        return runRepository.findTokenUsageByIdIn(runIds).stream()
                .map(row -> new JudgeRunTokens(row.getId(), row.getTokenUsageJson()))
                .toList();
    }
}
