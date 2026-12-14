package ru.hgd.sdlc.adapters.rest.settings;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.http.sse.AppLogEventStream;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@RequestMapping("/api/app-logs")
public class AppLogsController {
    private final AuthorizationService authorizationService;
    private final AppLogEventStream logs;
    private final ObjectProvider<WorkerLiveObservability> live;

    public AppLogsController(AuthorizationService authorizationService, AppLogEventStream logs,
            ObjectProvider<WorkerLiveObservability> live) {
        this.authorizationService = authorizationService;
        this.logs = logs;
        this.live = live;
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@RequestParam(name = "worker_id", required = false) String workerId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user) {
        authorizationService.requireLogsView(user);
        var observability = live.getIfAvailable();
        if (observability == null) {
            return logs.open(null, () -> true);
        }
        var local = observability.localLogWorker(workerId);
        if (local.isPresent()) {
            var identity = local.orElseThrow();
            return logs.open(identity, () -> observability.isCurrent(identity));
        }
        return WorkerAppLogRelay.open(observability.remoteLogs(workerId, authorization));
    }
}
