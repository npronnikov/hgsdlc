package ru.hgd.sdlc.domain.benchmark;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "benchmark_judge_cache", uniqueConstraints = @UniqueConstraint(
        name = "uq_benchmark_judge_cache",
        columnNames = {"task_hash", "judge_flow"}))
public class BenchJudgeCacheEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    // ключ кэша судьи (BUILD_PLAN §4): sha256(task_hash + диффы кандидата + проекция фактов + judge_flow@model)
    @Column(name = "task_hash", nullable = false, length = 128)
    private String taskHash;

    @Column(name = "judge_flow", nullable = false, length = 512)
    private String judgeFlow;

    // json-массив записей JudgeOutRecord
    @Column(columnDefinition = "TEXT")
    private String verdict;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
