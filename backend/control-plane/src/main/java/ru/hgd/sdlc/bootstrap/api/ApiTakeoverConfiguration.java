package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.TakeoverController;
import ru.hgd.sdlc.application.execution.service.TakeoverReplyRecovery;
import ru.hgd.sdlc.bootstrap.ApiAuthConfiguration;

@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({TakeoverController.class, TakeoverReplyRecovery.class})
public class ApiTakeoverConfiguration {
}
