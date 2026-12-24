package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public final class AiClarificationForm {
    private static final Set<String> TEXT_TYPES = Set.of("text", "textarea");
    private static final Set<String> CHOICE_TYPES = Set.of("radio", "select", "checkbox");
    private static final Pattern NON_WHITESPACE = Pattern.compile("\\P{IsWhite_Space}");

    private AiClarificationForm() {
    }

    public static void validate(JsonNode form) {
        if (form == null || !form.isObject() || !hasText(form.path("kind"), "human-form")
                || !hasText(form.path("version"), "1") || !nonBlankText(form.path("title"))
                || !form.path("fields").isArray() || form.path("fields").isEmpty()) {
            throw invalid("Expected a nonempty human-form version 1");
        }
        Set<String> ids = new HashSet<>();
        for (JsonNode field : form.path("fields")) {
            String id = field.path("id").textValue();
            String type = field.path("type").asText("");
            if (id == null || id.isBlank() || !ids.add(id) || !nonBlankText(field.path("label"))
                    || !field.path("required").isBoolean() || !field.path("value").isNull()) {
                throw invalid("Invalid or duplicate field: " + id);
            }
            if (CHOICE_TYPES.contains(type)) {
                if (optionValues(field.path("options"), id).isEmpty()) {
                    throw invalid("Missing options for " + id);
                }
            } else if (!TEXT_TYPES.contains(type) || field.has("options")) {
                throw invalid("Invalid field type or options for " + id);
            }
        }
    }

    public static JsonNode answer(JsonNode form, JsonNode answers) {
        validate(form);
        if (answers == null || !answers.isObject()) {
            throw invalid("Answers must be an object keyed by field ID");
        }
        JsonNode filled = form.deepCopy();
        Set<String> known = new HashSet<>();
        for (JsonNode field : filled.path("fields")) {
            String id = field.path("id").textValue();
            known.add(id);
            JsonNode value = answers.path(id);
            String type = field.path("type").textValue();
            boolean required = field.path("required").booleanValue();
            if (value.isMissingNode() || value.isNull()) {
                if (required) {
                    throw invalid("Answer is required for " + id);
                }
                continue;
            }
            if ("checkbox".equals(type)) {
                Set<String> customOptions = optionValues(value, id);
                customOptions.removeAll(optionValues(field.path("options"), id));
                if ((required && !hasAnswerValue(value)) || customOptions.size() > 1
                        || customOptions.stream().anyMatch(option -> !hasAnswerText(option))) {
                    throw invalid("Invalid selected options for " + id);
                }
            } else if (!value.isTextual() || (required && !hasAnswerText(value.textValue()))
                    || (CHOICE_TYPES.contains(type) && !hasAnswerText(value.textValue())
                        && !optionValues(field.path("options"), id).contains(value.textValue()))) {
                throw invalid("Invalid answer for " + id);
            }
            ((ObjectNode) field).set("value", value.deepCopy());
        }
        answers.fieldNames().forEachRemaining(id -> {
            if (!known.contains(id)) {
                throw invalid("Unknown field: " + id);
            }
        });
        if (!hasAnswer(filled.path("fields"))) {
            throw invalid("Answer at least one question");
        }
        return filled;
    }

    public static String reply(JsonNode filledForm) {
        JsonNode fields = filledForm.path("fields");
        if (!hasAnswer(fields)) {
            return "";
        }
        if (fields.size() == 1) {
            return replyValue(fields.get(0).path("value"));
        }
        List<String> answers = new ArrayList<>();
        for (JsonNode field : fields) {
            answers.add(field.path("label").asText() + ": " + replyValue(field.path("value")));
        }
        return String.join("\n", answers);
    }

    public static boolean hasAnswerText(String value) {
        return value != null && NON_WHITESPACE.matcher(value).find();
    }

    private static boolean hasAnswer(JsonNode fields) {
        for (JsonNode field : fields) {
            if (hasAnswerValue(field.path("value"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnswerValue(JsonNode value) {
        if (!value.isArray()) {
            return hasAnswerText(value.textValue());
        }
        for (JsonNode selection : value) {
            if (hasAnswerText(selection.textValue())) {
                return true;
            }
        }
        return false;
    }

    private static String replyValue(JsonNode value) {
        if (value.isArray()) {
            List<String> selections = new ArrayList<>();
            value.forEach(selection -> selections.add(selection.textValue()));
            return String.join(", ", selections);
        }
        return value.asText("");
    }

    private static Set<String> optionValues(JsonNode options, String id) {
        Set<String> values = new HashSet<>();
        if (!options.isArray()) {
            throw invalid("Expected an array of options for " + id);
        }
        for (JsonNode option : options) {
            if (!nonBlankText(option) || !values.add(option.textValue())) {
                throw invalid("Invalid or duplicate option for " + id);
            }
        }
        return values;
    }

    private static boolean nonBlankText(JsonNode value) {
        return value.isTextual() && !value.textValue().isBlank();
    }

    private static boolean hasText(JsonNode value, String expected) {
        return value.isTextual() && expected.equals(value.textValue());
    }

    private static ValidationException invalid(String reason) {
        return new ValidationException("AI clarification: " + reason);
    }
}
