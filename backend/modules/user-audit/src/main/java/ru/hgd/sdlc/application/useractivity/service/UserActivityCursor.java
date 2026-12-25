package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;

/**
 * Курсор страницы: момент и монотонный номер последней строки. Непрозрачен для клиента.
 */
record UserActivityCursor(Instant occurredAt, long seq) {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    static String encode(Instant occurredAt, long seq) {
        return encode(new UserActivityCursor(occurredAt, seq));
    }

    static String encode(UserActivityCursor cursor) {
        return ENCODER.encodeToString((cursor.occurredAt() + "|" + cursor.seq()).getBytes(StandardCharsets.UTF_8));
    }

    static String encode(UserActivityEventEntity last) {
        return encode(new UserActivityCursor(last.getOccurredAt(), last.getSeq()));
    }

    static UserActivityCursor decode(String value) {
        try {
            String decoded = new String(DECODER.decode(value), StandardCharsets.UTF_8);
            int separator = decoded.lastIndexOf('|');
            if (separator <= 0) {
                throw new IllegalArgumentException("cursor format");
            }
            Instant occurredAt = Instant.parse(decoded.substring(0, separator));
            if (occurredAt.isBefore(java.time.OffsetDateTime.MIN.toInstant())
                    || occurredAt.isAfter(java.time.OffsetDateTime.MAX.toInstant())) {
                // такой момент не помещается в колонку хранения: ошибка клиента, а не отказ хранилища
                throw new IllegalArgumentException("cursor instant out of range");
            }
            return new UserActivityCursor(occurredAt, Long.parseLong(decoded.substring(separator + 1)));
        } catch (IllegalArgumentException | DateTimeParseException ex) {
            throw new ValidationException("Invalid cursor");
        }
    }
}
