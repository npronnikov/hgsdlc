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
@Table(name = "benchmark_suites")
public class BenchSuiteEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 256)
    private String name;

    @Column(name = "project_id")
    private UUID projectId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    @Builder.Default
    private BenchSuiteStatus status = BenchSuiteStatus.RUNNING;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private BenchGatesMode gates;

    @Column(name = "judge_flow", length = 512)
    private String judgeFlow;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    // замороженный снимок условий (schema bench-suite/2): variants[] = BenchSuiteConfig.Variant, задачи, судья
    @Column(name = "config_json", nullable = false, columnDefinition = "TEXT")
    private String configJson;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}
