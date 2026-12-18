package ru.hgd.sdlc.application.catalog.workflow;

import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;

import java.util.*;

/** Groups must be a contiguous chain of primary transitions, never a runtime construct. */
final class FlowGroupValidator {
    private static final Set<String> PRIMARY = Set.of("on_success", "on_submit", "on_approve", "on_proceed");

    private FlowGroupValidator() {}

    static List<String> validate(FlowModel flow) {
        List<String> errors = new ArrayList<>();
        Map<String, Set<String>> members = new LinkedHashMap<>();
        if (flow.getGroups() != null) {
            for (var group : flow.getGroups()) {
                if (group == null || group.id() == null || group.id().isBlank()) {
                    errors.add("Group id is required");
                    continue;
                }
                if (members.putIfAbsent(group.id(), new LinkedHashSet<>()) != null) {
                    errors.add("Duplicate group id: " + group.id());
                }
                if (group.title() == null || group.title().isBlank()) {
                    errors.add("Group '" + group.id() + "': title is required");
                }
            }
        }
        Map<String, Set<String>> next = new LinkedHashMap<>();
        Map<String, Set<String>> previous = new LinkedHashMap<>();
        List<Map.Entry<String, String>> boundedEdges = new ArrayList<>();
        for (NodeModel node : flow.getNodes()) {
            if (node.getGroupId() != null) {
                Set<String> group = members.get(node.getGroupId());
                if (group == null) errors.add("Unknown group '" + node.getGroupId() + "' for node: " + node.getId());
                else group.add(node.getId());
            }
            next.computeIfAbsent(node.getId(), ignored -> new LinkedHashSet<>());
            node.getHandlers().forEach((name, handler) -> {
                if (!PRIMARY.contains(name) || handler == null || handler.getTransition() == null) return;
                next.get(node.getId()).add(handler.getTransition());
                previous.computeIfAbsent(handler.getTransition(), ignored -> new LinkedHashSet<>()).add(node.getId());
                if (handler.getMaxLoopCount() != null && handler.getMaxLoopCount() > 0) {
                    boundedEdges.add(Map.entry(node.getId(), handler.getTransition()));
                }
            });
        }
        // A bound alone must not hide a forward branch; only actual bounded back edges are feedback.
        for (var edge : boundedEdges) {
            Set<String> visited = new HashSet<>();
            Deque<String> queue = new ArrayDeque<>(List.of(edge.getValue()));
            while (!queue.isEmpty()) {
                String node = queue.removeFirst();
                if (node.equals(edge.getKey())) {
                    next.get(edge.getKey()).remove(edge.getValue());
                    previous.get(edge.getValue()).remove(edge.getKey());
                    break;
                }
                if (visited.add(node)) queue.addAll(next.getOrDefault(node, Set.of()));
            }
        }
        members.forEach((id, group) -> {
            if (group.isEmpty()) return;
            String prefix = "Group '" + id + "' (nodes " + String.join(", ", group) + "): ";
            List<String> first = group.stream().filter(node -> Collections.disjoint(previous.getOrDefault(node, Set.of()), group)).toList();
            List<String> last = group.stream().filter(node -> Collections.disjoint(next.getOrDefault(node, Set.of()), group)).toList();
            if (first.size() != 1 || last.size() != 1) {
                errors.add(prefix + "members must form one continuous linear sequence of primary transitions");
                return;
            }
            Set<String> visited = new HashSet<>();
            String current = first.getFirst();
            while (current != null && visited.add(current)) {
                Set<String> incoming = previous.getOrDefault(current, Set.of());
                Set<String> outgoing = next.getOrDefault(current, Set.of());
                if ((!current.equals(first.getFirst()) && (incoming.size() != 1 || !group.containsAll(incoming)))
                        || (!current.equals(last.getFirst()) && (outgoing.size() != 1 || !group.containsAll(outgoing)))) {
                    errors.add(prefix + "branch or boundary in the middle of the group at node: " + current);
                    return;
                }
                current = outgoing.stream().filter(group::contains).findFirst().orElse(null);
            }
            if (!visited.equals(group)) {
                errors.add(prefix + "members must form one continuous linear sequence");
            }
            if (group.contains(flow.getStartNodeId()) && !first.getFirst().equals(flow.getStartNodeId())) {
                errors.add(prefix + "start_node_id must be the first member");
            }
            for (NodeModel node : flow.getNodes()) {
                if (group.contains(node.getId()) && "terminal".equals(node.getType()) && !last.getFirst().equals(node.getId())) {
                    errors.add(prefix + "terminal node must be the last member: " + node.getId());
                }
            }
            Set<String> outside = new HashSet<>();
            Deque<String> queue = new ArrayDeque<>(next.getOrDefault(last.getFirst(), Set.of()));
            while (!queue.isEmpty()) {
                String node = queue.removeFirst();
                if (group.contains(node)) {
                    errors.add(prefix + "primary route leaves and re-enters the group at node: " + node);
                    break;
                }
                if (outside.add(node)) queue.addAll(next.getOrDefault(node, Set.of()));
            }
        });
        return errors;
    }
}
