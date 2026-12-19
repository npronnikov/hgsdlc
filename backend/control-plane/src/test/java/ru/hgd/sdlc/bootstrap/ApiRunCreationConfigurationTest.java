package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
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
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateResponse;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.RunCreationUseCase;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiRunCreationConfigurationTest {
    @Test
    void publicRunRouteRegistersIdempotencyAndDelegatesToCoreOnTheApiClasspath() throws Exception {
        var projectId = UUID.randomUUID();
        var runId = UUID.randomUUID();
        var actor = User.builder().id(UUID.randomUUID()).createdAt(Instant.parse("2026-01-01T10:00:00Z"))
                .username("operator").enabled(true).build();
        var users = mock(UserIdentityQueries.class);
        when(users.findById(actor.getId())).thenReturn(Optional.of(actor));
        var authorization = mock(AuthorizationService.class);
        var creation = mock(RunCreationUseCase.class);
        var mapper = new ObjectMapper();
        when(creation.<RunCreateResponse>createWithViewReceipt(any(), eq(projectId), same(actor), any(), any(), any()))
                .thenAnswer(call -> {
                    OperationGateway.Request<RunCreateResponse> receipt = call.getArgument(0);
                    assertThat(receipt.key()).isEqualTo("launch-1");
                    assertThat(receipt.scope()).isEqualTo("runs.create");
                    assertThat(receipt.hash()).matches("[0-9a-f]{64}");
                    assertThat(receipt.actorUserId()).isEqualTo(actor.getId());
                    assertThat(receipt.actorCreatedAt()).isEqualTo(actor.getCreatedAt());
                    assertThat(receipt.legacySuccessStatus()).isNull();
                    call.<Runnable>getArgument(3).run();
                    Supplier<CreateRunCommand> prepare = call.getArgument(4);
                    var command = prepare.get();
                    assertThat(command.launchSource()).isEqualTo("flow_debugger");
                    assertThat(command.expectedDraftResourceVersion()).isEqualTo(9L);
                    Function<RunView, RunCreateResponse> response = call.getArgument(5);
                    return response.apply(RuntimeViewMapper.run(RunEntity.builder().id(runId).status(RunStatus.QUEUED)
                            .flowCanonicalName(command.flowCanonicalName()).build()));
                });
        String body = """
                {"project_id":"%s","flow_canonical_name":"flow@1.0","feature_request":"Run a check",
                 "debug_mode":true,"expected_draft_resource_version":9}
                """.formatted(projectId);

        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("role", Map.of("hgsdlc.application.role", "api")));
            context.registerBean(ObjectMapper.class, () -> mapper);
            context.registerBean(AuthorizationService.class, () -> authorization);
            context.registerBean(UserIdentityQueries.class, () -> users);
            context.registerBean(RunCreationUseCase.class, () -> creation);
            context.registerBean(IdempotencyService.class, () -> new IdempotencyService(mapper));
            new AnnotatedBeanDefinitionReader(context).register(MvcConfiguration.class,
                    ApiRunCreationConfiguration.class, ApiResponseBodyAdvice.class, GlobalExceptionHandler.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(actor, null, List.of()));

            mvc.perform(post("/api/runs").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.message").value("Idempotency-Key is required"));
            verifyNoInteractions(creation);
            mvc.perform(post("/api/runs").header("Idempotency-Key", "launch-1")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.run_id").value(runId.toString()));
            verify(authorization).requireLaunchFromRunConsole(projectId, actor);
            when(users.findById(actor.getId())).thenReturn(Optional.empty());
            mvc.perform(post("/api/runs").header("Idempotency-Key", "launch-1")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isForbidden());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class MvcConfiguration implements WebMvcConfigurer {
        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(new AuthenticationPrincipalArgumentResolver());
        }
    }
}
