package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class AiInstructionEnvVarScanner {
    private static final Pattern DOT = Pattern.compile("\\benv\\.([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern BRACKET = Pattern.compile("\\benv\\[(?:\"([^\"]+)\"|'([^']+)')\\]");

    public Set<String> collectRequiredEnvVars(FlowModel flow) {
        if (flow == null || flow.getNodes() == null || flow.getNodes().isEmpty()) {
            return Collections.emptySet();
        }
        TreeSet<String> required = new TreeSet<>();
        for (NodeModel node : flow.getNodes()) {
            String kind = normalizeNodeKind(node);
            if (!NodeKind.AI.equals(kind) && !NodeKind.COMMAND.equals(kind)) {
                continue;
            }
            String instruction = TextUtil.trimToNull(node.getInstruction());
            if (instruction == null) {
                continue;
            }
            required.addAll(extract(instruction));
        }
        return required;
    }

    private Set<String> extract(String instruction) {
        TreeSet<String> required = new TreeSet<>();
        Matcher dot = DOT.matcher(instruction);
        while (dot.find()) {
            if (isAssignLeftSide(instruction, dot.start()) || hasDefaultValue(instruction, dot.end())) {
                continue;
            }
            required.add(dot.group(1));
        }
        Matcher bracket = BRACKET.matcher(instruction);
        while (bracket.find()) {
            if (isAssignLeftSide(instruction, bracket.start()) || hasDefaultValue(instruction, bracket.end())) {
                continue;
            }
            required.add(Objects.requireNonNullElse(bracket.group(1), bracket.group(2)));
        }
        return required;
    }

    private boolean isAssignLeftSide(String instruction, int matchStart) {
        int assignStart = instruction.lastIndexOf("<#assign", matchStart);
        if (assignStart < 0) {
            return false;
        }
        int assignEnd = instruction.indexOf('>', assignStart);
        if (assignEnd < 0 || matchStart > assignEnd) {
            return false;
        }
        int eq = instruction.indexOf('=', assignStart);
        if (eq < 0 || eq > assignEnd) {
            return false;
        }
        return matchStart < eq;
    }

    private boolean hasDefaultValue(String instruction, int matchEnd) {
        int next = matchEnd;
        while (next < instruction.length() && Character.isWhitespace(instruction.charAt(next))) {
            next++;
        }
        return next < instruction.length() && instruction.charAt(next) == '!'
                && (next + 1 >= instruction.length() || instruction.charAt(next + 1) != '=');
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = TextUtil.normalize(kind);
        if (NodeKind.EXTERNAL_COMMAND.equals(normalized)) {
            return NodeKind.COMMAND;
        }
        return normalized;
    }
}
