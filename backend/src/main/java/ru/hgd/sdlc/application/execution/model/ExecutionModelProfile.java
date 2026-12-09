package ru.hgd.sdlc.application.execution.model;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.regex.Pattern;

/** Only public deployment identifiers enter this canonical key. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ExecutionModelProfile(String codingAgent, String executionProfileKey, String profileRevision,
                                    String credentialScope, String credentialScopeRevision) {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");

    public ExecutionModelProfile {
        validate(codingAgent);
        validate(executionProfileKey);
        validate(profileRevision);
        validate(credentialScope);
        validate(credentialScopeRevision);
    }

    private static void validate(String component) {
        if (component == null || !IDENTIFIER.matcher(component).matches()) {
            throw new IllegalArgumentException("Invalid model profile identifier");
        }
    }

    public String key() {
        // These validated identifiers need no escaping in RFC 8785's canonical string encoding.
        return "v1:" + ChecksumUtil.sha256("""
                ["%s","%s","%s","%s","%s"]""".formatted(
                codingAgent, executionProfileKey, profileRevision, credentialScope, credentialScopeRevision));
    }
}
