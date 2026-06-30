package ru.hgd.sdlc.application.execution.port.out;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CodingAgentModelPlaceholderTest {

    private static final String CLAUDE = "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}";

    @Test
    void substitutesModelWhenPresent() {
        String result = CodingAgentPort.applyModelPlaceholder(CLAUDE, "claude-opus-4-8");
        assertEquals(
                "claude --model claude-opus-4-8 --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                result
        );
    }

    @Test
    void trimsModelValue() {
        String result = CodingAgentPort.applyModelPlaceholder(CLAUDE, "  claude-opus-4-8  ");
        assertEquals(
                "claude --model claude-opus-4-8 --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                result
        );
    }

    @Test
    void dropsDanglingModelFlagWhenEmpty() {
        String result = CodingAgentPort.applyModelPlaceholder(CLAUDE, "");
        // The next flag must NOT become the model value.
        assertFalse(result.contains("--model "), "no dangling --model flag");
        assertFalse(result.contains("{{MODEL}}"), "placeholder fully resolved");
        assertEquals(
                "claude --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                result
        );
    }

    @Test
    void dropsDanglingModelFlagWhenNullOrBlank() {
        assertEquals(
                "claude --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                CodingAgentPort.applyModelPlaceholder(CLAUDE, null)
        );
        assertEquals(
                "claude --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                CodingAgentPort.applyModelPlaceholder(CLAUDE, "   ")
        );
    }

    @Test
    void supportsEqualsFormFlag() {
        String template = "qwen --model={{MODEL}} --approval-mode yolo -p {{PROMPT}}";
        assertEquals(
                "qwen --approval-mode yolo -p {{PROMPT}}",
                CodingAgentPort.applyModelPlaceholder(template, null)
        );
        assertEquals(
                "qwen --model=qwen3 --approval-mode yolo -p {{PROMPT}}",
                CodingAgentPort.applyModelPlaceholder(template, "qwen3")
        );
    }
}
