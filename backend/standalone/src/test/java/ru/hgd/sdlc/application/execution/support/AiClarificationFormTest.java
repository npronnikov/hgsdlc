package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiClarificationFormTest {
    private static final String OPTIONAL_FORM = """
            {"kind":"human-form","version":"1","title":"Details","fields":[
              {"id":"roles","type":"checkbox","label":"Who?","required":false,"options":["SA","QA"],"value":null},
              {"id":"notes","type":"textarea","label":"Notes?","required":false,"value":null}
            ]}
            """;
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"radio", "select"})
    void preservesQuestionsAndReturnsOneAnswerWithoutTheLabel(String type) throws Exception {
        JsonNode original = mapper.readTree("""
                {
                  "kind":"human-form","version":"1","title":"Notifications",
                  "fields":[{"id":"recipient","type":"%s","label":"Who should be notified?",
                    "options":["Owner","Everyone"],"required":true,"value":null}]
                }
                """.formatted(type));

        JsonNode filled = AiClarificationForm.answer(original, mapper.readTree("""
                {"recipient":"Owner"}
                """));

        assertThat(original.path("fields").get(0).path("value").isNull()).isTrue();
        assertThat(filled.path("fields").get(0).path("options")).isEqualTo(original.path("fields").get(0).path("options"));
        assertThat(AiClarificationForm.reply(filled)).isEqualTo("Owner");

        JsonNode customAnswers = mapper.createObjectNode().put("recipient", "  Project team  ");
        JsonNode customFilled = AiClarificationForm.answer(original, customAnswers);
        assertThat(original.path("fields").get(0).path("value").isNull()).isTrue();
        assertThat(customFilled.path("fields").get(0).path("options")).isEqualTo(original.path("fields").get(0).path("options"));
        assertThat(customFilled.path("fields").get(0).path("value")).isEqualTo(customAnswers.path("recipient"));
        assertThat(AiClarificationForm.reply(customFilled)).isEqualTo("  Project team  ");

        for (String invalid : new String[]{"{}", "{\"recipient\":\"\"}", "{\"recipient\":\"\\u00a0\\u2003\"}",
                "{\"recipient\":[\"Owner\"]}", "{\"recipient\":42}",
                "{\"recipient\":\"Owner\",\"label\":\"replacement\"}"}) {
            JsonNode submitted = mapper.readTree(invalid);
            assertThatThrownBy(() -> AiClarificationForm.answer(original, submitted)).isInstanceOf(ValidationException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"radio", "select"})
    void preservesDeclaredLegacyChoicesAndRejectsWhitespaceOnlyCustomChoices(String type) throws Exception {
        JsonNode form = mapper.readTree("""
                {"kind":"human-form","version":"1","title":"Details","fields":[
                  {"id":"recipient","type":"%s","label":"Who?","required":false,"options":["\\u00a0","Owner"],"value":null},
                  {"id":"notes","type":"textarea","label":"Notes?","required":false,"value":null}
                ]}
                """.formatted(type));
        var answers = mapper.createObjectNode().put("recipient", "\u00a0").put("notes", "Immediately");

        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(form, answers)))
                .isEqualTo("Who?: \u00a0\nNotes?: Immediately");
        answers.remove("notes");
        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Answer at least one question");
        answers.put("notes", "Immediately");
        for (String invalid : new String[]{"", " ", "\u202f", "\u00a0\u2003"}) {
            answers.put("recipient", invalid);
            assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                    .isInstanceOf(ValidationException.class)
                    .hasMessageContaining("Invalid answer for recipient");
        }

        var recipientField = (com.fasterxml.jackson.databind.node.ObjectNode) form.path("fields").get(0);
        recipientField.put("required", true);
        answers.put("recipient", "\u00a0");
        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Invalid answer for recipient");
    }

    @Test
    void formatsMultipleAnswersInQuestionOrder() throws Exception {
        JsonNode original = mapper.readTree("""
                {"kind":"human-form","version":"1","title":"Details","fields":[
                  {"id":"roles","type":"checkbox","label":"Who?","required":true,"options":["SA","QA"],"value":null},
                  {"id":"notes","type":"textarea","label":"Notes?","required":false,"value":null}
                ]}
                """);
        JsonNode submitted = mapper.readTree("""
                {"notes":"Immediately","roles":["QA","SA"]}
                """);

        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(original, submitted)))
                .isEqualTo("Who?: QA, SA\nNotes?: Immediately");
    }

    @Test
    void acceptsOneCustomCheckboxSelectionAndPreservesSelectionOrder() throws Exception {
        JsonNode original = mapper.readTree(OPTIONAL_FORM);
        var submitted = mapper.createObjectNode();
        submitted.putArray("roles").add("QA").add("  Developer  ").add("SA");

        JsonNode filled = AiClarificationForm.answer(original, submitted);

        assertThat(original.path("fields").get(0).path("value").isNull()).isTrue();
        assertThat(filled.path("fields").get(0).path("options")).isEqualTo(original.path("fields").get(0).path("options"));
        assertThat(filled.path("fields").get(0).path("value")).isEqualTo(submitted.path("roles"));
        assertThat(AiClarificationForm.reply(filled)).isEqualTo("Who?: QA,   Developer  , SA\nNotes?: ");

        submitted.putArray("roles").add("Developer");
        filled = AiClarificationForm.answer(original, submitted);
        assertThat(filled.path("fields").get(0).path("value")).isEqualTo(submitted.path("roles"));
        assertThat(AiClarificationForm.reply(filled)).isEqualTo("Who?: Developer\nNotes?: ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"QA\"", "[1]", "[null]", "[\"QA\",\"\"]", "[\"QA\",\"\\u00a0\\u202f\"]",
            "[\"QA\",\"QA\"]", "[\"Developer\",\"Developer\"]", "[\"QA\",\"Developer\",\"Designer\"]"})
    void rejectsInvalidCheckboxSelectionsEvenWhenAnotherFieldIsFilled(String rolesJson) throws Exception {
        JsonNode form = mapper.readTree(OPTIONAL_FORM);
        var answers = mapper.createObjectNode().put("notes", "Immediately");
        answers.set("roles", mapper.readTree(rolesJson));

        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"notes\":null}", "{\"notes\":\"\\t\\u00a0\"}", "{\"roles\":[]}"})
    void rejectsFormsWithNoAnswerValues(String answersJson) throws Exception {
        JsonNode form = mapper.readTree(OPTIONAL_FORM);
        JsonNode answers = mapper.readTree(answersJson);

        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Answer at least one question");
    }

    @Test
    void formatsAnAnswerWithOtherOptionalFieldsLeftBlank() throws Exception {
        JsonNode form = mapper.readTree(OPTIONAL_FORM);
        JsonNode answers = mapper.readTree("{\"roles\":[],\"notes\":\"Immediately\"}");

        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(form, answers)))
                .isEqualTo("Who?: \nNotes?: Immediately");
    }

    @Test
    void rejectsUnicodeWhitespaceInRequiredTextWhenAnotherFieldIsFilled() throws Exception {
        JsonNode form = mapper.readTree("""
                {"kind":"human-form","version":"1","title":"Details","fields":[
                  {"id":"required","type":"text","label":"Required?","required":true,"value":null},
                  {"id":"notes","type":"textarea","label":"Notes?","required":false,"value":null}
                ]}
                """);
        var answers = mapper.createObjectNode().put("required", "\u00a0").put("notes", "Immediately");

        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Invalid answer for required");

        answers.put("required", "Owner");
        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(form, answers)))
                .isEqualTo("Required?: Owner\nNotes?: Immediately");
    }

    @Test
    void rejectsAWhitespaceOnlyRequiredSelectionFromAnExistingForm() throws Exception {
        JsonNode form = mapper.readTree("""
                {"kind":"human-form","version":"1","title":"Details","fields":[
                  {"id":"roles","type":"checkbox","label":"Who?","required":true,"options":["\\u00a0","QA"],"value":null},
                  {"id":"notes","type":"textarea","label":"Notes?","required":false,"value":null}
                ]}
                """);
        var answers = mapper.createObjectNode().put("notes", "Immediately");
        answers.putArray("roles").add("\u00a0");

        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Invalid selected options for roles");
        answers.putArray("roles").add("QA");
        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(form, answers)))
                .isEqualTo("Who?: QA\nNotes?: Immediately");

        answers.putArray("roles").add("\u00a0").add("Developer");
        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(form, answers)))
                .isEqualTo("Who?: \u00a0, Developer\nNotes?: Immediately");

        var rolesField = (com.fasterxml.jackson.databind.node.ObjectNode) form.path("fields").get(0);
        rolesField.put("required", false);
        answers.putArray("roles").add("\u00a0");
        assertThat(AiClarificationForm.reply(AiClarificationForm.answer(form, answers)))
                .isEqualTo("Who?: \u00a0\nNotes?: Immediately");
        answers.remove("notes");
        assertThatThrownBy(() -> AiClarificationForm.answer(form, answers))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Answer at least one question");
    }

    @Test
    void returnsAnEmptyReplyForPreviouslyAcceptedBlankFields() throws Exception {
        JsonNode filled = mapper.readTree(OPTIONAL_FORM.replace("\"value\":null", "\"value\":\"\\u00a0\""));

        assertThat(AiClarificationForm.reply(filled)).isEmpty();
    }

    @Test
    void rejectsUnsupportedVersionsAndDuplicateQuestions() throws Exception {
        JsonNode form = mapper.readTree("""
                {"kind":"human-form","version":"1","title":"Details","fields":[
                  {"id":"same","type":"text","label":"First","required":true,"value":null},
                  {"id":"same","type":"text","label":"Second","required":true,"value":null}
                ]}
                """);

        assertThatThrownBy(() -> AiClarificationForm.validate(form)).isInstanceOf(ValidationException.class)
                .hasMessageContaining("duplicate");
        ((com.fasterxml.jackson.databind.node.ObjectNode) form).put("version", "2");
        assertThatThrownBy(() -> AiClarificationForm.validate(form)).isInstanceOf(ValidationException.class)
                .hasMessageContaining("version 1");
    }
}
