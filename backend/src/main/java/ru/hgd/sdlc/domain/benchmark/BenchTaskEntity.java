package ru.hgd.sdlc.domain.benchmark;

import jakarta.persistence.*;
import lombok.*;
import ru.hgd.sdlc.domain.shared.persistence.StringListJsonConverter;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "benchmark_tasks", uniqueConstraints = @UniqueConstraint(
        name = "uq_benchmark_tasks_project_key",
        columnNames = {"project_id", "task_key"}))
public class BenchTaskEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "task_key", nullable = false, length = 64)
    private String taskKey;

    @Column(nullable = false, length = 256)
    private String title;

    @Convert(converter = StringListJsonConverter.class)
    @Column(columnDefinition = "TEXT")
    private List<String> tags;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private BenchTaskDiff diff;

    @Column(name = "task_hash", length = 128)
    private String taskHash;

    @Column(name = "source_path", length = 2048)
    private String sourcePath;

    @Column(name = "indexed_at", nullable = false)
    private Instant indexedAt;
}
