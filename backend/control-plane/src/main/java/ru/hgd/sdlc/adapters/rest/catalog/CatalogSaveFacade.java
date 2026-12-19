package ru.hgd.sdlc.adapters.rest.catalog;

import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillRestMapper;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillSaveRequest;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentRestMapper;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentSaveRequest;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowSaveRequest;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.WorkflowRestMapper;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillCommandUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentCommandUseCase;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowCommandUseCase;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.domain.auth.User;

import java.util.function.Supplier;

/** Coordinates the HTTP receipt with Catalog's mutation and publication transaction. */
public class CatalogSaveFacade {
    private final OperationGateway gateway;
    private final CatalogOperations operations;
    private final UserIdentityQueries users;
    private final FlowCommandUseCase flows;
    private final SkillCommandUseCase skills;
    private final SubagentCommandUseCase subagents;
    private final WorkflowRestMapper workflowMapper;
    private final SkillRestMapper skillMapper;
    private final SubagentRestMapper subagentMapper;
    private final FlowYamlParser flowYamlParser;

    public CatalogSaveFacade(OperationGateway gateway, CatalogOperations operations, UserIdentityQueries users,
            FlowCommandUseCase flows, SkillCommandUseCase skills, SubagentCommandUseCase subagents,
            WorkflowRestMapper workflowMapper, SkillRestMapper skillMapper, SubagentRestMapper subagentMapper,
            FlowYamlParser flowYamlParser) {
        this.gateway = gateway;
        this.operations = operations;
        this.users = users;
        this.flows = flows;
        this.skills = skills;
        this.subagents = subagents;
        this.workflowMapper = workflowMapper;
        this.skillMapper = skillMapper;
        this.subagentMapper = subagentMapper;
        this.flowYamlParser = flowYamlParser;
    }

    public FlowResponse saveFlow(String flowId, FlowSaveRequest request, User actor) {
        return save(FlowResponse.class, actor, () -> {
            var saved = flows.save(workflowMapper.toSaveFlowCommand(flowId, request, actor));
            return workflowMapper.toFlowResponse(saved, flowYamlParser.parse(saved.getFlowYaml()));
        });
    }

    public SkillResponse saveSkill(String skillId, SkillSaveRequest request, User actor) {
        return save(SkillResponse.class, actor,
                () -> skillMapper.toSkillResponse(skills.save(skillMapper.toSaveCommand(skillId, request, actor))));
    }

    public SubagentResponse saveSubagent(String subagentId, SubagentSaveRequest request, User actor) {
        return save(SubagentResponse.class, actor, () -> subagentMapper.toSubagentResponse(
                subagents.save(subagentMapper.toSaveCommand(subagentId, request, actor))));
    }

    private <T> T save(Class<T> responseType, User actor, Supplier<T> apply) {
        return gateway.command(IdempotencyAspect.delegatedRequest(responseType),
                () -> requireCatalogEdit(actor),
                () -> {
                    operations.lockForMutation();
                    return null;
                },
                ignored -> new OperationGateway.Response<>(200, apply.get())).body();
    }

    private void requireCatalogEdit(User actor) {
        User current = actor == null || actor.getId() == null
                ? null : users.findById(actor.getId()).orElse(null);
        IdentityAuthorization.requireCatalogEdit(current);
    }
}
