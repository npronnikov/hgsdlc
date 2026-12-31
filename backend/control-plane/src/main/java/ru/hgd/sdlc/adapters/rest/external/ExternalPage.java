package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import ru.hgd.sdlc.domain.shared.ValidationException;

public record ExternalPage<T>(List<T> items, @JsonProperty("next_cursor") String nextCursor) {
    private record Cursor(UUID keyId, String scope, String filter, String last) {}

    /** Only pass rows authorized for this request. A cursor is a position, never a permission. */
    public static <T> ExternalPage<T> of(ObjectMapper mapper, ExternalActor actor, String scope, String filter,
                                         int limit, String cursor, List<T> sorted, Function<T, String> sortKey) {
        if (limit < 1 || limit > 100) {
            throw new ValidationException("limit must be between 1 and 100");
        }
        try {
            int from = 0;
            if (cursor != null) {
                if (cursor.isBlank() || cursor.length() > 4096) {
                    throw new ValidationException("Invalid cursor");
                }
                var position = mapper.readValue(Base64.getUrlDecoder().decode(cursor), Cursor.class);
                if (position == null || !actor.keyId().equals(position.keyId()) || !scope.equals(position.scope())
                        || !Objects.equals(filter, position.filter()) || position.last() == null
                        || !cursor.equals(encode(mapper, position))) {
                    throw new ValidationException("Invalid cursor");
                }
                while (from < sorted.size() && sortKey.apply(sorted.get(from)).compareTo(position.last()) <= 0) {
                    from++;
                }
            }
            int end = Math.min(from + limit, sorted.size());
            String next = end == sorted.size() ? null : encode(mapper,
                    new Cursor(actor.keyId(), scope, filter, sortKey.apply(sorted.get(end - 1))));
            return new ExternalPage<>(List.copyOf(sorted.subList(from, end)), next);
        } catch (IllegalArgumentException | IOException invalid) {
            throw new ValidationException("Invalid cursor");
        }
    }

    private static String encode(ObjectMapper mapper, Cursor cursor) throws IOException {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(cursor));
    }
}
