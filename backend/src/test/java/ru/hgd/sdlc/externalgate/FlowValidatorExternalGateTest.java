package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Валидация узла external_gate: три обязательных handler-а, adapter.type,
 * max_loop_count/keep_changes/session_policy на on_rework независимо от
 * статического распознавания цикла, посторонние handler-ы запрещены.
 */
class FlowValidatorExternalGateTest {

    private final FlowValidator validator = new FlowValidator(CatalogTextLength.CODE_POINTS);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void validExternalGateNodeProducesNoErrors() {
        List<String> errors = validator.validate(flow("""
                {
                  "id": "payments-preview",
                  "version": "1.0",
                  "title": "preview",
                  "start_node_id": "coding-agent",
                  "failure_node_id": "failed-terminal",
                  "nodes": [
                    {"id": "coding-agent", "title": "coding", "type": "ai", "instruction": "implement", "routing_type": "static", "execution_context": [],
                     "on_success": {"transition": "N2NGate"}},
                    {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                     "adapter": {"type": "jenkins"},
                     "on_success": {"transition": "deploy"},
                     "on_rework": {"transition": "coding-agent", "max_loop_count": 3,
                                   "keep_changes": true, "session_policy": "resume_previous_session"},
                     "on_timeout": {"transition": "failed-terminal"}},
                    {"id": "deploy", "title": "deploy", "type": "ai", "instruction": "deploy", "routing_type": "static", "execution_context": [],
                     "on_success": {"transition": "failed-terminal"}},
                    {"id": "failed-terminal", "title": "fail", "type": "terminal", "execution_context": []}
                  ]
                }
                """));
        assertThat(errors).noneMatch(error -> error.contains("N2NGate"));
    }

    @Test
    void adapterTypeIsRequired() {
        List<String> errors = validator.validate(flow("""
                {
                  "id": "f", "version": "1.0", "title": "t",
                  "start_node_id": "N2NGate", "failure_node_id": "term",
                  "nodes": [
                    {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                     "on_success": {"transition": "term"},
                     "on_rework": {"transition": "term", "max_loop_count": 1,
                                   "keep_changes": false, "session_policy": "new_session"},
                     "on_timeout": {"transition": "term"}},
                    {"id": "term", "title": "t2", "type": "terminal", "execution_context": []}
                  ]
                }
                """));
        assertThat(errors).anyMatch(error -> error.contains("adapter.type"));
    }

    @Test
    void onTimeoutHandlerIsRequired() {
        List<String> errors = validator.validate(flow("""
                {
                  "id": "f", "version": "1.0", "title": "t",
                  "start_node_id": "N2NGate", "failure_node_id": "term",
                  "nodes": [
                    {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                     "adapter": {"type": "jenkins"},
                     "on_success": {"transition": "term"},
                     "on_rework": {"transition": "term", "max_loop_count": 1,
                                   "keep_changes": false, "session_policy": "new_session"}},
                    {"id": "term", "title": "t2", "type": "terminal", "execution_context": []}
                  ]
                }
                """));
        assertThat(errors).anyMatch(error -> error.contains("on_timeout"));
    }

    @Test
    void maxLoopCountIsRequiredEvenWithoutStaticCycle() {
        // on_rework -> terminal: цикла нет, но для внешнего гейта счётчик обязателен
        List<String> errors = validator.validate(flow("""
                {
                  "id": "f", "version": "1.0", "title": "t",
                  "start_node_id": "N2NGate", "failure_node_id": "term",
                  "nodes": [
                    {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                     "adapter": {"type": "jenkins"},
                     "on_success": {"transition": "term"},
                     "on_rework": {"transition": "term", "keep_changes": false,
                                   "session_policy": "new_session"},
                     "on_timeout": {"transition": "term"}},
                    {"id": "term", "title": "t2", "type": "terminal", "execution_context": []}
                  ]
                }
                """));
        assertThat(errors).anyMatch(error -> error.contains("max_loop_count >= 1"));
    }

    @Test
    void keepChangesAndSessionPolicyAreRequiredOnRework() {
        List<String> errors = validator.validate(flow("""
                {
                  "id": "f", "version": "1.0", "title": "t",
                  "start_node_id": "N2NGate", "failure_node_id": "term",
                  "nodes": [
                    {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                     "adapter": {"type": "jenkins"},
                     "on_success": {"transition": "term"},
                     "on_rework": {"transition": "term", "max_loop_count": 2},
                     "on_timeout": {"transition": "term"}},
                    {"id": "term", "title": "t2", "type": "terminal", "execution_context": []}
                  ]
                }
                """));
        assertThat(errors).anyMatch(error -> error.contains("keep_changes is required"));
        assertThat(errors).anyMatch(error -> error.contains("session_policy is required"));
    }

    @Test
    void unknownHandlersAreForbidden() {
        List<String> errors = validator.validate(flow("""
                {
                  "id": "f", "version": "1.0", "title": "t",
                  "start_node_id": "N2NGate", "failure_node_id": "term",
                  "nodes": [
                    {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                     "adapter": {"type": "jenkins"},
                     "on_success": {"transition": "term"},
                     "on_rework": {"transition": "term", "max_loop_count": 1,
                                   "keep_changes": false, "session_policy": "new_session"},
                     "on_timeout": {"transition": "term"},
                     "on_approve": {"transition": "term"}},
                    {"id": "term", "title": "t2", "type": "terminal", "execution_context": []}
                  ]
                }
                """));
        assertThat(errors).anyMatch(error -> error.contains("on_approve")
                && error.contains("not allowed for external_gate"));
    }

    private FlowModel flow(String json) {
        try {
            return objectMapper.readValue(json, FlowModel.class);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
