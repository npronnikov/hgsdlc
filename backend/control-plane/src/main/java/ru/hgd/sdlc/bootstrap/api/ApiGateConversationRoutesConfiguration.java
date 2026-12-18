package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.GateConversationController;
import ru.hgd.sdlc.bootstrap.ApiAuthConfiguration;

@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import(GateConversationController.class)
public class ApiGateConversationRoutesConfiguration {
}
