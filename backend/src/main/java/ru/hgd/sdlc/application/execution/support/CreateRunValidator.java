package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.PrCommitStrategy;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.UUID;

@Component
public class CreateRunValidator {

    private final SettingsService settingsService;

    public CreateRunValidator(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    public void validateCreateRunCommand(CreateRunCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        if (command.projectId() == null) {
            throw new ValidationException("project_id is required");
        }
        if (command.flowCanonicalName() == null || command.flowCanonicalName().isBlank()) {
            throw new ValidationException("flow_canonical_name is required");
        }
        if (command.featureRequest() == null || command.featureRequest().isBlank()) {
            throw new ValidationException("feature_request is required");
        }
        if (command.launchSource() == null || command.launchSource().isBlank()) {
            throw new ValidationException("launch_source is required");
        }
        if (command.targetBranch() == null || command.targetBranch().isBlank()) {
            throw new ValidationException("target_branch is required");
        }
        if (command.publishMode() == null || command.publishMode().isBlank()) {
            throw new ValidationException("publish_mode is required");
        }
        if (command.aiSessionMode() == null || command.aiSessionMode().isBlank()) {
            throw new ValidationException("ai_session_mode is required");
        }
        if (command.env() != null && command.env().size() > 100) {
            throw new ValidationException("env supports up to 100 keys");
        }
    }

    public boolean resolveSkipGates(User user) {
        if (user == null) {
            return false;
        }
        var effectiveRoles = user.getEffectiveRoles();
        return effectiveRoles.size() == 1 && effectiveRoles.contains(Role.PRODUCT_OWNER);
    }

    public RunPublishMode resolvePublishMode(String rawPublishMode) {
        String normalized = TextUtil.normalize(TextUtil.trimToNull(rawPublishMode));
        if ("branch".equals(normalized)) {
            return RunPublishMode.BRANCH;
        }
        if ("local".equals(normalized)) {
            return RunPublishMode.LOCAL;
        }
        if ("direct_push".equals(normalized)) {
            return RunPublishMode.DIRECT_PUSH;
        }
        if ("pr".equals(normalized)) {
            return RunPublishMode.PR;
        }
        throw new ValidationException("publish_mode must be local, branch, direct_push or pr");
    }

    public RunLaunchSource resolveLaunchSource(String rawLaunchSource) {
        try {
            return RunLaunchSource.fromApiValue(rawLaunchSource);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    public RunGateMode resolveGateMode(String rawMode) {
        String trimmed = TextUtil.trimToNull(rawMode);
        if (trimmed == null) {
            return RunGateMode.REQUIRE_ALL_GATES;
        }
        String normalized = TextUtil.normalize(trimmed);
        try {
            return RunGateMode.fromApiValue(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported gate_mode: " + normalized);
        }
    }

    public PrCommitStrategy resolvePrCommitStrategy(RunPublishMode publishMode, String rawStrategy) {
        if (publishMode != RunPublishMode.PR) {
            return null;
        }
        String normalized = TextUtil.normalize(TextUtil.trimToNull(rawStrategy));
        if (normalized == null || normalized.isBlank() || "squash".equals(normalized)) {
            return PrCommitStrategy.SQUASH;
        }
        throw new ValidationException("pr_commit_strategy must be squash");
    }

    public void validatePublishModeAvailability(RunPublishMode publishMode) {
        if (publishMode != RunPublishMode.PR) {
            return;
        }
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String scmApiBaseUrl = TextUtil.trimToNull(settings.scmApiBaseUrl());
        String scmApiToken = TextUtil.trimToNull(settings.scmApiToken());
        if (scmApiBaseUrl == null || scmApiBaseUrl.isBlank() || scmApiToken == null || scmApiToken.isBlank()) {
            throw new ValidationException("publish_mode=pr is unavailable: configure scm_api_base_url and scm_api_token");
        }
    }

    public AiSessionMode resolveAiSessionMode(String aiSessionModeRaw) {
        try {
            return AiSessionMode.fromApiValue(aiSessionModeRaw == null ? null : aiSessionModeRaw.trim());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    public String normalizeBranch(String branch) {
        String normalized = TextUtil.trimToNull(branch);
        if (normalized == null) {
            return "main";
        }
        return normalized;
    }

    public String resolveWorkBranch(UUID runId, String rawWorkBranch, String rawTargetBranch) {
        String targetBranch = normalizeBranch(rawTargetBranch);
        String resolved = TextUtil.trimToNull(rawWorkBranch);
        if (resolved == null) {
            resolved = "run/" + runId;
        }
        if (resolved.equals(targetBranch)) {
            throw new ValidationException("work_branch must differ from target_branch");
        }
        return resolved;
    }
}
