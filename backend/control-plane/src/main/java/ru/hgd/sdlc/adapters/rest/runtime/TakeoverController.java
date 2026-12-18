package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.port.in.TakeoverActions;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class TakeoverController {
    private final TakeoverActions takeover;

    public TakeoverController(TakeoverActions takeover) {
        this.takeover = takeover;
    }

    @PostMapping("/gates/{gateId}/takeover/start")
    public TakeoverResponse startTakeover(
            @PathVariable UUID gateId,
            @RequestBody GateTakeoverStartRequest request,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        return toTakeoverResponse(takeover.startTakeover(gateId,
                toStartTakeoverCommand(request), user, authorization), "takeover_start", null);
    }

    @PostMapping("/gates/{gateId}/takeover/continue")
    public TakeoverResponse continueTakeover(
            @PathVariable UUID gateId,
            @RequestBody GateTakeoverContinueRequest request,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        CompleteTakeoverCommand command = toCompleteTakeoverCommand(request);
        return toTakeoverResponse(takeover.completeTakeover(gateId, command, user, authorization),
                command.completionMode().approvesGate() ? "on_approve" : null, command.completionMode().apiValue());
    }

    private static TakeoverResponse toTakeoverResponse(TakeoverResult result,
            String transition, String completionMode) {
        return new TakeoverResponse(result.gateId(), result.status().name().toLowerCase(Locale.ROOT),
                result.resourceVersion(), result.runStatus().name().toLowerCase(Locale.ROOT), transition, completionMode);
    }

    private static StartTakeoverCommand toStartTakeoverCommand(GateTakeoverStartRequest request) {
        return new StartTakeoverCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.takeoverMode()
        );
    }

    static CompleteTakeoverCommand toCompleteTakeoverCommand(GateTakeoverContinueRequest request) {
        TakeoverCompletionMode completionMode = request.completionMode() != null
                ? TakeoverCompletionMode.fromApiValue(request.completionMode())
                : Boolean.TRUE.equals(request.withoutApproval())
                        ? TakeoverCompletionMode.RETURN_TO_GATE
                        : TakeoverCompletionMode.APPROVE_AND_CONTINUE;
        return new CompleteTakeoverCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.expectedRemoteHeadSha(),
                Boolean.TRUE.equals(request.allowUnchangedTakeover()),
                completionMode
        );
    }

    public record GateTakeoverStartRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("comment") String comment,
            @JsonProperty("takeover_mode") String takeoverMode
    ) {}

    public record GateTakeoverContinueRequest(
            @JsonProperty("expected_gate_version") Long expectedGateVersion,
            @JsonProperty("comment") String comment,
            @JsonProperty("expected_remote_head_sha") String expectedRemoteHeadSha,
            @JsonProperty("allow_unchanged_takeover") Boolean allowUnchangedTakeover,
            @JsonProperty("completion_mode") String completionMode,
            @JsonProperty("without_approval") Boolean withoutApproval
    ) {}

    public record TakeoverResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("status") String status,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("next_run_status") String nextRunStatus,
            @JsonProperty("transition") String transition,
            @JsonProperty("completion_mode") String completionMode
    ) {}
}
