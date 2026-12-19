package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.in.GateConversationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.service.GateAskService;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerGateConversationConfigurationTest {
    @ParameterizedTest
    @CsvSource({"worker,3", "api,0", "standalone,0"})
    void registersConversationRoutesOnlyForTheWorkerRole(String role, int routeCount) {
        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("role", Map.of("hgsdlc.application.role", role)));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(AuthorizationService.class, () -> mock(AuthorizationService.class));
            context.registerBean(GateAssistantMutationAccess.class, () -> mock(GateAssistantMutationAccess.class));
            var asks = mock(GateAskService.class);
            context.getBeanFactory().registerSingleton("gateAskService", asks);
            context.registerBean(ExecutionGateInstanceRepository.class, () -> mock(ExecutionGateInstanceRepository.class));
            context.registerBean(RunWorkerQueueRepository.class, () -> mock(RunWorkerQueueRepository.class));
            new AnnotatedBeanDefinitionReader(context)
                    .register(MvcConfiguration.class, WorkerGateConversationConfiguration.class);
            context.refresh();

            var mappings = context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods();
            assertThat(mappings.values())
                    .filteredOn(mapping -> mapping.getBeanType() == WorkerGateConversationController.class)
                    .hasSize(routeCount);
            if (routeCount == 0) {
                assertThat(context.getBeansOfType(GateConversationUseCase.class)).isEmpty();
            } else {
                assertThat(context.getBeansOfType(GateConversationUseCase.class)).containsOnlyKeys("workerGateConversation");
                var gateId = UUID.randomUUID();
                var state = new GateChatModelStateResult(List.of(), "model", List.of(), "session");
                when(asks.getChatModelState(gateId, "session")).thenReturn(state);
                assertThat(context.getBean(GateConversationUseCase.class).getGateChatModelState(gateId, "session"))
                        .isSameAs(state);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcConfiguration {
    }
}
