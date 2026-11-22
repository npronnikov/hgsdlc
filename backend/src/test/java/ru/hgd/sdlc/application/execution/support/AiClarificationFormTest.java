package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiClarificationFormTest {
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
