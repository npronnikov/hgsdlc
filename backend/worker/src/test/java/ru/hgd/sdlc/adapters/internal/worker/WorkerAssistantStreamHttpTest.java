package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.in.AssistantContexts;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalText;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.bootstrap.WorkerAssistantExecutionConfiguration;
import ru.hgd.sdlc.domain.auth.User;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class WorkerAssistantStreamHttpTest {
    @Test
    void runsAndPersistsAnAsyncTurnUnderTheAddressedWorkerIdentity() throws Exception {
        var mapper = new ObjectMapper();
        var user = User.builder().id(UUID.randomUUID()).build();
        var conversation = UUID.randomUUID();
        var worker = new Identity("assistant-owner", UUID.randomUUID());
        var access = mock(AssistantConversationAccess.class);
        var history = mock(AssistantTurnHistory.class);
        var acp = mock(AssistantAcpPort.class);
        when(acp.tryAcquireUserTurn(user.getId().toString())).thenReturn(true);
        when(acp.acquire(conversation.toString())).thenReturn(new TurnContext(null, true));
        when(history.buildPrompt(eq(conversation), eq(user), any(ChatContext.class), isNull()))
                .thenReturn("Composed prompt");
        when(acp.askStreaming(eq(conversation.toString()), eq("Composed prompt"), isNull(), any()))
                .thenAnswer(call -> {
                    call.<AcpTurnListener>getArgument(3).onMessage("Assistant reply");
                    return "end_turn";
                });

        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("role", Map.of("hgsdlc.application.role", "worker")));
            context.registerBean(AssistantConversationAccess.class, () -> access);
            context.registerBean(AssistantContexts.class, () -> mock(AssistantContexts.class));
            context.registerBean(AssistantTurnHistory.class, () -> history);
            context.registerBean(AssistantAcpPort.class, () -> acp);
            context.registerBean(AssistantProposalText.class, () -> text -> text);
            context.registerBean(AuthorizationService.class, () -> mock(AuthorizationService.class));
            context.registerBean(AssistantNdjson.class, () -> new AssistantNdjson(mapper));
            new AnnotatedBeanDefinitionReader(context)
                    .register(MvcConfiguration.class, WorkerAssistantExecutionConfiguration.class,
                            WorkerAssistantConversationController.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
            try {
                var pending = mvc.perform(post(WorkerAssistantConversationRequest.PATH + "stream", conversation)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "workerId", worker.workerId(), "incarnationId", worker.incarnationId(),
                                "idempotencyKey", "async-turn", "context", Map.of("message", "Hello")))))
                        .andReturn();
                assertThat(pending.getRequest().isAsyncStarted()).isTrue();
                var response = mvc.perform(asyncDispatch(pending)).andReturn().getResponse();
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_NDJSON_VALUE);
                var events = new ArrayList<String>();
                for (String line : response.getContentAsString().split("\n")) {
                    events.add(mapper.readTree(line).path("type").asText());
                }
                assertThat(events).containsExactly("message", "done");
                assertThat(response.getContentAsString()).contains("Assistant reply");
                verify(access, times(2)).requireLocal(eq(conversation), eq(user), eq(new OwnerIdentity(worker.workerId(), worker.incarnationId())), any(ChatContext.class));
                verify(history).persistOwnedUserMessage(conversation, user.getId(), "Hello", "async-turn");
                verify(history).saveAgentReply(conversation, "Assistant reply", false, "async-turn");
                verify(acp).releaseUserTurn(user.getId().toString());
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcConfiguration implements WebMvcConfigurer {
        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(new AuthenticationPrincipalArgumentResolver());
        }
    }
}
