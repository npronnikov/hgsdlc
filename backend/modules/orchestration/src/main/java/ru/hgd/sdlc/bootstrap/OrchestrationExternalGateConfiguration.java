package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExchangeRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.RunExternalGateBindingRepositoryImpl;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;

@Import({ExternalGateCallbackService.class, ExternalGateExchangeJournal.class,
        ExternalGateExecutionRepositoryImpl.class, ExternalGateExchangeRepositoryImpl.class,
        ExternalGateCallbackRepositoryImpl.class, OwnedExternalGateCallbackRepositoryImpl.class,
        RunExternalGateBindingRepositoryImpl.class})
public class OrchestrationExternalGateConfiguration {
}
