package ru.hgd.sdlc.application.benchmark.port.out;

import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface BenchSuiteRepository {
    BenchSuiteEntity saveSuite(BenchSuiteEntity suite);

    Optional<BenchSuiteEntity> findSuiteById(UUID id);

    /** Сьют под пессимистичным локом: сериализует rerun (реопен) с advanceSuite в одной tx. */
    Optional<BenchSuiteEntity> findSuiteByIdForUpdate(UUID id);

    List<BenchSuiteEntity> findSuites(BenchSuiteStatus status, UUID projectId);

    BenchCellEntity saveCell(BenchCellEntity cell);

    List<BenchCellEntity> saveCells(Iterable<BenchCellEntity> cells);

    Optional<BenchCellEntity> findCellById(UUID id);

    Optional<BenchCellEntity> findCellBySuiteIdAndId(UUID suiteId, UUID id);

    List<BenchCellEntity> findCellsBySuiteId(UUID suiteId);

    List<BenchCellEntity> findCellsBySuiteIdIn(Collection<UUID> suiteIds);

    List<BenchCellEntity> findCellsByStatusIn(Collection<BenchCellStatus> statuses);

    Optional<BenchCellEntity> findCellByRunId(UUID runId);

    /** Вложение задачи сьюта: байты живут отдельно от config_json (config хранит только имена). */
    record SuiteTaskAttachment(UUID suiteId, UUID taskId, String fileName, String contentBase64) {}

    void saveSuiteTaskAttachments(Collection<SuiteTaskAttachment> attachments);

    List<SuiteTaskAttachment> findSuiteTaskAttachments(UUID suiteId, UUID taskId);

    // CAS-методы диспетчера: 0 строк = параллельный писатель (optimistic retry на resource_version)

    int casMarkCellRunning(UUID id);

    int casLinkCellRun(UUID id, UUID runId);

    // персистентный линк судейского рана ДО dispatch, гард «judge_run_id is null»
    int casLinkCellJudgeRun(UUID id, UUID judgeRunId);

    int casSkipPendingCells(UUID suiteId, String errorCode);

    /** run_id/judge_run_id всех клеток — purge ранов не должен вырывать раны из-под экспериментов. */
    Set<UUID> findReferencedRunIds();

    /** task_id всех клеток — reindex не должен удалять задачи, на которые ссылаются эксперименты. */
    Set<UUID> findTaskIdsReferencedByCells();

    /** Лёгкая проекция судейского рана: деталь сьюта читает только токены, без полных RunEntity. */
    record JudgeRunTokens(UUID runId, String tokenUsageJson) {}

    List<JudgeRunTokens> findJudgeRunTokens(Collection<UUID> runIds);
}
