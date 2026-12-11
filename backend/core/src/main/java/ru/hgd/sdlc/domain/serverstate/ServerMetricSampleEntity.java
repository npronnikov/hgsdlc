package ru.hgd.sdlc.domain.serverstate;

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
@Table(name = "server_metric_samples")
public class ServerMetricSampleEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;

    // null = CPU load unavailable at capture time
    @Column(name = "cpu_percent")
    private Double cpuPercent;

    @Column(name = "mem_used_bytes", nullable = false)
    private long memUsedBytes;

    @Column(name = "mem_total_bytes", nullable = false)
    private long memTotalBytes;
}
