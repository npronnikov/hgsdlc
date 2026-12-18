package ru.hgd.sdlc.application.execution.support;

import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

/** Resolves the identity once, before an approval can mutate a repository. */
@Service
public class GateCommitIdentityResolver {
    private final ProjectCommitSettingsService projectSettings;
    private final RunGitIdentitySettings settings;
    private final UserAccountPolicy userAccountPolicy;

    public GateCommitIdentityResolver(ProjectCommitSettingsService projectSettings,
            RunGitIdentitySettings settings, UserAccountPolicy userAccountPolicy) {
        this.projectSettings = projectSettings;
        this.settings = settings;
        this.userAccountPolicy = userAccountPolicy;
    }

    public ApprovalIdentity resolve(UUID projectId, String humanLogin) {
        requireSafeApproverUsername(humanLogin);
        GateCommitIdentityMode mode = projectSettings.get(projectId).mode();
        ApprovalIdentity technical = resolveTechnical();
        if (mode == GateCommitIdentityMode.TECHNICAL || humanLogin == null) {
            return technical;
        }
        if (mode != GateCommitIdentityMode.PLATFORM_USER) {
            throw new ValidationException("Unsupported gate commit identity mode");
        }
        if (!userAccountPolicy.isValidCommitLogin(humanLogin)) {
            throw new ValidationException("Approval username is invalid for a Git commit identity");
        }
        return new ApprovalIdentity(humanLogin, humanLogin + "@hgsdlc.com",
                technical.committerName(), technical.committerEmail(), GateCommitIdentityMode.PLATFORM_USER);
    }

    /** Compatibility path for intents written before approval identities were persisted. */
    public ApprovalIdentity resolveTechnical() {
        return technicalIdentity(settings);
    }

    static ApprovalIdentity technicalIdentity(RunGitIdentitySettings settings) {
        var runtime = settings.runtimeGitIdentity();
        String name = runtime == null ? null : TextUtil.trimToNull(runtime.username());
        String email = runtime == null ? null : TextUtil.trimToNull(runtime.email());
        if (name == null || email == null) {
            throw new ValidationException("Runtime local git identity is empty");
        }
        return new ApprovalIdentity(name, email, name, email, GateCommitIdentityMode.TECHNICAL);
    }

    /** Allows legacy login characters while excluding commit-message line injection. */
    public static void requireSafeApproverUsername(String approverUsername) {
        if (approverUsername != null && approverUsername.codePoints().anyMatch(codePoint ->
                Character.isISOControl(codePoint)
                        || Character.getType(codePoint) == Character.LINE_SEPARATOR
                        || Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR)) {
            throw new ValidationException("Approver username contains control or line separator characters");
        }
    }

    public record ApprovalIdentity(String authorName, String authorEmail,
            String committerName, String committerEmail, GateCommitIdentityMode mode) {
        public ApprovalIdentity {
            if (TextUtil.trimToNull(authorName) == null || TextUtil.trimToNull(authorEmail) == null
                    || TextUtil.trimToNull(committerName) == null || TextUtil.trimToNull(committerEmail) == null
                    || mode == null) {
                throw new ValidationException("Approval Git identity is incomplete");
            }
        }
    }
}
