package ru.hgd.sdlc.application.catalog.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.result.AiClarificationConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.RoutingType;
import ru.hgd.sdlc.domain.catalog.workflow.StepSummaryFile;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.util.*;
import java.util.regex.PatternSyntaxException;

@Component
public class FlowValidator {
    private static final int MAX_TITLE_LENGTH = 255;
    private static final int MAX_DESCRIPTION_LENGTH = 1024;
    private static final Set<String> SESSION_POLICY_VALUES = Set.of("new_session", "resume_previous_session");
    private static final Set<String> AI_SYSTEM_HANDLERS = Set.of(TransitionName.ON_SUCCESS, TransitionName.ON_FAILURE);
    private static final Set<String> GATE_SYSTEM_HANDLERS = Set.of(
            TransitionName.ON_SUBMIT, TransitionName.ON_APPROVE, TransitionName.ON_REWORK);

    private final CatalogTextLength textLength;

    public FlowValidator(CatalogTextLength textLength) {
        this.textLength = textLength;
    }

    public List<String> validate(FlowModel flow) {
        List<String> errors = new ArrayList<>();
        if (flow == null) {
            errors.add("Flow model is required");
            return errors;
        }
        if (flow.getTitle() != null && textLength.count(flow.getTitle().trim()) > MAX_TITLE_LENGTH) {
            errors.add("flow_yaml.title must be at most " + MAX_TITLE_LENGTH + " characters");
        }
        if (flow.getDescription() != null && textLength.count(flow.getDescription()) > MAX_DESCRIPTION_LENGTH) {
            errors.add("flow_yaml.description must be at most " + MAX_DESCRIPTION_LENGTH + " characters");
        }
        if (flow.getEnvFields() != null) {
            Set<String> envKeys = new HashSet<>();
            for (var field : flow.getEnvFields()) {
                if (field == null || field.key() == null || field.key().isBlank()
                        || field.title() == null || field.title().isBlank()) {
                    errors.add("env_fields entries require a nonblank key and title");
                } else if (!envKeys.add(field.key())) {
                    errors.add("Duplicate env_fields key: " + field.key());
                }
            }
        }
        if (flow.getNodes() == null || flow.getNodes().isEmpty()) {
            errors.add("Flow has no nodes");
            return errors;
        }
        Map<String, NodeModel> nodesById = new HashMap<>();
        Set<String> duplicates = new HashSet<>();
        for (NodeModel node : flow.getNodes()) {
            if (node.getId() == null || node.getId().isBlank()) {
                errors.add("Node id is required");
                continue;
            }
            if (nodesById.containsKey(node.getId())) {
                duplicates.add(node.getId());
            } else {
                nodesById.put(node.getId(), node);
            }
        }
        for (String duplicate : duplicates) {
            errors.add("Duplicate node id: " + duplicate);
        }

        if (flow.getStartNodeId() == null || flow.getStartNodeId().isBlank()) {
            errors.add("start_node_id is required");
        } else if (!nodesById.containsKey(flow.getStartNodeId())) {
            errors.add("start_node_id does not exist: " + flow.getStartNodeId());
        }
        if (flow.getFailureNodeId() == null || flow.getFailureNodeId().isBlank()) {
            errors.add("failure_node_id is required");
        } else if (!nodesById.containsKey(flow.getFailureNodeId())) {
            errors.add("failure_node_id does not exist: " + flow.getFailureNodeId());
        } else {
            NodeModel failureNode = nodesById.get(flow.getFailureNodeId());
            if (!NodeKind.TERMINAL.equals(normalizeNodeKind(failureNode))) {
                errors.add("failure_node_id must reference a terminal node: " + flow.getFailureNodeId());
            }
        }

        // Compute cyclic edges before per-node validation so we can check max_loop_count
        Set<String> cyclicEdges = computeCyclicEdges(flow.getStartNodeId(), nodesById);

        for (NodeModel node : nodesById.values()) {
            validateNode(node, nodesById, flow.getStartNodeId(), cyclicEdges, errors);
        }
        validateHumanInputPredecessorContracts(nodesById, errors);
        errors.addAll(FlowGroupValidator.validate(flow));
        validateMultirepositoryProjectPaths(flow, nodesById.values(), errors);

        if (flow.getStartNodeId() != null && nodesById.containsKey(flow.getStartNodeId())) {
            Set<String> reachable = computeReachable(flow.getStartNodeId(), nodesById);
            // Runtime routes unrecoverable errors to this terminal without an explicit handler.
            NodeModel failureNode = nodesById.get(flow.getFailureNodeId());
            if (failureNode != null && NodeKind.TERMINAL.equals(normalizeNodeKind(failureNode))) {
                reachable.add(flow.getFailureNodeId());
            }
            for (String nodeId : nodesById.keySet()) {
                if (!reachable.contains(nodeId)) {
                    errors.add("Unreachable node: " + nodeId);
                }
            }
        }

        return errors;
    }

    private void validateMultirepositoryProjectPaths(
            FlowModel flow,
            Collection<NodeModel> nodes,
            List<String> errors
    ) {
        boolean multirepo = flow.isMultirepositoryEnabled();
        for (NodeModel node : nodes) {
            if (node == null) {
                continue;
            }
            if (node.getExecutionContext() != null) {
                for (ExecutionContextEntry entry : node.getExecutionContext()) {
                    if (entry != null && "project".equals(normalize(entry.getScope()))) {
                        validateProjectPathForMultirepoMode(multirepo, entry.getPath(), errors);
                    }
                }
            }
            if (node.getProducedArtifacts() != null) {
                for (PathRequirement entry : node.getProducedArtifacts()) {
                    if (entry != null && "project".equals(normalize(entry.getScope()))) {
                        validateProjectPathForMultirepoMode(multirepo, entry.getPath(), errors);
                    }
                }
            }
            if (node.getExpectedMutations() != null) {
                for (PathRequirement entry : node.getExpectedMutations()) {
                    if (entry != null && "project".equals(normalize(entry.getScope()))) {
                        validateProjectPathForMultirepoMode(multirepo, entry.getPath(), errors);
                    }
                }
            }
        }
    }

    private void validateProjectPathForMultirepoMode(boolean multirepo, String path, List<String> errors) {
        String normalized = normalizePath(path);
        if (normalized == null) {
            return;
        }
        int colon = normalized.indexOf(':');
        boolean hasAliasColon = colon > 0 && colon < normalized.length() - 1;
        if (multirepo && !hasAliasColon) {
            errors.add("multirepository project path must use alias:path: " + normalized);
            return;
        }
        if (!multirepo && hasAliasColon) {
            errors.add("single-repository project path must not use alias:path: " + normalized);
            return;
        }
        if (multirepo) {
            try {
                RepositoryAlias.requireValid(normalized.substring(0, colon));
            } catch (ValidationException ex) {
                errors.add(ex.getMessage());
            }
            validateRelativeProjectPath(normalized.substring(colon + 1), normalized, errors);
        } else {
            validateRelativeProjectPath(normalized, normalized, errors);
        }
    }

    private void validateRelativeProjectPath(String path, String original, List<String> errors) {
        String normalized = normalizePath(path);
        if (normalized == null) {
            errors.add("project path is required: " + original);
            return;
        }
        if (normalized.startsWith("/") || normalized.contains("..")) {
            errors.add("project path must be relative and stay inside repository: " + original);
        }
    }

    private void validateNode(
            NodeModel node,
            Map<String, NodeModel> nodesById,
            String startNodeId,
            Set<String> cyclicEdges,
            List<String> errors
    ) {
        String nodeKind = normalize(node.getNodeKind());
        if (nodeKind == null) {
            nodeKind = normalize(node.getType());
        }
        if (nodeKind == null) {
            errors.add("Node type is required: " + node.getId());
            return;
        }
        if (!Set.of(NodeKind.AI, NodeKind.COMMAND, NodeKind.HUMAN_INPUT, NodeKind.HUMAN_APPROVAL, NodeKind.TERMINAL,
                NodeKind.EXTERNAL_GATE).contains(nodeKind)) {
            errors.add("Unsupported node type: " + node.getId());
            return;
        }
        validateExecutionContext(node, nodeKind, nodesById, errors);
        validateDeclaredOutputs(node, nodeKind, errors);
        validateClarification(node, nodeKind, errors);

        if (node.getSkillRefs() != null && !node.getSkillRefs().isEmpty() && !NodeKind.AI.equals(nodeKind)) {
            errors.add("skill_refs only allowed for AI nodes: " + node.getId());
        }
        if (node.getSubagentRefs() != null && !node.getSubagentRefs().isEmpty() && !NodeKind.AI.equals(nodeKind)) {
            errors.add("subagent_refs only allowed for AI nodes: " + node.getId());
        }
        if (node.getMcpRefs() != null && !node.getMcpRefs().isEmpty() && !NodeKind.AI.equals(nodeKind)) {
            errors.add("mcp_refs only allowed for AI nodes: " + node.getId());
        }

        if (NodeKind.TERMINAL.equals(nodeKind)) {
            validateTerminal(node, errors);
            return;
        }
        if (NodeKind.AI.equals(nodeKind) || NodeKind.COMMAND.equals(nodeKind)) {
            validateExecutor(node, nodeKind, startNodeId, nodesById, cyclicEdges, errors);
            return;
        }
        if (NodeKind.EXTERNAL_GATE.equals(nodeKind)) {
            validateExternalGate(node, nodesById, errors);
            return;
        }
        validateGate(node, nodeKind, nodesById, cyclicEdges, errors);
    }

    /**
     * external_gate объявляет только provider type (adapter.type); конфигурация и
     * секрет выбираются late binding-ом при старте Run. Три handler-а обязательны;
     * on_rework — это возврат к ai/command-узлу, поэтому max_loop_count/keep_changes/
     * session_policy нужны всегда, независимо от того, распознан ли цикл статически.
     */
    private void validateExternalGate(
            NodeModel node,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        if (node.getAdapterType() == null || node.getAdapterType().isBlank()) {
            errors.add("external_gate node requires adapter.type: " + node.getId());
        }
        requireHandler(node, TransitionName.ON_SUCCESS, nodesById, errors);
        requireHandler(node, TransitionName.ON_TIMEOUT, nodesById, errors);
        HandlerConfig onRework = node.getHandler(TransitionName.ON_REWORK);
        if (onRework == null || onRework.getTransition() == null || onRework.getTransition().isBlank()) {
            errors.add("external_gate node requires on_rework: " + node.getId());
        } else {
            assertTarget(node.getId(), TransitionName.ON_REWORK, onRework.getTransition(), nodesById, errors);
            if (onRework.getMaxLoopCount() == null || onRework.getMaxLoopCount() < 1) {
                errors.add("on_rework.max_loop_count >= 1 is required for external_gate node: " + node.getId());
            }
            if (onRework.getKeepChanges() == null) {
                errors.add("keep_changes is required for on_rework handler on node: " + node.getId());
            }
            String sessionPolicy = onRework.getSessionPolicy();
            if (sessionPolicy == null || sessionPolicy.isBlank()) {
                errors.add("session_policy is required for on_rework handler on node: " + node.getId());
            } else if (!SESSION_POLICY_VALUES.contains(sessionPolicy)) {
                errors.add("session_policy must be new_session or resume_previous_session for handler on_rework on node: "
                        + node.getId());
            }
        }
        // Посторонние handler-ы не разрешены: маршрутов ровно три
        for (String handlerName : node.getHandlers().keySet()) {
            if (!TransitionName.ON_SUCCESS.equals(handlerName)
                    && !TransitionName.ON_REWORK.equals(handlerName)
                    && !TransitionName.ON_TIMEOUT.equals(handlerName)) {
                errors.add("Handler " + handlerName + " is not allowed for external_gate node: " + node.getId());
            }
        }
    }

    private void requireHandler(
            NodeModel node,
            String handlerName,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        String target = node.getHandlerTransition(handlerName);
        if (target == null || target.isBlank()) {
            errors.add("external_gate node requires " + handlerName + ": " + node.getId());
        } else {
            assertTarget(node.getId(), handlerName, target, nodesById, errors);
        }
    }

    private void validateTerminal(NodeModel node, List<String> errors) {
        if (!node.getHandlers().isEmpty()) {
            errors.add("Terminal node cannot have transitions: " + node.getId());
        }
        if (node.getSkillRefs() != null && !node.getSkillRefs().isEmpty()) {
            errors.add("skill_refs not allowed for terminal node: " + node.getId());
        }
        if (node.getSubagentRefs() != null && !node.getSubagentRefs().isEmpty()) {
            errors.add("subagent_refs not allowed for terminal node: " + node.getId());
        }
        if (node.getMcpRefs() != null && !node.getMcpRefs().isEmpty()) {
            errors.add("mcp_refs not allowed for terminal node: " + node.getId());
        }
    }

    private void validateExecutor(
            NodeModel node,
            String nodeKind,
            String startNodeId,
            Map<String, NodeModel> nodesById,
            Set<String> cyclicEdges,
            List<String> errors
    ) {
        String onSuccessTarget = node.getHandlerTransition(TransitionName.ON_SUCCESS);
        String onFailureTarget = node.getHandlerTransition(TransitionName.ON_FAILURE);
        if (onFailureTarget != null && !onFailureTarget.isBlank()) {
            errors.add("Executor node forbids on_failure: " + node.getId());
        }
        if (NodeKind.COMMAND.equals(nodeKind)) {
            if (onSuccessTarget == null || onSuccessTarget.isBlank()) {
                errors.add("Executor node requires on_success: " + node.getId());
            } else {
                assertTarget(node.getId(), TransitionName.ON_SUCCESS, onSuccessTarget, nodesById, errors);
            }
        } else {
            validateAiRouting(node, onSuccessTarget, nodesById, errors);
        }

        if (NodeKind.AI.equals(nodeKind)
                && node.getId() != null
                && node.getId().equals(startNodeId)
                && (node.getInstruction() == null || node.getInstruction().isBlank())) {
            errors.add("Start AI node requires instruction: " + node.getId());
        }
        if (NodeKind.AI.equals(nodeKind)) {
            validateAiRetryPolicy(node, errors);
        }

        // Validate all handlers: targets exist, max_loop_count required for cyclic edges,
        // session_policy valid for custom AI handlers.
        for (Map.Entry<String, HandlerConfig> entry : node.getHandlers().entrySet()) {
            String handlerName = entry.getKey();
            HandlerConfig handler = entry.getValue();
            if (handler == null) {
                errors.add("Handler config is required for " + handlerName + " on node: " + node.getId());
                continue;
            }
            if (handler.getTransition() == null || handler.getTransition().isBlank()) {
                errors.add("Handler transition is required for " + handlerName + " on node: " + node.getId());
                continue;
            }
            if (TransitionName.ON_FAILURE.equals(handlerName)) {
                continue;
            }
            assertTarget(node.getId(), handlerName, handler.getTransition(), nodesById, errors);
            String edgeKey = node.getId() + "::" + handlerName;
            boolean cyclicEdge = cyclicEdges.contains(edgeKey);
            if (cyclicEdge && handler.getMaxLoopCount() == null) {
                errors.add("max_loop_count is required for cyclic transition " + handlerName + " on node: " + node.getId());
            }
            if (!cyclicEdge && handler.getMaxLoopCount() != null) {
                errors.add("max_loop_count is allowed only for cyclic transition " + handlerName + " on node: " + node.getId());
            }
            if (!cyclicEdge && !TransitionName.ON_REWORK.equals(handlerName)) {
                if (handler.getKeepChanges() != null) {
                    errors.add("keep_changes is allowed only for cyclic transition " + handlerName + " on node: " + node.getId());
                }
                if (handler.getSessionPolicy() != null) {
                    errors.add("session_policy is allowed only for cyclic transition " + handlerName + " on node: " + node.getId());
                }
            }
            if (TransitionName.ON_REWORK.equals(handlerName)) {
                validateReworkHandler(node, nodeKind, handler, errors);
            }
            // session_policy validation for custom AI handlers
            if (NodeKind.AI.equals(nodeKind)
                    && !AI_SYSTEM_HANDLERS.contains(handlerName)) {
                String sp = handler.getSessionPolicy();
                if (sp != null && !SESSION_POLICY_VALUES.contains(sp)) {
                    errors.add("session_policy must be new_session or resume_previous_session for handler "
                            + handlerName + " on node: " + node.getId());
                }
            }
        }
    }

    private void validateAiRouting(
            NodeModel node,
            String onSuccessTarget,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        String routingType = normalize(node.getRoutingType());
        if (routingType == null || routingType.isBlank()) {
            errors.add("AI node requires routing_type: " + node.getId());
            return;
        }
        if (!Set.of(RoutingType.STATIC, RoutingType.DYNAMIC).contains(routingType)) {
            errors.add("AI node routing_type must be static|dynamic: " + node.getId());
            return;
        }
        if (RoutingType.STATIC.equals(routingType)) {
            if (onSuccessTarget == null || onSuccessTarget.isBlank()) {
                errors.add("AI static node requires on_success: " + node.getId());
            } else {
                assertTarget(node.getId(), TransitionName.ON_SUCCESS, onSuccessTarget, nodesById, errors);
            }
            boolean hasOnlyOnSuccessHandler = node.getHandlers().size() == 1
                    && node.getHandlers().containsKey(TransitionName.ON_SUCCESS);
            if (!hasOnlyOnSuccessHandler) {
                errors.add("AI static node must contain exactly one handler on_success: " + node.getId());
            }
            return;
        }
        boolean hasRouteHandler = node.getHandlers().entrySet().stream()
                .anyMatch((entry) -> entry.getValue() != null
                        && entry.getValue().getTransition() != null
                        && !TransitionName.ON_FAILURE.equals(entry.getKey()));
        if (!hasRouteHandler) {
            errors.add("AI dynamic node requires at least one route handler (on_success, on_rework or custom on_*): "
                    + node.getId());
        }
    }

    private void validateReworkHandler(NodeModel node, String nodeKind, HandlerConfig handler, List<String> errors) {
        if (!NodeKind.AI.equals(nodeKind) && !NodeKind.COMMAND.equals(nodeKind)
                && !NodeKind.HUMAN_INPUT.equals(nodeKind) && !NodeKind.HUMAN_APPROVAL.equals(nodeKind)) {
            errors.add("on_rework is allowed only for ai, command and human gate nodes: " + node.getId());
            return;
        }
        if (NodeKind.AI.equals(nodeKind) || NodeKind.COMMAND.equals(nodeKind)) {
            if (handler.getKeepChanges() == null) {
                errors.add("keep_changes is required for on_rework handler on node: " + node.getId());
            }
            String sessionPolicy = handler.getSessionPolicy();
            if (sessionPolicy == null || sessionPolicy.isBlank()) {
                errors.add("session_policy is required for on_rework handler on node: " + node.getId());
            } else if (!SESSION_POLICY_VALUES.contains(sessionPolicy)) {
                errors.add("session_policy must be new_session or resume_previous_session for handler on_rework on node: "
                        + node.getId());
            }
        }
    }

    private void validateAiRetryPolicy(NodeModel node, List<String> errors) {
        JsonNode retryPolicy = node.getRetryPolicy();
        if (retryPolicy == null || retryPolicy.isNull()) {
            return;
        }
        if (!retryPolicy.isObject()) {
            errors.add("retry_policy must be an object for AI node: " + node.getId());
            return;
        }
        JsonNode attemptsNode = retryPolicy.get("attempts");
        if (attemptsNode == null || !attemptsNode.canConvertToInt() || attemptsNode.asInt() < 1) {
            errors.add("retry_policy.attempts must be >= 1 for AI node: " + node.getId());
        }
        JsonNode onErrorsNode = retryPolicy.get("on_errors");
        if (onErrorsNode == null || !onErrorsNode.isArray() || onErrorsNode.isEmpty()) {
            errors.add("retry_policy.on_errors must be a non-empty array for AI node: " + node.getId());
            return;
        }
        for (int i = 0; i < onErrorsNode.size(); i++) {
            JsonNode errorNode = onErrorsNode.get(i);
            if (errorNode == null || !errorNode.isTextual() || errorNode.asText().isBlank()) {
                errors.add("retry_policy.on_errors[" + i + "] must be a non-empty string for AI node: "
                        + node.getId());
            }
        }
    }

    static List<String> normalizeInputRoles(String id, List<String> roles) {
        if (roles == null) return null;
        try {
            return roles.stream().map(role -> RoleAssignments.normalize(
                    Role.valueOf(RoleAssignments.normalizeName(role))).name()).toList();
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ValidationException("Node " + id + ": invalid allowed_roles value=" + roles);
        }
    }

    static String normalizeTeamRole(String id, String field, String role) {
        try {
            return TeamRole.valueOf(role.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ValidationException("Node " + id + ": invalid " + field + " value=" + role);
        }
    }

    static List<String> normalizeApprovalReviewers(String id, String assignee, List<String> reviewers) {
        if (reviewers == null) return null;
        String effectiveAssignee = assignee == null ? RoleAssignments.DEFAULT_APPROVAL_ASSIGNEE.name() : assignee;
        var normalized = new ArrayList<String>();
        for (String role : reviewers) normalized.add(normalizeTeamRole(id, "reviewers", role));
        if (normalized.isEmpty() || new HashSet<>(normalized).size() != normalized.size()
                || normalized.contains(effectiveAssignee)) {
            throw new ValidationException("Node " + id + ": invalid reviewers value=" + reviewers);
        }
        return normalized;
    }

    private void validateClarification(NodeModel node, String nodeKind, List<String> errors) {
        AiClarificationConfig clarification = node.getClarification();
        if (clarification == null) {
            return;
        }
        if (!NodeKind.AI.equals(nodeKind) || !NodeKind.AI.equals(normalize(node.getType()))) {
            errors.add("Node " + node.getId() + ": clarification is only allowed for AI nodes");
            return;
        }
        if (clarification.enabled() == null) {
            errors.add("Node " + node.getId() + ": clarification.enabled must be a boolean");
        }
        if (clarification.assignee() != null) {
            try {
                String role = normalizeTeamRole(node.getId(), "clarification.assignee", clarification.assignee());
                node.setClarification(new AiClarificationConfig(clarification.enabled(), role));
            } catch (ValidationException ex) {
                errors.add(ex.getMessage());
            }
        }
    }

    private void validateApprovalAssignments(NodeModel node, List<String> errors) {
        if (node.getAllowedRoles() != null) {
            errors.add("Node " + node.getId() + ": invalid allowed_roles value=" + node.getAllowedRoles());
        }
        if (node.getAssignee() != null) {
            try {
                node.setAssignee(normalizeTeamRole(node.getId(), "assignee", node.getAssignee()));
            } catch (ValidationException ex) {
                errors.add(ex.getMessage());
            }
        }
        try {
            node.setReviewers(normalizeApprovalReviewers(node.getId(), node.getAssignee(), node.getReviewers()));
        } catch (ValidationException ex) {
            errors.add(ex.getMessage());
        }
    }

    private void validateGate(
            NodeModel node,
            String nodeKind,
            Map<String, NodeModel> nodesById,
            Set<String> cyclicEdges,
            List<String> errors
    ) {
        validateCustomGateHandlerTargets(node, nodesById, errors);
        if (NodeKind.HUMAN_INPUT.equals(nodeKind)) {
            try {
                node.setAllowedRoles(normalizeInputRoles(node.getId(), node.getAllowedRoles()));
            } catch (ValidationException exception) {
                errors.add(exception.getMessage());
            }
            String onSubmitTarget = node.getHandlerTransition(TransitionName.ON_SUBMIT);
            String onReworkTarget = node.getHandlerTransition(TransitionName.ON_REWORK);
            if (onSubmitTarget == null || onSubmitTarget.isBlank()) {
                errors.add("human_input gate requires on_submit: " + node.getId());
            } else {
                assertTarget(node.getId(), TransitionName.ON_SUBMIT, onSubmitTarget, nodesById, errors);
            }
            if (onReworkTarget == null || onReworkTarget.isBlank()) {
                errors.add("human_input gate requires on_rework: " + node.getId());
            } else {
                assertTarget(node.getId(), TransitionName.ON_REWORK, onReworkTarget, nodesById, errors);
            }
            if (node.getInstruction() == null || node.getInstruction().isBlank()) {
                errors.add("human_input gate requires instruction: " + node.getId());
            }
            if (node.getExecutionContext() == null || node.getExecutionContext().isEmpty()) {
                errors.add("human_input gate requires execution_context artifact_ref entries: " + node.getId());
            }
            validateHumanInputProducedArtifacts(node, nodesById, errors);
            return;
        }
        if (NodeKind.HUMAN_APPROVAL.equals(nodeKind)) {
            validateApprovalAssignments(node, errors);
            String onApproveTarget = node.getHandlerTransition(TransitionName.ON_APPROVE);
            String onReworkTarget = node.getHandlerTransition(TransitionName.ON_REWORK);
            if (onApproveTarget == null || onApproveTarget.isBlank()) {
                errors.add("human_approval gate requires on_approve: " + node.getId());
            } else {
                assertTarget(node.getId(), TransitionName.ON_APPROVE, onApproveTarget, nodesById, errors);
            }
            if (onReworkTarget == null || onReworkTarget.isBlank()) {
                errors.add("human_approval gate requires on_rework: " + node.getId());
            } else {
                assertTarget(node.getId(), TransitionName.ON_REWORK, onReworkTarget, nodesById, errors);
            }
        }
    }

    /**
     * Схемы гейтов толерантны к кастомным on_*-хендлерам (additionalProperties), они
     * могут существовать в сохранённых флоу, поэтому сами хендлеры не запрещаем — но
     * computeReachable считает их рёбрами графа, значит цель каждого такого перехода
     * обязана существовать (как validateExecutor делает для хендлеров ai/command).
     */
    private void validateCustomGateHandlerTargets(
            NodeModel node,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        for (Map.Entry<String, HandlerConfig> entry : node.getHandlers().entrySet()) {
            String handlerName = entry.getKey();
            if (GATE_SYSTEM_HANDLERS.contains(handlerName)) {
                continue;
            }
            // Только on_*-хендлеры — маршруты. Схемы гейтов толерантны к прочим
            // объектным ключам (additionalProperties:true) — это расширительные
            // поля (метаданные, будущие поля сервера), а не переходы: валидировать
            // их цель нельзя, иначе такой флоу станет невозможно сохранить.
            if (!handlerName.startsWith("on_")) {
                continue;
            }
            HandlerConfig handler = entry.getValue();
            String transition = handler == null ? null : handler.getTransition();
            assertTarget(node.getId(), handlerName, transition, nodesById, errors);
        }
    }

    /**
     * Проверки, обязательные только при публикации (в отличие от validate, который гоняется
     * на каждом сохранении черновика — иначе уже существующий флоу с битым on_rework стало бы
     * невозможно даже сохранить, включая правку, которая его чинит).
     */
    public List<String> validateForPublish(FlowModel flow) {
        List<String> errors = new ArrayList<>();
        if (flow == null || flow.getNodes() == null) {
            return errors;
        }
        Map<String, NodeModel> nodesById = new HashMap<>();
        for (NodeModel node : flow.getNodes()) {
            if (node != null && node.getId() != null && !node.getId().isBlank()) {
                nodesById.putIfAbsent(node.getId(), node);
            }
        }
        // Ограничение общее для ЛЮБОГО on_rework, а не только гейтового: RevisitOrchestrationService
        // (и revisit(), и revisitGateRework()) принимает только ai/command-цель. У ai-ноды
        // on_rework — это route из step-summary, и он падает на живом прогоне ровно так же.
        for (NodeModel node : nodesById.values()) {
            String nodeKind = normalizeNodeKind(node);
            String onReworkTarget = node.getHandlerTransition(TransitionName.ON_REWORK);
            if (onReworkTarget == null || onReworkTarget.isBlank()) {
                continue;
            }
            assertReworkTargetKind(node.getId(), nodeKind, onReworkTarget, nodesById, errors);
        }
        return errors;
    }

    /**
     * Rework на гейте — это возврат к уже выполненной ai/command-ноде (см. gate_decision/spec.md, REQ-003),
     * а не ветка «нет» на бинарном гейте. Рантайм (RevisitOrchestrationService.revisitGateRework) отвергает
     * любую другую цель, поэтому такой флоу обязан отбраковываться на публикации, а не на живом прогоне.
     */
    private void assertReworkTargetKind(
            String nodeId,
            String nodeKind,
            String target,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        NodeModel targetNode = nodesById.get(target);
        if (targetNode == null) {
            return; // отсутствие цели уже сообщил assertTarget в validate()
        }
        String targetKind = normalizeNodeKind(targetNode);
        if (NodeKind.AI.equals(targetKind) || NodeKind.COMMAND.equals(targetKind)) {
            return;
        }
        String subject = (NodeKind.HUMAN_INPUT.equals(nodeKind) || NodeKind.HUMAN_APPROVAL.equals(nodeKind))
                ? nodeKind + " gate on_rework"
                : nodeKind + " node on_rework";
        errors.add(subject + " must target an ai or command node, got " + targetKind
                + ": " + nodeId + " -> " + target
                + ". Rework returns the run to an already executed node; to route a decision forward"
                + " use on_approve/on_submit/on_success.");
    }

    private void assertTarget(
            String nodeId,
            String route,
            String target,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        if (target == null || target.isBlank()) {
            errors.add("Invalid transition target for " + route + " on node: " + nodeId);
            return;
        }
        if (!nodesById.containsKey(target)) {
            errors.add("Transition target not found for " + route + " on node: " + nodeId + " -> " + target);
        }
    }

    // Cyclic edge detection via DFS. Returns set of "nodeId::handlerName" for back edges.
    private Set<String> computeCyclicEdges(String startNodeId, Map<String, NodeModel> nodesById) {
        Set<String> cyclicEdges = new HashSet<>();
        if (startNodeId == null || !nodesById.containsKey(startNodeId)) {
            return cyclicEdges;
        }
        Set<String> visited = new HashSet<>();
        Set<String> stack = new LinkedHashSet<>();
        dfsForCycles(startNodeId, nodesById, visited, stack, cyclicEdges);
        return cyclicEdges;
    }

    private void dfsForCycles(
            String nodeId,
            Map<String, NodeModel> nodesById,
            Set<String> visited,
            Set<String> stack,
            Set<String> cyclicEdges
    ) {
        if (!nodesById.containsKey(nodeId)) {
            return;
        }
        visited.add(nodeId);
        stack.add(nodeId);

        NodeModel node = nodesById.get(nodeId);
        for (Map.Entry<String, HandlerConfig> entry : node.getHandlers().entrySet()) {
            HandlerConfig handler = entry.getValue();
            if (handler == null || handler.getTransition() == null) {
                continue;
            }
            String target = handler.getTransition();
            if (stack.contains(target)) {
                cyclicEdges.add(nodeId + "::" + entry.getKey());
            } else if (!visited.contains(target)) {
                dfsForCycles(target, nodesById, visited, stack, cyclicEdges);
            }
        }
        stack.remove(nodeId);
    }

    private Set<String> computeReachable(String startNodeId, Map<String, NodeModel> nodesById) {
        Set<String> visited = new HashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        queue.add(startNodeId);
        visited.add(startNodeId);
        while (!queue.isEmpty()) {
            String currentId = queue.poll();
            NodeModel node = nodesById.get(currentId);
            if (node == null) {
                continue;
            }
            for (String next : collectTargets(node)) {
                if (next != null && nodesById.containsKey(next) && visited.add(next)) {
                    queue.add(next);
                }
            }
        }
        return visited;
    }

    private List<String> collectTargets(NodeModel node) {
        List<String> targets = new ArrayList<>();
        for (HandlerConfig handler : node.getHandlers().values()) {
            if (handler != null && handler.getTransition() != null) {
                targets.add(handler.getTransition());
            }
        }
        return targets;
    }

    private void validateExecutionContext(
            NodeModel node,
            String nodeKind,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        if (NodeKind.COMMAND.equals(nodeKind)) {
            return;
        }
        if (NodeKind.HUMAN_INPUT.equals(nodeKind)) {
            if (node.getExecutionContext() == null || node.getExecutionContext().isEmpty()) {
                errors.add("execution_context is required for human_input: " + node.getId());
                return;
            }
            for (var entry : node.getExecutionContext()) {
                if (entry == null) {
                    errors.add("execution_context entry is required: " + node.getId());
                    continue;
                }
                String type = normalize(entry.getType());
                if (!"artifact_ref".equals(type)) {
                    errors.add("human_input supports only artifact_ref execution_context: " + node.getId());
                }
                String transferMode = normalizeTransferMode(entry.getTransferMode());
                if (transferMode != null && !"by_ref".equals(transferMode)) {
                    errors.add("human_input execution_context supports only transfer_mode=by_ref: " + node.getId());
                }
                String scope = normalize(entry.getScope());
                if (!"run".equals(scope)) {
                    errors.add("human_input execution_context supports only scope=run: " + node.getId());
                }
                if (entry.getModifiable() == null) {
                    errors.add("human_input execution_context modifiable flag is missing: " + node.getId());
                }
                if (entry.getNodeId() == null || entry.getNodeId().isBlank()) {
                    errors.add("human_input run-scoped artifact_ref requires node_id: " + node.getId());
                    continue;
                }
                NodeModel sourceNode = nodesById.get(entry.getNodeId());
                if (sourceNode == null) {
                    errors.add("human_input execution_context source node not found: " + node.getId() + " -> " + entry.getNodeId());
                    continue;
                }
                String sourceKind = normalizeNodeKind(sourceNode);
                if (!Set.of(NodeKind.AI, NodeKind.COMMAND).contains(sourceKind)) {
                    errors.add("human_input execution_context source node must be ai/command: "
                            + node.getId() + " -> " + entry.getNodeId());
                }
                if (!isProducedArtifactDeclared(sourceNode, entry.getPath(), "run")) {
                    errors.add("human_input execution_context must reference produced_artifacts: "
                            + node.getId() + " -> " + entry.getNodeId() + ":" + entry.getPath());
                }
            }
            return;
        }
        if (node.getExecutionContext() == null) {
            errors.add("execution_context is required: " + node.getId());
            return;
        }
        for (int i = 0; i < node.getExecutionContext().size(); i++) {
            var entry = node.getExecutionContext().get(i);
            if (entry == null) {
                errors.add("execution_context entry is required: " + node.getId());
                continue;
            }
            String type = normalize(entry.getType());
            if (type == null) {
                errors.add("execution_context type is required: " + node.getId());
                continue;
            }
            if (!Set.of("directory_ref", "file_ref", "artifact_ref").contains(type)) {
                errors.add("Unsupported execution_context type: " + node.getId());
                continue;
            }
            if (entry.getRequired() == null) {
                errors.add("execution_context required flag is missing: " + node.getId());
            }
            if (entry.getPath() == null || entry.getPath().isBlank()) {
                errors.add("execution_context path is required: " + node.getId());
            } else {
                if (isGlobInFileName(entry.getPath())) {
                    errors.add("execution_context glob in file name is forbidden: " + node.getId() + " -> " + entry.getPath());
                }
                String scope = normalize(entry.getScope());
                if (scope == null) {
                    errors.add("execution_context scope is required: " + node.getId());
                } else if (!Set.of("project", "run").contains(scope)) {
                    errors.add("Unsupported execution_context scope: " + node.getId());
                }
                if ("artifact_ref".equals(type)) {
                    String transferMode = normalizeTransferMode(entry.getTransferMode());
                    if (transferMode != null && !Set.of("by_ref", "by_value").contains(transferMode)) {
                        errors.add("Unsupported execution_context transfer_mode: " + node.getId());
                    }
                    if ("by_value".equals(transferMode) && !NodeKind.AI.equals(nodeKind)) {
                        errors.add("execution_context transfer_mode=by_value is supported only for ai nodes: " + node.getId());
                    }
                }
            }
        }
    }

    private void validateDeclaredOutputs(NodeModel node, String nodeKind, List<String> errors) {
        if (node.getProducedArtifacts() != null) {
            for (var entry : node.getProducedArtifacts()) {
                if (entry == null) {
                    errors.add("produced_artifacts entry is required: " + node.getId());
                    continue;
                }
                if (entry.getRequired() == null) {
                    errors.add("produced_artifacts required flag is missing: " + node.getId());
                }
                if (entry.getPath() == null || entry.getPath().isBlank()) {
                    errors.add("produced_artifacts path is required: " + node.getId());
                } else if (isGlobInFileName(entry.getPath())) {
                    errors.add("produced_artifacts glob in file name is forbidden: " + node.getId() + " -> " + entry.getPath());
                }
                String scope = normalize(entry.getScope());
                if (scope == null) {
                    errors.add("produced_artifacts scope is required: " + node.getId());
                } else if (!Set.of("project", "run").contains(scope)) {
                    errors.add("Unsupported produced_artifacts scope: " + node.getId());
                } else if ("run".equals(scope) && targetsStepSummary(normalizePath(entry.getPath()))) {
                    errors.add("produced_artifacts path conflicts with reserved run file " + StepSummaryFile.NAME
                            + ": " + node.getId() + " -> " + entry.getPath());
                }
                if (Set.of(NodeKind.AI, NodeKind.COMMAND).contains(nodeKind) && Boolean.TRUE.equals(entry.getModifiable())) {
                    errors.add("produced_artifacts modifiable=true is not supported for ai/command nodes: " + node.getId());
                }
            }
        }
        if (node.getExpectedMutations() != null) {
            for (var entry : node.getExpectedMutations()) {
                if (entry == null) {
                    errors.add("expected_mutations entry is required: " + node.getId());
                    continue;
                }
                if (entry.getRequired() == null) {
                    errors.add("expected_mutations required flag is missing: " + node.getId());
                }
                if (entry.getPath() == null || entry.getPath().isBlank()) {
                    errors.add("expected_mutations path is required: " + node.getId());
                }
                String scope = normalize(entry.getScope());
                if (scope == null) {
                    errors.add("expected_mutations scope is required: " + node.getId());
                } else if (!Set.of("project", "run").contains(scope)) {
                    errors.add("Unsupported expected_mutations scope: " + node.getId());
                } else if (!"project".equals(scope)) {
                    errors.add("expected_mutations only supports project scope: " + node.getId());
                }
                boolean glob = isGlobPattern(entry.getPath());
                if (!glob && entry.getNodeId() != null && !entry.getNodeId().isBlank()) {
                    errors.add("expected_mutations node_id is only allowed for glob paths: " + node.getId());
                }
            }
        }
    }

    private boolean targetsStepSummary(String path) {
        if (StepSummaryFile.isReservedPath(path)) {
            return true;
        }
        try {
            return isGlobPattern(path) && LogicalPathUtil.matchesGlob(path, StepSummaryFile.NAME);
        } catch (PatternSyntaxException ex) {
            return false;
        }
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        return value.trim().toLowerCase().replace(' ', '_').replace('-', '_');
    }

    private boolean isProducedArtifactDeclared(NodeModel sourceNode, String path, String scope) {
        String normalizedPath = normalizePath(path);
        if (sourceNode == null || sourceNode.getProducedArtifacts() == null || normalizedPath == null) {
            return false;
        }
        String normalizedScope = normalize(scope);
        for (var artifact : sourceNode.getProducedArtifacts()) {
            String artifactPath = artifact == null ? null : normalizePath(artifact.getPath());
            if (artifactPath == null) {
                continue;
            }
            String artifactScope = normalize(artifact.getScope());
            if (normalizedPath.equals(artifactPath)
                    && normalizedScope != null
                    && normalizedScope.equals(artifactScope)) {
                return true;
            }
        }
        return false;
    }

    private String normalizeTransferMode(String value) {
        String normalized = normalize(value);
        if (normalized == null) {
            return null;
        }
        return normalized;
    }

    private void validateHumanInputPredecessorContracts(Map<String, NodeModel> nodesById, List<String> errors) {
        for (NodeModel node : nodesById.values()) {
            String nodeKind = normalizeNodeKind(node);
            if (!NodeKind.HUMAN_INPUT.equals(nodeKind)) {
                continue;
            }
            List<NodeModel> predecessors = findImmediatePredecessors(node, nodesById);
            if (predecessors.isEmpty()) {
                validateHumanInputWithoutPredecessors(node, errors);
                continue;
            }
            Set<String> predecessorIds = predecessors.stream()
                    .map(NodeModel::getId)
                    .collect(java.util.stream.Collectors.toSet());
            boolean hasModifiable = node.getExecutionContext() != null
                    && node.getExecutionContext().stream()
                    .filter((entry) -> entry != null)
                    .filter((entry) -> "artifact_ref".equals(normalize(entry.getType())))
                    .filter((entry) -> "run".equals(normalize(entry.getScope())))
                    .filter((entry) -> Boolean.TRUE.equals(entry.getModifiable()))
                    .anyMatch((entry) -> {
                        String sourceNodeId = entry.getNodeId();
                        if (sourceNodeId == null || !predecessorIds.contains(sourceNodeId)) {
                            return false;
                        }
                        NodeModel sourceNode = nodesById.get(sourceNodeId);
                        return isProducedArtifactDeclared(sourceNode, entry.getPath(), entry.getScope());
                    });
            if (!hasModifiable) {
                String predecessorIdsText = predecessors.stream().map(NodeModel::getId).sorted().reduce((a, b) -> a + ", " + b).orElse("unknown");
                errors.add("human_input requires at least one execution_context artifact_ref with modifiable=true from predecessor nodes: "
                        + node.getId() + " <- [" + predecessorIdsText + "]");
            }
        }
    }

    /**
     * human_input без предшественников (например, стартовая нода) нельзя завершить
     * в рантайме ни в какой конфигурации артефактов: submit гейта требует хотя бы
     * один modifiable-артефакт (GateSubmissionValidator), а HumanInputArtifactResolver
     * без предшественников всегда даёт пустой набор. Значит, такая нода — ошибка
     * валидации независимо от execution_context/produced_artifacts.
     */
    private void validateHumanInputWithoutPredecessors(NodeModel node, List<String> errors) {
        errors.add("human_input without predecessor nodes cannot be submitted at runtime: " + node.getId());
    }

    private void validateHumanInputProducedArtifacts(
            NodeModel node,
            Map<String, NodeModel> nodesById,
            List<String> errors
    ) {
        List<NodeModel> predecessors = findImmediatePredecessors(node, nodesById);
        HumanInputArtifactExpectation expectation = buildHumanInputArtifactExpectation(node, predecessors, nodesById);

        for (Map.Entry<String, Set<String>> collision : expectation.collisions().entrySet()) {
            String sources = collision.getValue().stream().sorted().reduce((a, b) -> a + ", " + b).orElse("unknown");
            errors.add("human_input produced_artifacts collision in execution_context modifiable artifacts: "
                    + node.getId() + " -> " + collision.getKey() + " <- [" + sources + "]");
        }

        Map<String, Integer> declaredArtifactCounts = declaredArtifactCounts(node);
        Set<String> declaredArtifacts = declaredArtifactCounts.keySet();
        for (String expected : expectation.expectedKeys()) {
            if (!declaredArtifacts.contains(expected)) {
                errors.add("human_input produced_artifacts missing required artifact from execution_context modifiable set: "
                        + node.getId() + " -> " + expected);
            }
        }
        for (Map.Entry<String, Integer> declaredEntry : declaredArtifactCounts.entrySet()) {
            String declared = declaredEntry.getKey();
            int count = declaredEntry.getValue();
            if (!expectation.expectedKeys().contains(declared)) {
                errors.add("human_input produced_artifacts extra artifact not found in execution_context modifiable set: "
                        + node.getId() + " -> " + declared);
                continue;
            }
            if (count > 1) {
                errors.add("human_input produced_artifacts extra artifact not found in execution_context modifiable set: "
                        + node.getId() + " -> " + declared + " (duplicate x" + count + ")");
            }
        }
    }

    String normalizeNodeKind(NodeModel node) {
        if (node == null) {
            return null;
        }
        String nodeKind = normalize(node.getNodeKind());
        if (nodeKind != null) {
            return nodeKind;
        }
        return normalize(node.getType());
    }

    private List<NodeModel> findImmediatePredecessors(NodeModel target, Map<String, NodeModel> nodesById) {
        if (target == null || target.getId() == null || target.getId().isBlank()) {
            return List.of();
        }
        return nodesById.values().stream()
                .sorted(Comparator.comparing(NodeModel::getId, Comparator.nullsLast(String::compareTo)))
                .filter((candidate) -> collectTargets(candidate).contains(target.getId()))
                .toList();
    }

    private HumanInputArtifactExpectation buildHumanInputArtifactExpectation(
            NodeModel humanInputNode,
            List<NodeModel> predecessors,
            Map<String, NodeModel> nodesById
    ) {
        Map<String, Set<String>> sourcesByArtifact = new HashMap<>();
        Set<String> expectedKeys = new LinkedHashSet<>();
        Set<String> predecessorIds = predecessors.stream()
                .map(NodeModel::getId)
                .collect(java.util.stream.Collectors.toSet());
        if (humanInputNode != null && humanInputNode.getExecutionContext() != null) {
            for (var entry : humanInputNode.getExecutionContext()) {
                if (entry == null) {
                    continue;
                }
                if (!"artifact_ref".equals(normalize(entry.getType()))) {
                    continue;
                }
                if (!"run".equals(normalize(entry.getScope()))) {
                    continue;
                }
                if (!Boolean.TRUE.equals(entry.getModifiable())) {
                    continue;
                }
                String sourceNodeId = entry.getNodeId();
                if (sourceNodeId == null || sourceNodeId.isBlank() || !predecessorIds.contains(sourceNodeId)) {
                    continue;
                }
                NodeModel sourceNode = nodesById.get(sourceNodeId);
                if (!isProducedArtifactDeclared(sourceNode, entry.getPath(), entry.getScope())) {
                    continue;
                }
                String path = normalizePath(entry.getPath());
                String scope = normalize(entry.getScope());
                if (path == null || scope == null) {
                    continue;
                }
                String key = scope + "::" + path;
                expectedKeys.add(key);
                sourcesByArtifact.computeIfAbsent(key, (ignored) -> new LinkedHashSet<>()).add(sourceNodeId);
            }
        }

        Map<String, Set<String>> collisions = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : sourcesByArtifact.entrySet()) {
            if (entry.getValue().size() > 1) {
                collisions.put(entry.getKey(), entry.getValue());
            }
        }

        Set<String> sortedExpected = expectedKeys.stream()
                .sorted()
                .collect(LinkedHashSet::new, LinkedHashSet::add, LinkedHashSet::addAll);
        Map<String, Set<String>> sortedCollisions = new java.util.LinkedHashMap<>();
        collisions.keySet().stream().sorted().forEach((key) -> sortedCollisions.put(key, collisions.get(key)));

        return new HumanInputArtifactExpectation(sortedExpected, sortedCollisions);
    }

    private Map<String, Integer> declaredArtifactCounts(NodeModel node) {
        Map<String, Integer> declaredArtifacts = new java.util.LinkedHashMap<>();
        if (node.getProducedArtifacts() == null) {
            return declaredArtifacts;
        }
        for (var artifact : node.getProducedArtifacts()) {
            String path = artifact == null ? null : normalizePath(artifact.getPath());
            if (path == null) {
                continue;
            }
            String scope = normalize(artifact.getScope());
            if (scope == null) {
                continue;
            }
            String key = scope + "::" + path;
            declaredArtifacts.merge(key, 1, Integer::sum);
        }
        return declaredArtifacts;
    }

    private String normalizePath(String path) {
        if (path == null) {
            return null;
        }
        String trimmed = path.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed;
    }

    private boolean isGlobInFileName(String path) {
        String normalized = normalizePath(path);
        if (normalized == null) {
            return false;
        }
        int slash = normalized.lastIndexOf('/');
        String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (fileName.isEmpty()) {
            return false;
        }
        for (int i = 0; i < fileName.length(); i++) {
            char ch = fileName.charAt(i);
            if (ch == '*' || ch == '?' || ch == '[' || ch == ']') {
                return true;
            }
        }
        return false;
    }

    private boolean isGlobPattern(String path) {
        String normalized = normalizePath(path);
        return normalized != null && normalized.contains("*");
    }

    private record HumanInputArtifactExpectation(
            Set<String> expectedKeys,
            Map<String, Set<String>> collisions
    ) {
    }
}
