package ru.hgd.sdlc.application.execution.support;

import java.util.UUID;

/**
 * Детерминированное формирование имён публикации: имя remote-ветки и текстовая метка задачи.
 * Значения стабильны при повторных прогонах/retry, т.к. зависят только от полей Run.
 */
public final class RunPublishNaming {

    private RunPublishNaming() {
    }

    /**
     * Effective-имя ветки для push и PR head.
     * <ul>
     *   <li>есть taskRef: {prefix}/{taskRef}-{short} либо {taskRef}-{short} без префикса;</li>
     *   <li>префикс без taskRef: {prefix}/{short};</li>
     *   <li>ни того, ни другого: исходный workBranch (текущее поведение).</li>
     * </ul>
     */
    public static String effectiveBranchName(String workBranch, UUID runId, String branchPrefix, String taskRef) {
        String prefix = sanitizeSegment(branchPrefix);
        String task = sanitizeSegment(taskRef);
        if (prefix == null && task == null) {
            return workBranch;
        }
        String shortRunId = runId.toString().substring(0, 8);
        if (task != null) {
            String tail = task + "-" + shortRunId;
            return prefix == null ? tail : prefix + "/" + tail;
        }
        return prefix + "/" + shortRunId;
    }

    /**
     * Метка задачи для тела коммита и PR. {prefix}/{taskRef} либо {taskRef}; null если taskRef пуст.
     */
    public static String taskLabel(String branchPrefix, String taskRef) {
        String task = trimToNull(taskRef);
        if (task == null) {
            return null;
        }
        // Collapse embedded whitespace/newlines so an agent-authored taskRef can't inject a
        // fake commit trailer line into the commit body / PR title.
        task = task.replaceAll("\\s+", " ");
        String prefix = trimToNull(branchPrefix);
        if (prefix == null) {
            return task;
        }
        prefix = prefix.replaceAll("\\s+", " ");
        return prefix + "/" + task;
    }

    private static String sanitizeSegment(String value) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        String replaced = trimmed.replaceAll("[^A-Za-z0-9._-]", "-").replaceAll("-{2,}", "-");
        String stripped = replaced.replaceAll("^[-.]+", "").replaceAll("[-.]+$", "");
        return stripped.isEmpty() ? null : stripped;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
