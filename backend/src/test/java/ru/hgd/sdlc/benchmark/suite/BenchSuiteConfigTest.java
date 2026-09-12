package ru.hgd.sdlc.benchmark.suite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;

import java.util.List;
import java.util.Map;

/** Мета-чтение config_json без байтов base64: имена вложений остаются, содержимое — нет. */
class BenchSuiteConfigTest {

    private static final String TASK_ID = "22222222-2222-2222-2222-222222222221";

    private static BenchSuiteConfig config(BenchSuiteConfig.Attachment... attachments) {
        return new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA,
                List.of(new BenchSuiteConfig.Variant(0, "v1", "V1", "bench-impl@1.0", "1.0", null)),
                Map.of(TASK_ID, new BenchSuiteConfig.TaskSnapshot(
                        "t1", "T1", "main", "sha1", "hash1", "инструкция", List.of(attachments))),
                new BenchSuiteConfig.Judge("bench-judge@1.0", "1.0", null));
    }

    @Test
    void metaReadKeepsAttachmentNamesButSkipsBytes() {
        // legacy-конфиг: байты инлайн — мета-парсер не должен материализовать их
        BenchSuiteConfig meta = BenchSuiteConfig.readMetaQuietly(
                BenchSuiteConfig.write(config(new BenchSuiteConfig.Attachment("a.txt", "aGVsbG8="))));
        Assertions.assertNotNull(meta);
        BenchSuiteConfig.TaskSnapshot snapshot = meta.tasks().get(TASK_ID);
        Assertions.assertEquals("t1", snapshot.taskKey());
        Assertions.assertEquals("T1", snapshot.title());
        Assertions.assertEquals("main", snapshot.baseRef());
        Assertions.assertEquals("sha1", snapshot.baseSha());
        Assertions.assertEquals("hash1", snapshot.taskHash());
        Assertions.assertEquals("инструкция", snapshot.instruction());
        Assertions.assertEquals(1, snapshot.attachments().size());
        Assertions.assertEquals("a.txt", snapshot.attachments().getFirst().name());
        Assertions.assertNull(snapshot.attachments().getFirst().contentBase64());
        Assertions.assertEquals(1, meta.variants().size());
        Assertions.assertEquals("bench-judge@1.0", meta.judge().flowCanonicalName());
    }

    @Test
    void fullReadStillSeesInlineLegacyBytes() {
        BenchSuiteConfig full = BenchSuiteConfig.read(
                BenchSuiteConfig.write(config(new BenchSuiteConfig.Attachment("a.txt", "aGVsbG8="))));
        Assertions.assertEquals(1, full.tasks().get(TASK_ID).attachments().size());
        Assertions.assertEquals("a.txt", full.tasks().get(TASK_ID).attachments().getFirst().name());
        Assertions.assertEquals("aGVsbG8=", full.tasks().get(TASK_ID).attachments().getFirst().contentBase64());
    }

    /** Мета-вложение (contentBase64=null) сериализуется без content_base64 — так пишет start(). */
    @Test
    void metaOnlyAttachmentIsWrittenWithoutBytes() {
        String json = BenchSuiteConfig.write(config(new BenchSuiteConfig.Attachment("a.txt", null)));
        Assertions.assertTrue(json.contains("a.txt"), json);
        Assertions.assertFalse(json.contains("content_base64"), json);
        BenchSuiteConfig full = BenchSuiteConfig.read(json);
        Assertions.assertEquals("a.txt", full.tasks().get(TASK_ID).attachments().getFirst().name());
        Assertions.assertNull(full.tasks().get(TASK_ID).attachments().getFirst().contentBase64());
    }

    @Test
    void metaReadReturnsNullOnBlankOrBrokenJson() {
        Assertions.assertNull(BenchSuiteConfig.readMetaQuietly(null));
        Assertions.assertNull(BenchSuiteConfig.readMetaQuietly("  "));
        Assertions.assertNull(BenchSuiteConfig.readMetaQuietly("{not json"));
    }

    /** Контракт судьи аддитивен: полный и мета-парсер читают metrics, старый config_json — null. */
    @Test
    void judgeMetricsRoundTripThroughConfigJson() {
        List<BenchSuiteConfig.JudgeMetric> metrics =
                List.of(new BenchSuiteConfig.JudgeMetric("Тесты", "pytest зелёные"));
        BenchSuiteConfig withMetrics = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA,
                List.of(),
                Map.of(TASK_ID, new BenchSuiteConfig.TaskSnapshot(
                        "t1", "T1", "main", "sha1", "hash1", "инструкция", List.of(), metrics)),
                new BenchSuiteConfig.Judge("bench-judge@1.0", "1.0", null));

        String json = BenchSuiteConfig.write(withMetrics);
        Assertions.assertTrue(json.contains("\"metrics\""), json);
        Assertions.assertEquals(metrics, BenchSuiteConfig.read(json).tasks().get(TASK_ID).metrics());
        Assertions.assertEquals(metrics,
                BenchSuiteConfig.readMetaQuietly(json).tasks().get(TASK_ID).metrics());
    }

    @Test
    void legacyConfigWithoutMetricsReadsAsNull() {
        String legacy = """
                {"schema":"bench-suite/2","variants":[],"tasks":{"%s":
                  {"task_key":"t1","title":"T1","base_ref":"main","base_sha":"sha1",
                   "task_hash":"hash1","instruction":"инструкция","attachments":[]}}}
                """.formatted(TASK_ID);
        Assertions.assertNull(BenchSuiteConfig.read(legacy).tasks().get(TASK_ID).metrics());
    }
}
