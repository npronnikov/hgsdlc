package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.application.shared.validation.GitRefRules;
import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.UUID;

@Component
public class CreateRunValidator {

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
        if (command.publishMode() == null || command.publishMode().isBlank()) {
            throw new ValidationException("publish_mode is required");
        }
        if (command.aiSessionMode() == null || command.aiSessionMode().isBlank()) {
            throw new ValidationException("ai_session_mode is required");
        }
        if (command.env() != null && command.env().size() > 100) {
            throw new ValidationException("env supports up to 100 keys");
        }
        // V10: Git-правила и длина веток — до любых side effects запуска.
        ViolationCollector branches = new ViolationCollector();
        GitRefRules.branch(branches, ValidationViolation.Location.BODY, "/target_branch",
                "target_branch", TextUtil.trimToNull(command.targetBranch()));
        GitRefRules.branch(branches, ValidationViolation.Location.BODY, "/work_branch",
                "work_branch", TextUtil.trimToNull(command.workBranch()));
        if (command.repositoryBranchOverrides() != null) {
            command.repositoryBranchOverrides().forEach((alias, branch) -> GitRefRules.branch(branches,
                    ValidationViolation.Location.BODY,
                    "/repository_branch_overrides/" + StorageConstraints.escapeSegment(String.valueOf(alias)),
                    "branch override for " + alias, branch));
        }
        branches.throwIfAny();
        // Мультирепо PR-группа опирается на детерминированные work-ветки run/<runId>: кастомный
        // work_branch на нескольких репо дал бы общую head-ветку и сломал find-or-create PR при
        // retry. Покрывает и прямой запуск, и расписания (валидация командой едина).
        if (resolvePublishMode(command.publishMode()) == RunPublishMode.PR
                && command.repositoryAliases() != null
                && command.repositoryAliases().size() > 1
                && TextUtil.trimToNull(command.workBranch()) != null) {
            throw new ValidationException("work_branch cannot be customized for multi-repository PR runs");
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
        try {
            return RunPublishMode.fromApiValue(rawPublishMode);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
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

    public String resolveWorkBranch(UUID runId, String rawWorkBranch, String rawTargetBranch, boolean debugMode) {
        String targetBranch = normalizeBranch(rawTargetBranch);
        // debug-run владеет своей веткой debug/{runId}: клиентское значение игнорируется
        String resolved = debugMode ? null : TextUtil.trimToNull(rawWorkBranch);
        if (resolved == null) {
            resolved = (debugMode ? "debug/" : "run/") + runId;
        }
        if (resolved.equals(targetBranch)) {
            throw new ValidationException("work_branch must differ from target_branch");
        }
        return resolved;
    }
}
