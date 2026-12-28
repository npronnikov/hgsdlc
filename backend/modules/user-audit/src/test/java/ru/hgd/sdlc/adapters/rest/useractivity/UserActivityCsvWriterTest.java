package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityCsvWriterTest {

    /** Предел байт, который в сценариях содержания не участвует. */
    private static final long ROOMY = 1L << 30;

    @Test
    void rowCarriesTheRequestIdOfTheEvent() throws IOException {
        List<String> lines = lines(csv(List.of(event("req-1", "JUnit/1", 7))));

        assertThat(lines.get(0)).contains(";request_id;session_id;");
        assertThat(lines.get(1)).contains(";req-1;");
    }

    @Test
    void rowCarriesTheSchemaVersionInALastColumnAfterTheFormerOnes() throws IOException {
        List<String> lines = lines(csv(List.of(event("req-1", "JUnit/1", 7))));

        assertThat(lines.get(0)).startsWith("occurred_at;seq;user_id;").endsWith(";request_id;session_id;auth_method;"
                + "source_node;error_message;schema_version");
        // у остальных колонок позиция та же, что до появления версии схемы
        assertThat(lines.get(1).split(";")).hasSize(lines.get(0).split(";").length).endsWith("1");
        String formerHeader = lines.get(0).substring(0, lines.get(0).length() - ";schema_version".length());
        assertThat(formerHeader.split(";"))
                .containsSequence("request_id", "session_id", "auth_method", "source_node", "error_message");
    }

    // строка без значений во времени, результате и прочих объектных полях (другая версия контракта, читатель топика):
    // в файле пустые ячейки, а не текст «null» в каждом столбце
    @Test
    void absentValuesAreEmptyCellsNotTheWordNull() throws IOException {
        UserActivityEventEntity bare = UserActivityEventEntity.builder()
                .id(UUID.randomUUID()).userId("alice").action("projects.get")
                .eventType(UserActivityType.USER_VIEW).build();
        List<String> header = header(csv(List.of(event("req-1", "JUnit/1", 7))));
        List<String> cells = cells(csv(List.of(bare)), 1);

        assertThat(lines(csv(List.of(bare))).get(1)).doesNotContain("null");
        for (String column : List.of("occurred_at", "result", "status_code", "error_code")) {
            assertThat(cells.get(header.indexOf(column))).as(column).isEmpty();
        }
    }

    // без проекта ячейка project_id пустая: String.valueOf(null) писал бы в неё текст «null»,
    // и пустой проект в файле не отличить от проекта с таким именем
    @Test
    void emptyProjectIdIsAnEmptyCellNotTheWordNull() throws IOException {
        List<String> header = header(csv(List.of(event("req-1", "JUnit/1", 7))));
        int projectColumn = header.indexOf("project_id");
        UUID projectId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UserActivityEventEntity withProject = event("req-2", "JUnit/1", 6);
        withProject.setProjectId(projectId);
        String withoutProject = lines(csv(List.of(event("req-1", "JUnit/1", 7)))).get(1);
        String namedProject = lines(csv(List.of(withProject))).get(1);

        assertThat(withoutProject.split(";", -1)[projectColumn]).isEmpty();
        assertThat(withoutProject).doesNotContain("null");
        // то же место в соседней строке называет проект
        assertThat(namedProject.split(";", -1)[projectColumn]).isEqualTo(projectId.toString());
        // пустая ячейка стоит между двумя разделителями — там, где у строки с проектом идентификатор
        int projectEnd = header.indexOf("result");
        assertThat(withoutProject.split(";", -1)[projectEnd]).isEqualTo("SUCCESS");
        assertThat(namedProject.split(";", -1)[projectEnd]).isEqualTo("SUCCESS");
    }

    @Test
    void cellThatStartsLikeASpreadsheetFormulaIsNeutralised() throws IOException {
        for (String formula : List.of("=1+1", "+1+1", "-1+1", "@SUM(1)", "\t=1", "\r=1", "\n=1", " =1+1", "  +1+1",
                "\t =1")) {
            String csv = new String(csv(List.of(event("req-1", formula, 7))), StandardCharsets.UTF_8);

            // апостроф стоит сразу после разделителя или открывающей кавычки ячейки
            assertThat(csv).as(formula).matches("(?s).*[;\"]'" + java.util.regex.Pattern.quote(formula) + ".*");
        }
    }

    @Test
    void ordinaryCellIsNotChanged() throws IOException {
        List<String> lines = lines(csv(List.of(event("req-1", "Mozilla/5.0 (X11; Linux)", 7))));

        assertThat(lines.get(1)).contains("\"Mozilla/5.0 (X11; Linux)\"");
    }

    // выгрузка тому, кто видит только факт записи: столбцы контекста и данных — с отметкой, а не пустые,
    // шапка та же, что у полной выгрузки, а столбцы факта — те же поля, что факт записи в ответе списка
    @Test
    void maskedExportMarksTheColumnsOfContextAndDataAndKeepsTheFacts() throws IOException {
        List<String> header = header(csv(List.of(event("req-1", "JUnit/1", 7))));
        UserActivityEventEntity event = event("req-1", "JUnit/1", 7);
        event.setDetailsJson("{\"ids\":[1,2]}");
        event.setErrorMessage("boom");
        event.setErrorCode("conflict");
        event.setStatusCode(201);
        event.setScheduled(true);
        event.setCoalesceCount(3);

        byte[] maskedCsv = csv(List.of(event), true);

        List<String> cells = cells(maskedCsv, 1);
        assertThat(lines(maskedCsv).get(0)).isEqualTo(String.join(";", header));
        // каждое поле факта — столбец файла, и в файле у него то же значение, что у факта записи
        assertThat(header).containsAll(UserActivityFacts.FIELDS);
        List<String> fact = cells(csv(List.of(UserActivityFacts.of(event)), false), 1);
        for (String column : UserActivityFacts.FIELDS) {
            assertThat(cells.get(header.indexOf(column))).as("fact column %s", column)
                    .isEqualTo(fact.get(header.indexOf(column))).isNotEmpty().isNotEqualTo(UserActivityCsvWriter.MASKED);
        }
        // все прочие столбцы — контекст и данные: закрыты, даже если у строки факта значения нет
        for (String column : header) {
            if (!UserActivityFacts.FIELDS.contains(column)) {
                assertThat(cells.get(header.indexOf(column))).as(column).isEqualTo(UserActivityCsvWriter.MASKED);
            }
        }
        String text = new String(maskedCsv, StandardCharsets.UTF_8);
        assertThat(text).doesNotContain("alice").doesNotContain("Alice").doesNotContain("JUnit/1")
                .doesNotContain("req-1").doesNotContain("boom").doesNotContain("[1,2]");
        // номер строки — навигация списка, наружу он не отдаётся: в файле читателя факта его нет
        assertThat(UserActivityFacts.FIELDS).doesNotContain("seq");
    }

    // файл пишется строка за строкой: каждая уходит в поток с её записью, а не копится в писателе до конца
    @Test
    void rowsAreHandedToTheStreamAsTheyAreWritten() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, ROOMY);
        assertThat(writer.writeRow(event("req-1", "JUnit/1", 7))).isTrue();
        int afterFirstRow = out.size();
        assertThat(writer.writeRow(event("req-2", "JUnit/1", 6))).isTrue();

        assertThat(afterFirstRow).isGreaterThan(0);
        assertThat(out.size()).isGreaterThan(afterFirstRow);
        assertThat(new String(out.toByteArray(), StandardCharsets.UTF_8)).startsWith("\uFEFFoccurred_at;")
                .contains("req-1").contains("req-2");
        assertThat(writer.rows()).isEqualTo(2);
        assertThat(writer.bytes()).isEqualTo(out.size());
    }

    // выгрузка без строк — всё равно файл: BOM и строка заголовка, без строк событий
    @Test
    void emptyExportIsTheHeaderOnly() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, ROOMY);
        writer.flush();

        assertThat(Arrays.copyOfRange(out.toByteArray(), 0, 3))
                .containsExactly((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        assertThat(lines(out.toByteArray())).hasSize(1);
        assertThat(lines(out.toByteArray()).get(0)).startsWith("occurred_at;seq;");
        assertThat(writer.rows()).isZero();
        assertThat(writer.firstSeq()).isEmpty();
        assertThat(writer.lastSeq()).isEmpty();
    }

    // предел байт: строка пишется целиком и только пока файл с ней укладывается в предел; не уложившаяся
    // не пишется — ни в поток, ни в число строк, ни в диапазон номеров
    @Test
    void rowThatDoesNotFitWithinTheByteLimitIsNotWritten() throws IOException {
        UserActivityEventEntity first = event("req-1", "JUnit/1", 7);
        UserActivityEventEntity second = event("req-2", "JUnit/1", 6);
        int headerBytes = csv(List.of()).length;
        int firstRowBytes = csv(List.of(first)).length - headerBytes;
        int secondRowBytes = csv(List.of(second)).length - headerBytes;
        int limit = headerBytes + firstRowBytes + secondRowBytes - 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, limit);
        assertThat(writer.writeRow(first)).isTrue();
        assertThat(writer.writeRow(second)).isFalse();
        writer.flush();

        assertThat(out.size()).isEqualTo(headerBytes + firstRowBytes).isLessThanOrEqualTo(limit);
        assertThat(out.toByteArray()).containsExactly(Arrays.copyOf(csv(List.of(first, second)), headerBytes + firstRowBytes));
        assertThat(writer.rows()).isEqualTo(1);
        assertThat(writer.bytes()).isEqualTo(out.size());
        assertThat(writer.sha256()).isEqualTo(ChecksumUtil.sha256(out.toByteArray()));
        // вторая строка не вошла и в диапазон номеров
        assertThat(writer.firstSeq()).hasValue(7L);
        assertThat(writer.lastSeq()).hasValue(7L);
    }

    // строка, с которой файл ровно укладывается в предел, пишется: предел — включительно
    @Test
    void rowThatFillsTheFileUpToTheLimitExactlyIsWritten() throws IOException {
        UserActivityEventEntity first = event("req-1", "JUnit/1", 7);
        UserActivityEventEntity second = event("req-2", "JUnit/1", 6);
        int whole = csv(List.of(first, second)).length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, whole);
        assertThat(writer.writeRow(first)).isTrue();
        assertThat(writer.writeRow(second)).isTrue();
        writer.flush();

        assertThat(out.size()).isEqualTo(whole);
        assertThat(writer.rows()).isEqualTo(2);
    }

    // сумма считается при записи — по тем же байтам, что ушли в поток: по ней файл позже находят в событии выгрузки
    @Test
    void hashIsTheSumOfTheBytesHandedToTheStream() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, ROOMY);
        writer.writeRow(event("req-1", "JUnit/1", 7));
        writer.writeRow(event("req-2", "Браузер/1", 6));
        writer.flush();

        assertThat(writer.sha256()).hasSize(64).isEqualTo(ChecksumUtil.sha256(out.toByteArray()));
        assertThat(writer.bytes()).isEqualTo(out.size());
    }

    // предел считает байты кодировки, а не символы: кириллица в UTF-8 занимает два байта на букву
    @Test
    void sizeCountsEncodedBytesNotCharacters() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, ROOMY);
        writer.writeRow(event("req-1", "Браузер/1", 7));
        writer.flush();

        String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        assertThat(text.length()).isLessThan((int) writer.bytes());
        assertThat(text.getBytes(StandardCharsets.UTF_8)).hasSize((int) writer.bytes());
    }

    // диапазон номеров строк цепочки — минимум и максимум вынесенных; строка без номера в него не входит
    @Test
    void seqRangeSpansTheWrittenRowsAndSkipsTheUnnumberedOnes() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, false, ROOMY);
        writer.writeRow(event("req-1", "JUnit/1", 30));
        writer.writeRow(event("req-0", "JUnit/1", 0));
        writer.writeRow(event("req-2", "JUnit/1", 20));

        assertThat(writer.rows()).isEqualTo(3);
        assertThat(writer.firstSeq()).hasValue(20L);
        assertThat(writer.lastSeq()).hasValue(30L);
    }

    private static List<String> lines(byte[] csv) {
        return List.of(new String(csv, StandardCharsets.UTF_8).substring(1).split("\r\n"));
    }

    private static List<String> header(byte[] csv) {
        return List.of(lines(csv).get(0).split(";"));
    }

    private static List<String> cells(byte[] csv, int line) {
        return List.of(lines(csv).get(line).split(";", -1));
    }

    /** Файл, собранный из строк потоком; поток в тестах — память. */
    private static byte[] csv(List<UserActivityEventEntity> events) throws IOException {
        return csv(events, false);
    }

    private static byte[] csv(List<UserActivityEventEntity> events, boolean masked) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UserActivityCsvWriter writer = new UserActivityCsvWriter(out, masked, ROOMY);
        for (UserActivityEventEntity event : events) {
            writer.writeRow(event);
        }
        writer.flush();
        return out.toByteArray();
    }

    private static UserActivityEventEntity event(String requestId, String userAgent, long seq) {
        return UserActivityEventEntity.builder()
                .id(UUID.randomUUID())
                .seq(seq)
                .occurredAt(Instant.parse("2026-12-07T10:00:00Z"))
                .userId("alice")
                .usernameSnapshot("Alice")
                .eventType(UserActivityType.USER_VIEW)
                .action("projects.get")
                .entityType("project")
                .entityId("p-1")
                .result(ActivityResult.SUCCESS)
                .statusCode(200)
                .userAgent(userAgent)
                .requestId(requestId)
                .coalesceCount(1)
                .build();
    }
}
