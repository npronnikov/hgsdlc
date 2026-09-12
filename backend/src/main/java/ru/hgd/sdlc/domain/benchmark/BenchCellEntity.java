package ru.hgd.sdlc.domain.benchmark;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "benchmark_suite_cells", uniqueConstraints = @UniqueConstraint(
        name = "uq_benchmark_suite_cell",
        columnNames = {"suite_id", "variant_key", "task_id"}))
public class BenchCellEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "suite_id", nullable = false)
    private UUID suiteId;

    @Column(name = "variant_key", nullable = false, length = 64)
    private String variantKey;

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    @Column(nullable = false)
    @Builder.Default
    private int attempt = 1;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    @Builder.Default
    private BenchCellStatus status = BenchCellStatus.PENDING;

    @Column(name = "error_code", length = 128)
    private String errorCode;

    @Column(columnDefinition = "TEXT")
    private String note;

    @Column(name = "run_id")
    private UUID runId;

    @Column(name = "judge_run_id")
    private UUID judgeRunId;

    // вердикт судьи: json-массив записей JudgeOutRecord (динамические ключи, score 0-5|null)
    @Column(name = "judge_out", columnDefinition = "TEXT")
    private String judgeOut;

    @Column(name = "judge_failed", nullable = false)
    @Builder.Default
    private boolean judgeFailed = false;

    @Column(name = "judge_cache_hit", nullable = false)
    @Builder.Default
    private boolean judgeCacheHit = false;

    @Column(name = "judge_pack_hash", length = 128)
    private String judgePackHash;

    @Column(name = "tok_in")
    private Long tokIn;

    @Column(name = "tok_out")
    private Long tokOut;

    @Column(name = "tok_cached")
    private Long tokCached;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}
