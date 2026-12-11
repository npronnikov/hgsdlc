package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnArtifacts;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class BenchmarkAssistantArtifacts implements AssistantTurnArtifacts {
    private final BenchPageContextResolver contextResolver;
    private final BenchmarkAssistantLogs logs;

    @Override
    public Map<String, String> files(ChatContext context, User user) {
        try {
            var selection = contextResolver.selection(context, user);
            if (selection == null || selection.evaluation() == null) return Map.of();
            return logs.files(selection.runId(), selection.caseId(), selection.evaluation().id());
        } catch (RuntimeException ex) {
            // Also clears previous data when access was revoked or the evidence was deleted.
            return Map.of();
        }
    }
}
