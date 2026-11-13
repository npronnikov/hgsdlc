package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatChange;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read-only debugger context. Availability is computed by the same query as the UI. */
@Component
@RequiredArgsConstructor
public class FlowDebugPageContextResolver implements PageContextResolver {
    private static final int YAML_CAP = 8 * 1024;
    private static final int ATTEMPT_CAP = 20;
    private final AuthorizeUseCase authorization;
    private final FlowQueryUseCase flows;
    private final ExecutionDebugContinuationQueryUseCase continuationQuery;
    private final DebugContinuationRepository continuations;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.FLOW_DEBUG;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        UUID runId = AssistantContextRender.parseUuid(AssistantContextRender.firstEntityId(context, "RUN"));
        RunEntity run = runId == null ? null : authorization.requireRunView(runId, user);
        authorization.requireCatalogView(user);
        String flowId = AssistantContextRender.firstEntityId(context, "FLOW");
        ChatChange live = context.changes().stream().filter(c -> c != null).findFirst().orElse(null);
        FlowVersion draft = resolveDraft(flowId, live, run);
        List<AssistantPageContextService.ContextBlock> blocks = new ArrayList<>();
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("runId", runId);
        state.put("flowId", flowId);
        state.put("flowCanonicalName", draft == null ? null : draft.getCanonicalName());
        state.put("draftAvailable", draft != null && draft.getStatus() == FlowStatus.DRAFT);
        state.put("selectedNodeId", live == null ? null : live.selectedNodeId());
        state.put("selectedNodeExecutionId", live == null ? null : live.selectedNodeExecutionId());
        state.put("draftDirty", live == null ? null : live.draftDirty());
        state.put("tab", live == null ? null : live.tab());
        state.put("selectionSource", "client");
        blocks.add(block("FLOW_DEBUG", flowId, state));

        if (run != null && run.isDebugMode()) {
            Map<String, Object> continuation = new LinkedHashMap<>();
            var options = continuationQuery.options(run,
                    live != null && live.selectedNodeId() != null ? live.selectedNodeId() : run.getCurrentNodeId());
            continuation.put("compatible", options.compatible());
            continuation.put("reason", options.reason());
            continuation.put("changedPaths", options.changedPaths());
            continuation.put("draftResourceVersion", options.draftResourceVersion());
            continuation.put("runResourceVersion", options.runResourceVersion());
            var attempts = options.attempts() == null ? List.<DebugContinuationOptionsResult.Attempt>of()
                    : options.attempts();
            // Retain the selected attempt even when older than the bounded window.
            var selected = attempts.stream().filter(a -> live != null
                    && String.valueOf(a.nodeExecutionId()).equals(live.selectedNodeExecutionId())).findFirst();
            var bounded = new ArrayList<>(attempts.subList(Math.max(0, attempts.size() - ATTEMPT_CAP), attempts.size()));
            selected.filter(a -> !bounded.contains(a)).ifPresent(a -> {
                if (bounded.size() == ATTEMPT_CAP) bounded.removeFirst();
                bounded.addFirst(a);
            });
            continuation.put("attempts", bounded);
            continuation.put("attemptsTruncated", attempts.size() > ATTEMPT_CAP);
            continuation.put("operation", continuations.findLatestByRunId(runId).map(op -> {
                Map<String, Object> operation = new LinkedHashMap<>();
                operation.put("id", op.getId());
                operation.put("status", op.getStatus());
                operation.put("failureCode", op.getFailureCode());
                operation.put("checkpointNodeExecutionId", op.getCheckpointNodeExecutionId());
                return operation;
            }).orElse(null));
            blocks.add(block("DEBUG_CONTINUATION", runId.toString(), continuation));
        }
        if (draft != null) {
            Map<String, Object> saved = new LinkedHashMap<>();
            saved.put("flowId", draft.getFlowId());
            saved.put("canonicalName", draft.getCanonicalName());
            saved.put("resourceVersion", draft.getResourceVersion());
            saved.put("status", draft.getStatus());
            saved.put("publicationStatus", draft.getPublicationStatus());
            saved.put("flowYaml", AssistantContextRender.redactCapped(draft.getFlowYaml(), YAML_CAP));
            blocks.add(block("FLOW_DEBUG_DRAFT", draft.getCanonicalName(), saved));
            if (live != null && live.currentYaml() != null
                    && draft.getCanonicalName().equals(live.flowCanonicalName())) {
                Map<String, Object> unsaved = new LinkedHashMap<>();
                unsaved.put("canonicalName", draft.getCanonicalName());
                unsaved.put("draftDirty", live.draftDirty());
                unsaved.put("currentYaml", AssistantContextRender.capHead(SecretRedactor.redact(live.currentYaml()), YAML_CAP));
                blocks.add(block("FLOW_DEBUG_UNSAVED", draft.getCanonicalName(), unsaved));
            }
        }
        return blocks;
    }

    private FlowVersion resolveDraft(String flowId, ChatChange live, RunEntity run) {
        if (flowId == null) return null;
        String canonical = live == null ? null : live.flowCanonicalName();
        if (canonical == null && run != null) canonical = run.getFlowCanonicalName();
        if (canonical != null && canonical.startsWith(flowId + "@")) {
            return flows.getVersion(flowId, canonical.substring(flowId.length() + 1));
        }
        return flows.getVersions(flowId).stream().filter(v -> v.getStatus() == FlowStatus.DRAFT)
                .findFirst().orElse(null);
    }

    private AssistantPageContextService.ContextBlock block(String source, String id, Map<String, Object> body) {
        return new AssistantPageContextService.ContextBlock(source, id, AssistantContextRender.json(objectMapper, body));
    }
}
