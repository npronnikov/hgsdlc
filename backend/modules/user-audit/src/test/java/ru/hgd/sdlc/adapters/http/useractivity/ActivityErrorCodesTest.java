package ru.hgd.sdlc.adapters.http.useractivity;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Код ошибки в журнале — машинный код, который клиент получает от общего обработчика исключений. */
class ActivityErrorCodesTest {

    @ParameterizedTest
    @MethodSource("failures")
    void commonFailuresCarryTheStableCodeTheClientGets(Throwable failure, int status, String expected) {
        assertThat(ActivityErrorCodes.of(failure, status)).isEqualTo(expected);
    }

    static Stream<Arguments> failures() {
        return Stream.of(
                Arguments.of(new ValidationException("x"), 400, "validation_error"),
                Arguments.of(new IllegalArgumentException("x"), 400, "validation_error"),
                Arguments.of(new ConflictException("x"), 409, "conflict"),
                Arguments.of(new NotFoundException("x"), 404, "not_found"),
                Arguments.of(new RunWorkerUnavailableException("x"), 503, "run_worker_unavailable"),
                Arguments.of(new HttpMessageNotReadableException("x", new MockHttpInputMessage(new byte[0])), 400,
                        "validation_error"),
                Arguments.of(new IllegalStateException("x"), 500, "internal_error"),
                Arguments.of(null, 400, "http_400"),
                Arguments.of(null, 200, null));
    }

    @ParameterizedTest
    @MethodSource("domainFailures")
    void domainFailuresKeepTheirOwnCode(Throwable failure, String expected) {
        assertThat(ActivityErrorCodes.of(failure, 400)).isEqualTo(expected);
    }

    static Stream<Arguments> domainFailures() {
        return Stream.of(
                Arguments.of(RunModelException.catalogUnavailable(), "CODING_AGENT_MODEL_CATALOG_UNAVAILABLE"),
                Arguments.of(new AcpRuntimeException("ACP_ASSISTANT_BUSY", "busy", java.util.Map.of()),
                        "ACP_ASSISTANT_BUSY"));
    }
}
