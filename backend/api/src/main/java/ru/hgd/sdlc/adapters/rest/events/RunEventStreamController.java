package ru.hgd.sdlc.adapters.rest.events;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.http.sse.SseStreamHub;
import ru.hgd.sdlc.application.execution.event.RunProjectionFilter;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

@RestController
public class RunEventStreamController {
    private final RunStreamAccess access;
    private final RunEventSubscriptions subscriptions;

    public RunEventStreamController(RunStreamAccess access, RunEventSubscriptions subscriptions) {
        this.access = access;
        this.subscriptions = subscriptions;
    }

    @GetMapping(value = "/api/events/runs", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) List<UUID> runId,
            @RequestParam(required = false) List<UUID> projectId,
            @RequestParam(name = "project_id", required = false) UUID legacyProjectId,
            @RequestParam(name = "created_by", required = false) String createdBy,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(name = "debug_mode", required = false) Boolean debugMode,
            @RequestParam(required = false) String flowCanonicalName,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String view) {
        if (user == null || !user.isEnabled()) {
            throw new ForbiddenException("A signed-in user is required to subscribe to Run events");
        }
        if (!access.enabled()) {
            // Old writers may still be deployed. Clients retain compatibility REST polling until cutover.
            return ResponseEntity.noContent().build();
        }
        Set<UUID> ids = runId == null ? Set.of() : new LinkedHashSet<>(runId);
        var projects = projectId == null ? new LinkedHashSet<UUID>() : new LinkedHashSet<>(projectId);
        if (legacyProjectId != null) {
            projects.add(legacyProjectId);
        }
        boolean overview = "overview".equals(view);
        if (view != null && !overview) {
            throw new ValidationException("Unsupported Run event subscription view");
        }
        if (overview && (!ids.isEmpty() || !projects.isEmpty() || createdBy != null || status != null || search != null
                || debugMode != null || flowCanonicalName != null || page != null || size != null)) {
            throw new ValidationException("Overview event subscription cannot use Run list or detail filters");
        }
        if (!ids.isEmpty() && (page != null || size != null)) {
            throw new ValidationException("Run ID subscriptions cannot use pagination");
        }
        var filter = new RunProjectionFilter(ids, projects, TextUtil.trimToNull(createdBy), statuses(status),
                TextUtil.trimToNull(search), debugMode, TextUtil.trimToNull(flowCanonicalName),
                page == null ? 0 : page, size == null ? 20 : size);
        RunStreamAccess.Handle handle = access.acquire(user, authorization);
        var emitter = new SseEmitter(0L);
        try {
            subscriptions.open(emitter, filter, overview, handle);
            return SseStreamHub.response(emitter);
        } catch (RejectedExecutionException full) {
            handle.close();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "5").build();
        } catch (RuntimeException failure) {
            handle.close();
            throw failure;
        }
    }

    private static Set<RunStatus> statuses(String raw) {
        var result = new LinkedHashSet<RunStatus>();
        if (raw != null) {
            for (String value : raw.split(",")) {
                try {
                    result.add(RunStatus.valueOf(value.strip().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                    // Match GET /api/runs: unknown status filter values do not suppress matching runs.
                }
            }
        }
        return result;
    }
}
