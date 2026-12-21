package ru.hgd.sdlc.application.useractivity.model;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Итог проверки целостности журнала: сколько строк цепочки сверено, где цепочка начинается
 * и заканчивается, и что в ней нарушено — первые нарушения и их общее число.
 */
public record UserActivityIntegrityReport(
        /** false — цепочка неприменима: площадка пишет в топик, локальной таблицы с цепочкой нет. */
        boolean applicable,
        /** hmac_sha256 или sha256 — способ, которым записаны строки текущего ключа. */
        String algorithm,
        boolean intact,
        long verifiedRows,
        Long fromSeq,
        Long untilSeq,
        /** Сколько строк цепочки удалено очисткой и закрыто отметками. */
        long removedRows,
        /**
         * Строки без хеша: записанные до появления цепочки остаются вне её; строка без хеша после
         * начала цепочки — нарушение {@code unhashed}.
         */
        long unchainedRows,
        long problemCount,
        List<Problem> problems,
        Instant checkedAt,
        /** Подпись головы на момент проверки: в журнал приложения — как внешний якорь, вне базы. */
        String headHash) {

    /** Нарушений в отчёте больше этого числа не приводится; общее число — в {@link #problemCount()}. */
    public static final int PROBLEM_LIMIT = 50;

    public UserActivityIntegrityReport {
        problems = problems == null ? List.of() : List.copyOf(problems);
    }

    public UserActivityIntegrityReport(boolean applicable, String algorithm, boolean intact, long verifiedRows,
                                       Long fromSeq, Long untilSeq, long removedRows, long unchainedRows,
                                       long problemCount, List<Problem> problems, Instant checkedAt) {
        this(applicable, algorithm, intact, verifiedRows, fromSeq, untilSeq, removedRows, unchainedRows, problemCount,
                problems, checkedAt, null);
    }

    public static UserActivityIntegrityReport notApplicable(Instant checkedAt) {
        return new UserActivityIntegrityReport(false, null, true, 0, null, null, 0, 0, 0, List.of(), checkedAt);
    }

    /** Виды нарушений в порядке первого появления. */
    public List<String> kinds() {
        LinkedHashSet<String> kinds = new LinkedHashSet<>();
        for (Problem problem : problems) {
            kinds.add(problem.kind());
        }
        return List.copyOf(kinds);
    }

    public List<Long> seqs() {
        return problems.stream().map(Problem::seq).toList();
    }

    /**
     * @param seq    номер строки или отметки, у которой найдено нарушение; для нарушений головы —
     *               номер, который она называет (0, если она пуста)
     * @param kind   modified — содержимое строки не сходится с хешем; link — строка не продолжает
     *               предыдущую; marker — отметка удалённой строки не сходится; unverifiable — строка
     *               записана с ключом, которого нет среди ключей проверки; head — цепочка не
     *               заканчивается там, где говорит её голова, или голова не подтверждена своей
     *               подписью; truncated — конец цепочки оказался раньше конца, названного последней
     *               успешной проверкой; unhashed — строка без хеша после начала цепочки; unkeyed —
     *               при заданном ключе строка, отметка или голова хешированы без ключа выше первого
     *               элемента, подписанного ключом
     * @param detail что именно не сходится, одной строкой
     */
    public record Problem(long seq, String kind, String detail) {
    }
}
