package ru.hgd.sdlc.application.shared.content;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.yaml.snakeyaml.error.MarkedYAMLException;

import java.util.Objects;
import java.util.regex.Pattern;

public final class YamlErrorDetails {
    private static final Pattern DOCUMENT_LIMIT =
            Pattern.compile("The incoming YAML document exceeds the limit: (\\d+) code points\\.");

    private YamlErrorDetails() {
    }

    public static String describe(JsonProcessingException error, int lineOffset) {
        if (error.getCause() instanceof MarkedYAMLException marked && marked.getProblemMark() != null) {
            var mark = marked.getProblemMark();
            return "line " + (mark.getLine() + 1 + lineOffset) + ", column " + (mark.getColumn() + 1);
        }
        var limit = DOCUMENT_LIMIT.matcher(Objects.toString(error.getOriginalMessage(), ""));
        if (limit.matches()) {
            return "document exceeds the limit of " + limit.group(1) + " code points";
        }
        var location = error.getLocation();
        return location != null && location.getLineNr() > 0 && location.getColumnNr() > 0
                ? "line " + (location.getLineNr() + lineOffset) + ", column " + location.getColumnNr()
                : "check YAML syntax";
    }
}
