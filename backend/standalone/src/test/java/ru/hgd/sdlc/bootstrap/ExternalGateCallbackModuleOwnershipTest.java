package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExchangeRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateCallbackController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCallbackEntity;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalGateCallbackModuleOwnershipTest {
    @Test
    void apiOwnsPublicCallbackRoutes() {
        assertInModule(RunWorkspaceReadController.class, ExternalGateCallbackController.class);
    }

    @Test
    void orchestrationOwnsAdmissionAndDurableCallbackStorage() {
        assertInModule(ExternalGateCallbackEntity.class, ExternalGateCallbackService.class,
                ExternalGateExchangeJournal.class, ExternalGateExchangeRepositoryImpl.class,
                OwnedExternalGateCallbackRepositoryImpl.class);
    }

    private static void assertInModule(Class<?> anchor, Class<?>... components) {
        var location = anchor.getProtectionDomain().getCodeSource().getLocation();
        for (var component : components) {
            assertThat(component.getProtectionDomain().getCodeSource().getLocation())
                    .as("module containing %s", component.getName())
                    .isEqualTo(location);
        }
    }
}
