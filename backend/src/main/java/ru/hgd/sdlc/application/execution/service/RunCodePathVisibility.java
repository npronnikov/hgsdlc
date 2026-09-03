package ru.hgd.sdlc.application.execution.service;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

final class RunCodePathVisibility {

    private static final Set<String> HIDDEN_HGSDLC_DIRECTORIES = Set.of(".runtime", "acp", "ask", "context", "logs", "user_ctx");

    private RunCodePathVisibility() {
    }

    static boolean isHidden(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        List<String> segments = Arrays.stream(path.replace('\\', '/').split("/"))
                .filter(segment -> !segment.isBlank() && !".".equals(segment))
                .toList();
        int hgsdlcIndex = segments.indexOf(".hgsdlc");
        if (hgsdlcIndex < 0 || hgsdlcIndex + 1 >= segments.size()) {
            return false;
        }
        String hgsdlcChild = segments.get(hgsdlcIndex + 1);
        if (HIDDEN_HGSDLC_DIRECTORIES.contains(hgsdlcChild)) {
            return true;
        }
        if (!"nodes".equals(hgsdlcChild)) {
            return false;
        }
        for (int i = hgsdlcIndex + 2; i < segments.size(); i++) {
            String segment = segments.get(i);
            if (segment.startsWith("checkpoint-") || segment.endsWith(".log")) {
                return true;
            }
        }
        return false;
    }
}
