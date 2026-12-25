package ru.hgd.sdlc.adapters.rest.useractivity;

import lombok.RequiredArgsConstructor;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityActor;
import ru.hgd.sdlc.application.useractivity.model.UserActivityPage;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySummary;
import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Журнал действий в wire-формате. Отсутствующие поля не выдаются вовсе; читателю факта отдаётся
 * только {@link UserActivityFactResponse} — ровно поля {@link UserActivityFacts#FIELDS}.
 */
@RequiredArgsConstructor
@Component
public class UserActivityRestMapper {

    private final ObjectMapper objectMapper;

    public UserActivityPageResponse toPageResponse(UserActivityPage page) {
        List<UserActivityItemResponse> items = page.items().stream()
                .map(event -> item(page, event))
                .toList();
        return new UserActivityPageResponse(items, page.nextCursor(), page.total(), page.page(), page.size(),
                page.masked() ? Boolean.TRUE : null);
    }

    /** Строка страницы в том виде, в каком её видит читатель: вид выбирает сервер по праву читателя. */
    private UserActivityItemResponse item(UserActivityPage page, UserActivityEventEntity event) {
        return toItemResponse(event, page.masked());
    }

    /** Одна строка журнала — карточка записи: аудитору событие целиком, читателю факта — тот же факт, что в списке. */
    public UserActivityItemResponse toItemResponse(UserActivityEventEntity event, boolean masked) {
        return masked ? toFactResponse(event) : toEventResponse(event);
    }

    /** Субъекты журнала для выбора фильтра. */
    public List<UserActivityActorResponse> toActorResponses(List<UserActivityActor> actors) {
        return actors.stream().map(actor -> new UserActivityActorResponse(actor.userId(), actor.usernameSnapshot())).toList();
    }

    /** Строка факта записи: время, класс действия, результат и статус ответа — и ничего больше. */
    public UserActivityFactResponse toFactResponse(UserActivityEventEntity event) {
        return new UserActivityFactResponse(
                event.getOccurredAt(),
                event.getEventType().name(),
                event.getEventType().category().key(),
                event.getAction(),
                event.getResult().name(),
                event.getStatusCode()
        );
    }

    public UserActivitySummaryResponse toSummaryResponse(UserActivitySummary summary) {
        List<CategorySettingsResponse> categories = summary.categories().stream()
                .map(this::toCategoryResponse)
                .toList();
        return new UserActivitySummaryResponse(summary.countsAvailable(), summary.total24h(), summary.failedLogins24h(),
                summary.disabledCategories(), summary.failedWrites(),
                summary.lostWrites(), summary.droppedWrites(), summary.pendingWrites(), categories);
    }

    public List<CategorySettingsResponse> toCategoryResponses(List<CategorySettings> settings) {
        return settings.stream().map(this::toCategoryResponse).toList();
    }

    public UserActivityEventResponse toEventResponse(UserActivityEventEntity event) {
        return new UserActivityEventResponse(
                UserActivityEventMapper.schemaVersion(event),
                event.getSeq(),
                event.getOccurredAt(),
                event.getUserId(),
                event.getUsernameSnapshot(),
                event.getEventType().name(),
                event.getEventType().category().key(),
                event.getAction(),
                event.getEntityType(),
                event.getEntityId(),
                event.getEntityTitleSnapshot(),
                event.getProjectId(),
                event.getResult().name(),
                event.getErrorCode(),
                event.getIp(),
                event.getUserAgent(),
                event.getHttpMethod(),
                event.getHttpPath(),
                event.getStatusCode(),
                event.getOnBehalfOf(),
                event.isScheduled(),
                event.getCoalesceCount(),
                parseDetails(event.getDetailsJson()),
                event.getRequestId(),
                event.getSessionId(),
                event.getAuthMethod(),
                event.getSourceNode(),
                event.getErrorMessage(),
                event.getStoredAt()
        );
    }

    public CategorySettingsResponse toCategoryResponse(CategorySettings settings) {
        return new CategorySettingsResponse(
                settings.category().key(),
                settings.enabled(),
                settings.retentionDays(),
                settings.enabledOverridden(),
                settings.retentionOverridden(),
                settings.defaultEnabled(),
                settings.defaultRetentionDays(),
                settings.captureAvailable(),
                settings.mandatory()
        );
    }

    private JsonNode parseDetails(String detailsJson) {
        if (detailsJson == null || detailsJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(detailsJson);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    /** Строка страницы: аудитору — событие целиком, остальным — только факт записи. */
    public sealed interface UserActivityItemResponse permits UserActivityEventResponse, UserActivityFactResponse {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserActivityEventResponse(
            /** версия схемы, которой записана строка */
            @JsonProperty("schema_version") int schemaVersion,
            long seq,
            @JsonProperty("occurred_at") Instant occurredAt,
            @JsonProperty("user_id") String userId,
            @JsonProperty("username_snapshot") String usernameSnapshot,
            @JsonProperty("event_type") String eventType,
            String category,
            String action,
            @JsonProperty("entity_type") String entityType,
            @JsonProperty("entity_id") String entityId,
            @JsonProperty("entity_title") String entityTitle,
            @JsonProperty("project_id") UUID projectId,
            String result,
            @JsonProperty("error_code") String errorCode,
            String ip,
            @JsonProperty("user_agent") String userAgent,
            @JsonProperty("http_method") String httpMethod,
            @JsonProperty("http_path") String httpPath,
            @JsonProperty("status_code") Integer statusCode,
            @JsonProperty("on_behalf_of") String onBehalfOf,
            @JsonProperty("is_scheduled") boolean scheduled,
            @JsonProperty("coalesce_count") int coalesceCount,
            JsonNode details,
            /** идентификатор запроса — тот же, что в заголовке X-Request-Id ответа */
            @JsonProperty("request_id") String requestId,
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("auth_method") String authMethod,
            @JsonProperty("source_node") String sourceNode,
            @JsonProperty("error_message") String errorMessage,
            /** момент записи строки в базу — часами базы; только аудитору, в факте записи и в CSV его нет */
            @JsonProperty("stored_at") Instant storedAt
    ) implements UserActivityItemResponse {
    }

    /** Факт записи: ровно поля {@link UserActivityFacts#FIELDS} — без контекста, данных и служебных ключей. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"occurred_at", "event_type", "category", "action", "result", "status_code"})
    public record UserActivityFactResponse(
            @JsonProperty("occurred_at") Instant occurredAt,
            @JsonProperty("event_type") String eventType,
            String category,
            String action,
            String result,
            @JsonProperty("status_code") Integer statusCode
    ) implements UserActivityItemResponse {
    }

    /** Субъект журнала: логин — значение фильтра {@code user}, записанное имя — подпись в списке. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserActivityActorResponse(
            @JsonProperty("user_id") String userId,
            @JsonProperty("username_snapshot") String usernameSnapshot
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    /** {@code total}, {@code page} и {@code size} — только у страницы по номеру; у страницы по курсору их нет. */
    public record UserActivityPageResponse(
            /** у страницы с {@code masked} каждая строка — только факт записи */
            List<? extends UserActivityItemResponse> items,
            @JsonProperty("next_cursor") String nextCursor,
            Long total,
            Integer page,
            Integer size,
            /** true — строки без контекста и данных: их видит только аудитор */
            Boolean masked
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserActivitySummaryResponse(
            /** false — журнал не читается: счётчики за сутки и выключенные категории неизвестны и не выдаются */
            @JsonProperty("counts_available") boolean countsAvailable,
            @JsonProperty("total_24h") Long total24h,
            @JsonProperty("failed_logins_24h") Long failedLogins24h,
            @JsonProperty("disabled_categories") List<String> disabledCategories,
            @JsonProperty("failed_writes") long failedWrites,
            /** события, потерянные с момента запуска узла */
            @JsonProperty("lost_writes") long lostWrites,
            /** события, которые не дошли до очереди: собрать событие не удалось */
            @JsonProperty("dropped_writes") long droppedWrites,
            @JsonProperty("pending_writes") long pendingWrites,
            List<CategorySettingsResponse> categories
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CategorySettingsResponse(
            String key,
            Boolean enabled,
            @JsonProperty("retention_days") int retentionDays,
            @JsonProperty("enabled_overridden") boolean enabledOverridden,
            @JsonProperty("retention_overridden") boolean retentionOverridden,
            @JsonProperty("default_enabled") boolean defaultEnabled,
            @JsonProperty("default_retention_days") int defaultRetentionDays,
            @JsonProperty("capture_available") boolean captureAvailable,
            @JsonProperty("mandatory") boolean mandatory
    ) {
    }

    public record UpdateCategoryRequest(
            Boolean enabled,
            @JsonProperty("retention_days") Integer retentionDays
    ) {
    }
}
