package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ComponentAvailabilityTracker.ComponentKind;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class IntegrationCallRecorderTest {

    private static final UUID RUN_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PROJECT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ComponentAvailabilityTracker availability = mock(DefaultComponentAvailabilityTracker.class);
    private final IntegrationCallRecorder calls = new DefaultIntegrationCallRecorder(recorder);

    private IntegrationCallRecorder tracking() {
        ReflectionTestUtils.setField(calls, "availability", availability);
        return calls;
    }

    @Test
    void transportFailureAndServerErrorAreUnavailability() {
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("transport_error")).isTrue();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("delivery_unknown")).isTrue();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("http_500")).isTrue();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("http_503")).isTrue();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("http_504")).isTrue();
        // ответ компонента — доступность, даже если это отказ по делу
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("http_404")).isFalse();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("http_422")).isFalse();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("rejected")).isFalse();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass("ok")).isFalse();
        assertThat(DefaultIntegrationCallRecorder.unavailabilityClass(null)).isFalse();
    }

    @Test
    void webhookTransportFailureFeedsTheTrackerWithoutChangingTheJournalEvent() {
        tracking().call("webhook", "release-hook", RUN_ID, PROJECT_ID, false, "transport_error", "Connection refused");

        verify(availability).failed(ComponentKind.WEBHOOK_TARGET, "release-hook", PROJECT_ID, "transport_error",
                "Connection refused");
        UserActivityRecord event = recorded();
        assertThat(event.getType()).isEqualTo(UserActivityType.INTEGRATION_CALL);
        assertThat(event.getAction()).isEqualTo("integration.webhook");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("transport_error");
    }

    @Test
    void serverErrorOfTheScmProviderFeedsTheTracker() {
        tracking().call("scm", "gitlab", RUN_ID, PROJECT_ID, false, "http_502", "HTTP 502");

        verify(availability).failed(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT_ID, "http_502", "HTTP 502");
    }

    @Test
    void rejectedAnswerMeansTheComponentAnswers() {
        tracking().call("scm", "gitlab", RUN_ID, PROJECT_ID, false, "http_400", "HTTP 400");
        tracking().call("webhook", "release-hook", RUN_ID, PROJECT_ID, false, "http_404", "HTTP 404");

        verify(availability).succeeded(ComponentKind.SCM_PROVIDER, "gitlab", PROJECT_ID);
        verify(availability).succeeded(ComponentKind.WEBHOOK_TARGET, "release-hook", PROJECT_ID);
        verify(availability, never()).failed(any(), any(), any(), any(), any());
    }

    @Test
    void acceptedCallMeansTheComponentAnswers() {
        tracking().call("external_gate", "jenkins-build", null, null, true, "ok", null);

        // вызов вне запуска не знает проекта
        verify(availability).succeeded(ComponentKind.EXTERNAL_GATE_ADAPTER, "jenkins-build", null);
    }

    @Test
    void callOfAnUntrackedSystemIsNotTracked() {
        tracking().call("chat", "notify-bot", RUN_ID, PROJECT_ID, false, "transport_error", "timeout");

        verifyNoInteractions(availability);
        recorded();
    }

    @Test
    void trackerFailureNeverTouchesTheIntegrationEvent() {
        ReflectionTestUtils.setField(calls, "availability", availability);
        org.mockito.Mockito.doThrow(new IllegalStateException("tracker down"))
                .when(availability).failed(any(), any(), any(), any(), any());

        tracking().call("webhook", "release-hook", RUN_ID, PROJECT_ID, false, "transport_error", "Connection refused");

        recorded();
    }

    @Test
    void withoutTheTrackerTheCallIsStillJournaled() {
        calls.call("webhook", "release-hook", RUN_ID, PROJECT_ID, false, "transport_error", "Connection refused");

        verifyNoInteractions(availability);
        assertThat(recorded().getErrorMessage()).isEqualTo("Connection refused");
    }

    @Test
    void secretCrossingTheColumnBoundaryIsMaskedInTheEvent() {
        // секрет начинается до границы колонки и заканчивается после неё
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ2aWN0aW0ifQ.SIGNATURECANARY";
        String message = "upstream said: " + "x".repeat(468) + " " + jwt + " end";
        tracking().call("webhook", "release-hook", RUN_ID, PROJECT_ID, false, "http_502", message);

        // запись точки захвата и трекер получают полный текст: маскирует и усекает фабрика события
        assertThat(recorded().getErrorMessage()).isEqualTo(message);
        verify(availability).failed(ComponentKind.WEBHOOK_TARGET, "release-hook", PROJECT_ID, "http_502", message);
        UserActivityEventEntity event = UserActivityEventFactory.create(recorded(), null,
                new DefaultActivityDetailsSanitizer(new ObjectMapper()), Instant.EPOCH, "node-1");
        assertThat(event.getErrorMessage()).hasSize(500).contains("[REDACTED:jwt]").doesNotContain("eyJhbGciOiJIUzI1");
    }

    private UserActivityRecord recorded() {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(captor.capture());
        return captor.getValue();
    }
}
