package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.model.UserActivityPage;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySummary;
import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Журнал действий в wire-формате. Отсутствующие поля (IP, User-Agent, детали) не выдаются вовсе. */
@Component
public class UserActivityRestMapper {

    private final ObjectMapper objectMapper;

    public UserActivityRestMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public UserActivityPageResponse toPageResponse(UserActivityPage page) {
        List<UserActivityEventResponse> items = page.items().stream()
                .map(this::toEventResponse)
                .toList();
        return new UserActivityPageResponse(items, page.nextCursor());
    }

    public UserActivitySummaryResponse toSummaryResponse(UserActivitySummary summary) {
        List<CategorySettingsResponse> categories = summary.categories().stream()
                .map(this::toCategoryResponse)
                .toList();
        return new UserActivitySummaryResponse(summary.countsAvailable(), summary.total24h(), summary.failedLogins24h(),
                summary.scheduled24h(), summary.disabledCategories(), summary.failedWrites(),
                summary.lostWrites(), summary.pendingWrites(), categories);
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
                event.getErrorMessage()
        );
    }

    /** Итог сверки цепочки; {@code intact} верен, только если проверка применима к хранилищу. */
    public IntegrityResponse toIntegrityResponse(UserActivityIntegrityReport report) {
        return new IntegrityResponse(
                report.applicable(),
                report.algorithm(),
                report.intact(),
                report.verifiedRows(),
                report.fromSeq(),
                report.untilSeq(),
                report.removedRows(),
                report.unchainedRows(),
                report.problemCount(),
                report.problems().stream()
                        .map(problem -> new IntegrityProblemResponse(problem.seq(), problem.kind(), problem.detail()))
                        .toList(),
                report.checkedAt()
        );
    }

    public CategorySettingsResponse toCategoryResponse(CategorySettings settings) {
        return new CategorySettingsResponse(
                settings.category().key(),
                settings.enabled() ? Boolean.TRUE : Boolean.FALSE,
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
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null;
        }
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
            @JsonProperty("error_message") String errorMessage
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IntegrityResponse(
            /** false — площадка пишет в топик, локальной цепочки нет */
            boolean applicable,
            /** hmac_sha256 — строки хешированы ключом; sha256 — без ключа */
            String algorithm,
            boolean intact,
            /** сколько строк цепочки сверено с содержимым */
            @JsonProperty("verified_rows") long verifiedRows,
            @JsonProperty("from_seq") Long fromSeq,
            @JsonProperty("until_seq") Long untilSeq,
            /** сколько строк цепочки удалено очисткой и закрыто отметками */
            @JsonProperty("removed_rows") long removedRows,
            /** строки без хеша — записаны до появления цепочки или экземпляром без неё; строка без хеша после начала цепочки — нарушение unhashed */
            @JsonProperty("unchained_rows") long unchainedRows,
            @JsonProperty("problem_count") long problemCount,
            /** первые нарушения; общее число — в problem_count */
            List<IntegrityProblemResponse> problems,
            @JsonProperty("checked_at") Instant checkedAt
    ) {
    }

    public record IntegrityProblemResponse(
            long seq,
            /** modified, link, marker, unverifiable, head, truncated, unhashed или unkeyed */
            String kind,
            String detail
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserActivityPageResponse(
            List<UserActivityEventResponse> items,
            @JsonProperty("next_cursor") String nextCursor
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserActivitySummaryResponse(
            /** false — журнал не читается: счётчики за сутки и выключенные категории неизвестны и не выдаются */
            @JsonProperty("counts_available") boolean countsAvailable,
            @JsonProperty("total_24h") Long total24h,
            @JsonProperty("failed_logins_24h") Long failedLogins24h,
            @JsonProperty("scheduled_24h") Long scheduled24h,
            @JsonProperty("disabled_categories") List<String> disabledCategories,
            @JsonProperty("failed_writes") long failedWrites,
            /** события, потерянные с момента запуска узла */
            @JsonProperty("lost_writes") long lostWrites,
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
