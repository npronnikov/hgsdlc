package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkJudgeDefaultsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BenchmarkJudgeDefaults defaults = new BenchmarkJudgeDefaults(json);

    @Test
    void localizedBaseInstructionIsLoadedAndAdditionalTextCanBeRecovered() {
        String russian = defaults.get("ru-RU").instruction();
        String english = defaults.get("en-US").instruction();
        assertTrue(russian.contains("Итоговый судья"));
        assertTrue(english.contains("Benchmark final judge"));
        for (String metric : new String[]{"completeness", "correctness", "test_coverage",
                "critical_vulnerabilities", "critical_errors"}) {
            assertTrue(russian.contains("`" + metric + "`"));
            assertTrue(english.contains("`" + metric + "`"));
        }
        assertFalse(russian.equals(english));
        String combined = defaults.instruction("ru", "Проверь документацию.");
        assertTrue(combined.startsWith(russian));
        assertEquals("Проверь документацию.", defaults.additionalInstruction(combined));
        assertEquals("", defaults.additionalInstruction(english));
    }

    @Test
    void editingLegacyInstructionsRecoversOnlyTheUserAddition() {
        for (String language : new String[]{"ru", "en"}) {
            String legacy = defaults.get(language).instruction()
                    .replace("`reference`", "`../base`").replace("`candidate`", "`../challenger`")
                    .lines().filter(line -> !line.startsWith("Use the evidence locations")
                            && !line.startsWith("Используй пути к материалам"))
                    .collect(java.util.stream.Collectors.joining("\n"))
                    .replace("\n\n\n", "\n\n") + "\n";
            assertEquals("", defaults.additionalInstruction(legacy));
            assertEquals("Check docs", defaults.additionalInstruction(
                    legacy + "\n## Additional instructions / Дополнительные инструкции\n\nCheck docs\n"));
        }
    }

    @Test
    void additionalSchemaExtendsCandidateResultWithoutChangingCoreFields() throws Exception {
        String addition = """
                {"properties":{"maintainability":{"type":"integer","minimum":0,"maximum":5}},
                 "required":["maintainability"]}
                """;
        String merged = defaults.schema(addition);
        var result = json.readTree(merged).path("$defs").path("result");
        var reference = json.readTree(merged).path("$defs").path("metrics");
        assertEquals("#/$defs/metrics", json.readTree(merged).path("properties").path("reference").path("$ref").asText());
        assertEquals(100, result.path("properties").path("correctness").path("maximum").asInt());
        assertEquals(5, result.path("properties").path("maintainability").path("maximum").asInt());
        assertFalse(reference.path("properties").has("maintainability"));
        assertFalse(reference.path("properties").has("verdict"));
        assertTrue(result.path("required").toString().contains("maintainability"));
        assertEquals(addition.replaceAll("\\s+", ""),
                defaults.additionalSchema(merged).replaceAll("\\s+", ""));
        assertEquals("", defaults.additionalSchema(BenchmarkJudgeDefaults.CORE_SCHEMA));
    }

    @Test
    void additionalSchemaCannotReplaceOrRequireUnknownCoreFields() {
        assertThrows(ValidationException.class, () -> defaults.schema(
                "{\"properties\":{\"correctness\":{\"type\":\"string\"}}"));
        assertThrows(ValidationException.class, () -> defaults.schema(
                "{\"required\":[\"unknown\"]}"));
        assertThrows(ValidationException.class, () -> defaults.schema(
                "{\"$defs\":{\"result\":{}}}"));
    }
}
