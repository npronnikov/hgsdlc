package ru.hgd.sdlc.bootstrap.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.TakeoverController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTakeover;
import ru.hgd.sdlc.application.execution.service.RoutedTakeover;
import ru.hgd.sdlc.application.execution.service.TakeoverReplyRecovery;

@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
@Import({TakeoverController.class, TakeoverReplyRecovery.class})
public class ApiTakeoverConfiguration {
    @Bean
    RoutedTakeover routedTakeover(AuthorizationService authorization, RunOwnerTakeover owner, TakeoverReplyRecovery recovery) {
        return new RoutedTakeover(authorization, owner, recovery);
    }
}
