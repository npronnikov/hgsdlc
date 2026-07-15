package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.exception.CodingAgentException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.util.List;

public class StubClaudeCodingAgentStrategy extends ClaudeCodingAgentStrategy {

    private static final String STUB_SCRIPT =
            "set -e; mkdir -p src/review; "
                    + "printf 'line one\\nline two\\nline three\\nline four\\nline five\\n' > src/review/Alpha.txt; "
                    + "printf '# Beta\\nbeta body A\\nbeta body B\\n' > src/review/Beta.md; "
                    + "echo '[e2e stub claude agent] created src/review/Alpha.txt and src/review/Beta.md'";

    private static final List<String> STUB_COMMAND = List.of("bash", "-c", STUB_SCRIPT);

    public StubClaudeCodingAgentStrategy(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        super(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }

    @Override
    public AgentInvocationContext materializeWorkspace(CodingAgentPort.MaterializationRequest request)
            throws CodingAgentException {
        AgentInvocationContext ctx = super.materializeWorkspace(request);
        return new AgentInvocationContext(
                ctx.workingDirectory(),
                STUB_COMMAND,
                ctx.promptPath(),
                ctx.skillsRoot(),
                ctx.stdoutPath(),
                ctx.stderrPath(),
                ctx.promptPackage()
        );
    }
}
