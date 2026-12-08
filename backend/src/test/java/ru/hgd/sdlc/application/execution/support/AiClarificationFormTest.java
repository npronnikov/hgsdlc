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

    @Test
    void preservesQuestionsAndReturnsOneAnswerWithoutTheLabel() throws Exception {
        JsonNode original = mapper.readTree("""
                {
                  "kind":"human-form","version":"1","title":"Notifications",
                  "fields":[{"id":"recipient","type":"radio","label":"Who should be notified?",
                    "options":["Owner","Everyone"],"required":true,"value":null}]
                }
                """);

        JsonNode filled = AiClarificationForm.answer(original, mapper.readTree("""
                {"recipient":"Owner"}
                """));

        assertThat(original.path("fields").get(0).path("value").isNull()).isTrue();
        assertThat(filled.path("fields").get(0).path("options")).isEqualTo(original.path("fields").get(0).path("options"));
        assertThat(AiClarificationForm.reply(filled)).isEqualTo("Owner");
        for (String invalid : new String[]{"{}", "{\"recipient\":\"Other\"}", "{\"recipient\":[\"Owner\"]}",
                "{\"recipient\":\"Owner\",\"label\":\"replacement\"}"}) {
            JsonNode submitted = mapper.readTree(invalid);
            assertThatThrownBy(() -> AiClarificationForm.answer(original, submitted)).isInstanceOf(ValidationException.class);
        }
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
