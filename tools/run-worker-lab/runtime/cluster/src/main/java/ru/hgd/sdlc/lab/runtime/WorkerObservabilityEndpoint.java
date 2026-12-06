package ru.hgd.sdlc.lab.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class WorkerObservabilityEndpoint {
    private final WorkerRegistryService registry;
    private final ClusterSettingsService settings;
    private final ClusterRoleService roles;
    private final AuthorizationService authorization;
    private final SystemMetricsPort metrics;
    private final AppLogTailService logs;

    @GetMapping("/api/runtime/server-state/live")
    Map<String, Object> live(@AuthenticationPrincipal User actor) throws IOException {
        authorization.requireSettingsView(actor);
        var sample = metrics.read();
        var volume = Files.getFileStore(registry.workspace());
        Map<String, Object> result = identity();
        result.put("sampled_at", Instant.now());
        result.put("cpu_percent", sample.cpuPercent());
        result.put("mem_used_bytes", sample.memUsedBytes());
        result.put("mem_total_bytes", sample.memTotalBytes());
        result.put("disk_total_bytes", volume.getTotalSpace());
        result.put("disk_free_bytes", volume.getUsableSpace());
        result.put("workspace_root", registry.workspace().toString());
        result.put("catalog_owner", roles.catalogOwner().equals(registry.workerId()));
        result.put("settings", settings.status());
        return result;
    }

    @GetMapping("/api/runtime/server-state/log")
    Map<String, Object> log(@RequestParam(defaultValue = "-1") long offset,
                            @RequestParam(name = "file_id", required = false) String previousFile,
                            @AuthenticationPrincipal User actor) throws IOException {
        authorization.requireLogsView(actor);
        Map<String, Object> result = identity();
        var active = logs.activeLogFile();
        result.put("content", "");
        result.put("next_offset", Math.max(0, offset));
        if (active.isEmpty()) { result.put("status", "DISABLED"); return result; }
        var file = active.get();
        if (!Files.exists(file)) { result.put("status", "MISSING"); return result; }
        var attributes = Files.readAttributes(file, BasicFileAttributes.class);
        String identity = registry.incarnation() + ":" + attributes.fileKey();
        result.put("file_id", identity);
        result.put("file_name", file.getFileName().toString());
        if (offset < 0 || !identity.equals(previousFile) || offset > attributes.size()) {
            var tail = logs.readTail(file, 64 * 1024);
            result.put("status", "RESET");
            result.put("content", tail.content());
            result.put("next_offset", tail.endOffset());
            result.put("truncated", tail.truncated());
        } else {
            var tick = logs.tick(file, offset, false);
            result.put("status", tick.type().name());
            result.put("content", tick.content() == null ? "" : tick.content());
            result.put("next_offset", tick.nextOffset());
            result.put("truncated", tick.truncated());
        }
        return result;
    }

    private Map<String, Object> identity() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("worker_id", registry.workerId());
        result.put("incarnation_id", registry.incarnation());
        return result;
    }
}
