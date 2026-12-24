package ru.hgd.sdlc.application.externalgate.port;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * SPI внешнего гейта: провайдер строит/разбирает протокольные запросы, ядро
 * централизованно выполняет HTTP, ведёт журнал, применяет redaction и роутит Flow.
 * Провайдер не мутирует Run и не выбирает target node.
 */
public interface ExternalGateProviderPort {

    String type();

    default String displayName() {
        return type();
    }

    /** Разбор и семантическая валидация командного YAML. Бросает ValidationException. */
    ProviderConfig parseAndValidate(String configYaml);

    /** Безопасный запрос проверки соединения (GET метаданных job). */
    ExternalGateHttpRequest buildTestConnectionRequest(ProviderConfig config, String secretValue);

    /** Запрос crumb-токена, если конкретная интеграция его требует; иначе empty. */
    Optional<ExternalGateHttpRequest> buildCrumbRequest(ProviderConfig config, String secretValue);

    /** Подстановка полученного crumb в trigger-запрос (no-op, если crumb не нужен). */
    ExternalGateHttpRequest applyCrumb(ProviderConfig config, ExternalGateHttpRequest request, ExternalGateHttpResponse crumbResponse);

    ExternalGateHttpRequest buildTriggerRequest(
            ProviderConfig config,
            String secretValue,
            TriggerContext context
    );

    TriggerOutcome parseTriggerResponse(ProviderConfig config, ExternalGateHttpResponse response);

    ExternalGateHttpRequest buildPollRequest(ProviderConfig config, ProviderExecutionState state, String secretValue);

    PollOutcome parsePollResponse(ProviderConfig config, ExternalGateHttpResponse response);

    /** Разбор inbound callback. ValidationException на невалидном payload. */
    CallbackOutcome parseCallback(ProviderConfig config, String body, String eventId);

    List<ExternalGateHttpRequest> buildEvidenceRequests(ProviderConfig config, TerminalResult terminal, String secretValue);

    /**
     * Второй проход evidence: провайдеры, которым нужны данные первого прохода
     * (gitlab узнаёт id упавшего job из списка jobs пайплайна, чтобы запросить
     * его artifact/trace), догружают уточняющие запросы. По умолчанию — пусто
     * (jenkins строит все URL заранее из buildUrl).
     */
    default List<ExternalGateHttpRequest> buildFollowUpEvidenceRequests(
            ProviderConfig config,
            TerminalResult terminal,
            Map<String, ExternalGateHttpResponse> firstPassEvidence,
            String secretValue
    ) {
        return List.of();
    }

    GateDecision buildDecision(ProviderConfig config, TerminalResult terminal, Map<String, ExternalGateHttpResponse> evidence);

    Optional<ExternalGateHttpRequest> buildCancelRequest(ProviderConfig config, ProviderExecutionState state, String secretValue);

    /** Маркер разобранного YAML-конфига провайдера: только специфика интеграции.
     *  Completion-параметры (mode/timeout/pollInterval) живут в сущности адаптера
     *  (БД), ядро передаёт их через TriggerContext и сервисы. */
    interface ProviderConfig {
        default List<RequestParameter> requestParameters() { return List.of(); }
    }

    enum GateOutcome {
        SUCCESS,
        REWORK
    }

    record ExternalGateHttpRequest(String method, String url, Map<String, String> headers, String body,
                                   List<RequestParameter> privateParameters) {
        public ExternalGateHttpRequest(String method, String url, Map<String, String> headers, String body) {
            this(method, url, headers, body, List.of());
        }
    }

    /** redirectPath хранит только путь фактически выполненного перехода, без query и учётных данных. */
    record ExternalGateHttpResponse(int statusCode, Map<String, String> headers, String body,
                                    String redirectPath, boolean followedSeeOther) {
        public ExternalGateHttpResponse(int statusCode, Map<String, String> headers, String body) {
            this(statusCode, headers, body, null, false);
        }
    }

    record TriggerContext(
            UUID gateId,
            ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode completionMode,
            String callbackUrl,
            RunContextParams runParams,
            List<RequestParameter> requestParameters
    ) {
        public TriggerContext(UUID gateId, ExternalGateCompletionMode mode, String callbackUrl, RunContextParams runParams) {
            this(gateId, mode, callbackUrl, runParams, List.of());
        }
    }

    /**
     * Контекст рана, который ядро подставляет в параметры триггера: внешняя
     * система обязана проверять именно изменения этого рана, а не дефолтную ветку.
     */
    record RunContextParams(UUID runId, String workBranch, Map<String, String> repoBranchesByAlias) {
    }

    record TriggerOutcome(boolean accepted, String queueUrl, String errorCode, String errorMessage) {
        public static TriggerOutcome error(String code, String message) {
            return new TriggerOutcome(false, null, code, message);
        }
    }

    sealed interface PollOutcome permits PollPending, PollTerminal {
    }

    /** Внешняя система ещё работает; phase/locator обновляются в execution. */
    record PollPending(String phase, String locator) implements PollOutcome {
    }

    record PollTerminal(TerminalResult terminal) implements PollOutcome {
    }

    record TerminalResult(
            GateOutcome outcome,
            String providerResult,
            Integer buildNumber,
            String buildUrl
    ) {
    }

    sealed interface CallbackOutcome permits CallbackTerminal, CallbackIgnored {
    }

    record CallbackTerminal(TerminalResult terminal) implements CallbackOutcome {
    }

    /** Не-терминальное событие (например, building=true): фиксируем и ждём дальше. */
    record CallbackIgnored(String reason) implements CallbackOutcome {
    }

    record GateDecision(
            GateOutcome outcome,
            String reasonCode,
            String reasonMessage,
            JsonNode reasonDetails
    ) {
    }

    record ProviderExecutionState(String phase, String locator) {
    }

    /**
     * Ошибка протокола при разборе ответа провайдера. retryable=true — временный
     * сбой (5xx), ядро повторит по расписанию; false — техническая ошибка гейта.
     */
    class ProtocolException extends RuntimeException {
        private final String code;
        private final boolean retryable;

        public ProtocolException(String code, String message, boolean retryable) {
            super(message);
            this.code = code;
            this.retryable = retryable;
        }

        public String code() {
            return code;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }
}
