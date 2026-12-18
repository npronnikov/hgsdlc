package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantPromptConstruction;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@RequiredArgsConstructor
@Service
public class AssistantPromptBuilder implements AssistantPromptConstruction {

    private final RunContextFetcher runContextFetcher;
    private final PromptAssembler promptAssembler;
    private final AssistantPageContextService pageContextService;
    private final AuthorizationService authorizationService;

    public String build(List<AssistantChatMessageEntity> history, ChatContext context, User user) {
        return buildWithCounts(history, context, user, null).prompt();
    }

    // Non-null dedup skips unchanged <page_data> blocks on a warm ACP session; null keeps always-emit behavior.
    public String build(
            List<AssistantChatMessageEntity> history,
            ChatContext context,
            User user,
            ContextDedup dedup
    ) {
        return buildWithCounts(history, context, user, dedup).prompt();
    }

    // Wraps dedup in a pass-through counter; null dedup yields 0/0 (the always-emit overload is not counted).
    @Override
    public BuildResult buildWithCounts(
            List<AssistantChatMessageEntity> history,
            ChatContext context,
            User user,
            ContextDedup dedup
    ) {
        CountingContextDedup counter = dedup == null ? null : new CountingContextDedup(dedup);
        String prompt = compose(history, context, user, counter);
        return new BuildResult(
                prompt,
                counter == null ? 0 : counter.inlined,
                counter == null ? 0 : counter.deduped
        );
    }

    public record BuildResult(String prompt, int inlinedBlocks, int dedupedBlocks) implements AssistantPromptConstruction.Result {}

    private static final class CountingContextDedup implements ContextDedup {
        private final ContextDedup delegate;
        private int inlined;
        private int deduped;

        CountingContextDedup(ContextDedup delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean seen(String hash) {
            return delegate.seen(hash);
        }

        @Override
        public void record(String hash, int bodyChars) {
            delegate.record(hash, bodyChars);
            inlined++;
        }

        @Override
        public boolean shouldSkip(String hash, int bodyChars) {
            boolean skip = delegate.shouldSkip(hash, bodyChars);
            if (skip) {
                deduped++;
            }
            return skip;
        }

        // Run-level freshness bypasses the block counters: one skipped fetch is not one skipped block.
        @Override
        public boolean shouldSkipRun(String hash) {
            return delegate.shouldSkipRun(hash);
        }

        @Override
        public void recordRun(String hash) {
            delegate.recordRun(hash);
        }
    }

    private String compose(
            List<AssistantChatMessageEntity> history,
            ChatContext context,
            User user,
            ContextDedup dedup
    ) {
        RunContextFetcher.Authorized authorized = runContextFetcher.authorizeAndCollect(context, user);

        StringBuilder blocks = new StringBuilder();
        PageDataFence.Budget budget = new PageDataFence.Budget(PageDataFence.TOTAL_PAGE_DATA_BUDGET);
        Map<UUID, GateInstanceEntity> gateByRun = new LinkedHashMap<>();
        Set<UUID> emittedProjectIds = new LinkedHashSet<>();
        AssistantScreen screen = (context != null && context.ui() != null && context.ui().screen() != null)
                ? context.ui().screen() : AssistantScreen.UNKNOWN;
        // Live debug/benchmark selections must precede other data and be re-emitted
        // even when returning A -> B -> A within a warm session.
        if (screen == AssistantScreen.FLOW_DEBUG || screen == AssistantScreen.BENCHMARK) {
            for (var block : pageContextService.resolve(screen, context, user)) {
                // Selection/live YAML can return A -> B -> A without a resource-version
                // change. A previously-seen hash must not leave B as the latest state.
                PageDataFence.appendBlock(blocks, block.source(), block.id(), block.body(), budget, null);
            }
        }

        // STEP 2: fetch (already-authorized) + STEP 3 redact + STEP 4 fence + STEP 5 cap.
        runContextFetcher.fetchRunBlocks(blocks, authorized, user, screen, budget, gateByRun, emittedProjectIds, dedup,
                screen == AssistantScreen.FLOW_DEBUG ? context.changes().stream().filter(c -> c != null).findFirst().orElse(null) : null);
        for (Project project : authorized.projectsById().values()) {
            if (project == null || !emittedProjectIds.add(project.getId())) {
                continue;
            }
            PageDataFence.appendBlock(blocks, "PROJECT", String.valueOf(project.getId()),
                    runContextFetcher.projectJson(project), budget, dedup);
        }
        // Non-run-centric screen content resolved + fenced through the same path.
        if (screen != AssistantScreen.UNKNOWN && screen != AssistantScreen.FLOW_DEBUG && screen != AssistantScreen.BENCHMARK) {
            for (AssistantPageContextService.ContextBlock block : pageContextService.resolve(screen, context, user)) {
                PageDataFence.appendBlock(blocks, block.source(), block.id(), block.body(), budget, dedup);
                if (budget.exhausted()) {
                    break;
                }
            }
        }

        return promptAssembler.assemble(history, context, workingContext(authorized, gateByRun), blocks, dedup,
                authorizationService.canViewAppLogs(user));
    }

    private PromptAssembler.WorkingContext workingContext(RunContextFetcher.Authorized authorized,
                                                          Map<UUID, GateInstanceEntity> gateByRun) {
        var run = authorized.firstRun();
        if (run == null) return null;
        var gate = gateByRun.get(run.getId());
        var project = authorized.projectsById().get(run.getProjectId());
        return new PromptAssembler.WorkingContext(run.getId(), run.getStatus() == null ? null : run.getStatus().name(),
                run.getCurrentNodeId(), run.getFlowCanonicalName(),
                gate == null || gate.getStatus() == null ? null : gate.getStatus().name(),
                project == null ? null : project.getId(), project == null ? null : project.getName());
    }
}
