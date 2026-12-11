package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Границы объёма exchange-журнала: заголовки запроса/ответа и тела режутся по
 * своим капам — враждебный Jenkins не должен протащить мегабайты через
 * заголовки (тела и так капились, заголовки — нет).
 */
class ExternalGateExchangeJournalTest {

    private static final int HEADERS_CAP = 16384;

    private ExternalGateExchangeRepository exchangeRepository;
    private ExternalGateExchangeJournal journal;
    private final UUID executionId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        exchangeRepository = mock(ExternalGateExchangeRepository.class);
        when(exchangeRepository.findDuplicate(any(), any(), any())).thenReturn(Optional.empty());
        when(exchangeRepository.findMaxSequenceNo(any())).thenReturn(0);
        when(exchangeRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(exchangeRepository.findFirstByExecutionId(any())).thenReturn(Optional.empty());
        when(exchangeRepository.findByExecutionIdOrderBySequenceNoDesc(any())).thenReturn(List.of());
        var executions = mock(ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository.class);
        when(executions.findByIdForUpdate(executionId)).thenReturn(Optional.of(
                ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity.builder().id(executionId)
                        .status(ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.WAITING).build()));
        journal = new ExternalGateExchangeJournal(executions, exchangeRepository,
                new ObjectMapper(), new ExternalGateProperties());
    }

    @Test
    void oversizedHeadersAndBodyAreCappedInJournal() {
        journal.appendExchange(new ExternalGateExchangeJournal.AppendExchangeRequest(
                executionId,
                ExternalGateExchangeDirection.OUTBOUND,
                "TRIGGER",
                null,
                "POST",
                "http://jenkins/job/x/buildWithParameters",
                Map.of("X-Monster-Cookie", "a".repeat(200_000)),
                "HGSDLC_CALLBACK_TOKEN=secret&payload=" + "b".repeat(400_000),
                201,
                Map.of("Set-Cookie", "c".repeat(300_000)),
                "{\"ok\":true}",
                "ACCEPTED",
                null,
                12L));

        ArgumentCaptor<ExternalGateExchangeEntity> captor = ArgumentCaptor.forClass(ExternalGateExchangeEntity.class);
        org.mockito.Mockito.verify(exchangeRepository).save(captor.capture());
        ExternalGateExchangeEntity saved = captor.getValue();
        assertThat(saved.getRequestHeadersJson().length()).isLessThanOrEqualTo(HEADERS_CAP + 32);
        assertThat(saved.getRequestHeadersJson()).contains("…[truncated original_bytes=");
        assertThat(saved.getResponseHeadersJson().length()).isLessThanOrEqualTo(HEADERS_CAP + 32);
        assertThat(saved.getRequestBody().length()).isLessThanOrEqualTo(262144 + 32);
        // токен в теле при этом не survives за пределами маски
        assertThat(saved.getRequestBody()).doesNotContain("secret");
    }
}
