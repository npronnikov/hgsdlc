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
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.in.GateConversationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerGateConversationConfigurationTest {
    @ParameterizedTest
    @CsvSource({"worker,4", "api,0", "standalone,0"})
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
                var conversation = context.getBean(GateConversationUseCase.class);
                var runId = UUID.randomUUID();
                var gateId = UUID.randomUUID();
                var actor = mock(User.class);
                var state = new GateChatModelStateResult(List.of(), "model");
                when(asks.getChatModelState(runId, gateId, actor)).thenReturn(state);
                assertThat(conversation.getGateChatModelState(runId, gateId, null, actor)).isSameAs(state);
                var command = new GateAskCommand("Explain", "+change", null, null, null);
                var preview = new GatePromptPreview("Gate preview");
                when(asks.preview(runId, gateId, command, actor)).thenReturn(preview);
                assertThat(conversation.preview(runId, gateId, command, null, actor)).isSameAs(preview);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcConfiguration {
    }
}
