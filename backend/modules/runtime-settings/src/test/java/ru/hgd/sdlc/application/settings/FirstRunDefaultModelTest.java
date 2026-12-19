package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentCheckQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FirstRunDefaultModelTest {
    private final UUID checkId = UUID.randomUUID();
    private final SystemSetting revision = SystemSetting.builder().settingValue("1").build();

    @Mock private SystemSettingStore settings;
    @Mock private ObjectProvider<CodingAgentCheckQueries> checks;
    @Mock private CodingAgentCheckQueries check;

    @Test
    void rejectsIncompleteRequestBeforeLockingSettings() {
        var model = new FirstRunDefaultModel(settings, checks);

        assertThatThrownBy(() -> model.save(null, "model", "actor"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> model.save(checkId, null, "actor"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> model.save(checkId, " ", "actor"))
                .isInstanceOf(ValidationException.class);
        verifyNoInteractions(settings, checks, check);
    }

    @Test
    void absentCheckPortRejectsWithoutWritingSettings() {
        var model = new FirstRunDefaultModel(settings, checks);

        assertThatThrownBy(() -> model.save(checkId, "model", "actor"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("The saved agent configuration needs a successful check");
        var order = inOrder(settings, checks);
        order.verify(settings).lockExecutionRevision();
        order.verify(checks).getIfAvailable();
        verifyNoMoreInteractions(settings, checks, check);
    }

    @Test
    void unsuccessfulCheckRejectsWithoutWritingSettings() {
        when(checks.getIfAvailable()).thenReturn(check);
        var model = new FirstRunDefaultModel(settings, checks);

        assertThatThrownBy(() -> model.save(checkId, "model", "actor"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("The saved agent configuration needs a successful check");
        var order = inOrder(settings, checks, check);
        order.verify(settings).lockExecutionRevision();
        order.verify(checks).getIfAvailable();
        order.verify(check).isSuccessful(checkId);
        verifyNoMoreInteractions(settings, checks, check);
    }

    @Test
    void checkFailurePropagatesWithoutWritingSettings() {
        var failure = new IllegalStateException("catalog unavailable");
        when(checks.getIfAvailable()).thenReturn(check);
        when(check.isSuccessful(checkId)).thenThrow(failure);
        var model = new FirstRunDefaultModel(settings, checks);

        assertThatThrownBy(() -> model.save(checkId, "model", "actor")).isSameAs(failure);
        verify(settings).lockExecutionRevision();
        verifyNoMoreInteractions(settings);
    }

    @Test
    void successfulCheckSavesModelAndAdvancesLockedRevision() {
        when(settings.lockExecutionRevision()).thenReturn(revision);
        when(checks.getIfAvailable()).thenReturn(check);
        when(check.isSuccessful(checkId)).thenReturn(true);
        var model = new FirstRunDefaultModel(settings, checks);

        model.save(checkId, "model", "actor");

        var order = inOrder(settings, checks, check);
        order.verify(settings).lockExecutionRevision();
        order.verify(checks).getIfAvailable();
        order.verify(check).isSuccessful(checkId);
        order.verify(settings).updateDefaultCodingModel("model", "actor");
        order.verify(settings).advanceExecutionRevision(revision, "actor");
        verifyNoMoreInteractions(settings, checks, check);
    }
}
