package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Тексты запросов ретрай-продолжения: что агенту доработать в той же сессии. */
final class AiRetryContinuationPrompts {

    static final String SESSION_LOOKUP = "retry_continuation";

    private AiRetryContinuationPrompts() {
    }

    static String unsatisfiedRequirements(String nodeId, List<Map<String, Object>> unsatisfied) {
        List<Map<String, Object>> outputs = entriesOfKind(unsatisfied, "produced");
        List<Map<String, Object>> mutations = entriesOfKind(unsatisfied, "mutation");
        StringBuilder problem = new StringBuilder();
        if (!outputs.isEmpty()) {
            problem.append("the required outputs listed below are missing from the workspace");
        }
        if (!outputs.isEmpty() && !mutations.isEmpty()) {
            problem.append(" and ");
        }
        if (!mutations.isEmpty()) {
            problem.append("the declared changes listed below were not detected in the workspace");
        }
        StringBuilder text = header(nodeId, problem.append('.').toString());
        text.append("Continue the task you have just finished in this session and complete only the items listed below.\n\n");
        if (!outputs.isEmpty()) {
            text.append("Missing required outputs:\n");
            appendItems(text, outputs);
            if (!mutations.isEmpty()) {
                text.append('\n');
            }
        }
        if (!mutations.isEmpty()) {
            text.append("Declared changes not detected (expected_mutation):\n");
            appendItems(text, mutations);
        }
        return text.append('\n').append(rules("write real content, not placeholders")).toString();
    }

    /** Записи без {@code kind} считаются недостающими produced-выходами. */
    private static List<Map<String, Object>> entriesOfKind(List<Map<String, Object>> unsatisfied, String kind) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : unsatisfied) {
            if (item == null) {
                continue;
            }
            if (kind.equals(item.get("kind")) || (item.get("kind") == null && "produced".equals(kind))) {
                result.add(item);
            }
        }
        return result;
    }

    private static void appendItems(StringBuilder text, List<Map<String, Object>> items) {
        int index = 1;
        for (Map<String, Object> item : items) {
            text.append(index++).append(". ").append(item.get("path"));
            Object scope = item.get("scope");
            if (scope != null) {
                text.append(" (scope: ").append(scope).append(')');
            }
            text.append('\n');
            Object expected = item.get("expected");
            if (expected != null) {
                text.append("   expected at: ").append(expected).append('\n');
            }
            Object message = item.get("message");
            if (message != null) {
                text.append("   check: ").append(message).append('\n');
            }
        }
    }

    static String invalidSummary(String nodeId, String summaryPath, String validationError) {
        return header(nodeId, "the step summary does not pass validation.")
                .append("Validation error: ").append(validationError).append('\n')
                .append("File to rewrite: ").append(summaryPath).append('\n')
                .append("Rewrite the step summary for this step: same step id and attempt, all fields required by the ")
                .append("summary schema of the node instruction. Do not redo the task and do not repeat finished work.\n\n")
                .append(rules("keep the summary consistent with the work you have already done"))
                .toString();
    }

    static String missingRoute(String nodeId, String summaryPath, List<String> availableRoutes) {
        return header(nodeId, "the step summary has no route, but this node routes dynamically.")
                .append("Rewrite the step summary with a \"route\" field set to one of the routes declared for the node.\n")
                .append("File to rewrite: ").append(summaryPath).append('\n')
                .append(routes(availableRoutes))
                .append("Do not redo the task and do not repeat finished work.\n\n")
                .append(rules("keep the rest of the summary as is"))
                .toString();
    }

    static String unknownRoute(String nodeId, String requestedRoute, String summaryPath, List<String> availableRoutes) {
        return header(nodeId, "the route \"" + requestedRoute + "\" of the step summary is not declared for this node.")
                .append("Rewrite the step summary with a \"route\" field set to one of the routes declared for the node.\n")
                .append("File to rewrite: ").append(summaryPath).append('\n')
                .append(routes(availableRoutes))
                .append("Do not redo the task and do not repeat finished work.\n\n")
                .append(rules("keep the rest of the summary as is"))
                .toString();
    }

    static String interruptedTurn(String nodeId, String reason) {
        return header(nodeId, "the previous turn was interrupted (" + reason + ").")
                .append("Continue in this session: check what is already done in the workspace, finish only the remaining ")
                .append("work, then make sure the required outputs and the step summary are written.\n\n")
                .append(rules("do not repeat completed work"))
                .toString();
    }

    private static StringBuilder header(String nodeId, String problem) {
        return new StringBuilder("HGSDLC check failed for step \"").append(nodeId).append("\": ").append(problem).append('\n');
    }

    private static String routes(List<String> availableRoutes) {
        String joined = availableRoutes == null || availableRoutes.isEmpty() ? "(none)" : String.join(", ", availableRoutes);
        return "Available routes: " + joined + "\n";
    }

    private static String rules(String specific) {
        return "Rules:\n"
                + "- Keep every file you have already created; " + specific + ".\n"
                + "- If something genuinely cannot be done, say so explicitly and explain why.\n"
                + "- When done, reply with a short status listing what you changed.";
    }
}
