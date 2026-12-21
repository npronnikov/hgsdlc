package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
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
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import ru.hgd.sdlc.adapters.rest.runtime.RunCancellationController;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityDecisionBodyAdvice;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityEntityChanges;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;
import ru.hgd.sdlc.application.execution.support.DebugPublishStopGuard;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiRunCancellationConfigurationTest {
    @Test
    void cancelCarriesTheCommentOfTheBodyToTheStopAndWorksWithoutABody() throws Exception {
        var projectId = UUID.randomUUID();
        var runId = UUID.randomUUID();
        var actor = User.builder().username("operator").build();
        var authorization = mock(AuthorizationService.class);
        var stops = mock(OwnedRunStopService.class);
        List<String> comments = new ArrayList<>();
        when(stops.requestStop(eq(runId), same(actor), any(), any())).thenAnswer(call -> {
            comments.add(call.getArgument(3));
            return RunEntity.builder().id(runId).projectId(projectId).status(RunStatus.COMPLETED).build();
        });
        when(authorization.resolveProjectTeamRef(projectId))
                .thenReturn(new AuthorizationService.ProjectTeamRef(projectId, "Team"));

        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(AuthorizationService.class, () -> authorization);
            context.registerBean(ExecutionRunReadUseCase.class, () -> mock(ExecutionRunReadUseCase.class));
            context.registerBean(RunFailureSnapshotAvailability.class, () -> mock(RunFailureSnapshotAvailability.class));
            context.registerBean(ExecutionCancelUseCase.class, () -> new ApiRunCancellationConfiguration()
                    .apiRunCancellation(stops, mock(DebugPublishStopGuard.class), mock(DebugContinuationGuard.class)));
            new AnnotatedBeanDefinitionReader(context).register(MvcConfiguration.class,
                    RunCancellationController.class, ApiResponseBodyAdvice.class, GlobalExceptionHandler.class,
                    ActivityDecisionBodyAdvice.class, ActivityEntityChanges.class);
            context.registerBean(ActivityEntityProjection.class, () -> mock(ActivityEntityProjection.class));
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(actor, null, List.of()));

            // запрос с комментарием: он доходит до остановки; в детали события его снимает advice
            mvc.perform(post("/api/runs/{runId}/cancel", runId)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"wrong branch\"}"))
                    .andExpect(status().isOk());
            assertThat(comments).containsExactly("wrong branch");

            // запрос прежнего клиента — без тела, в том числе с пустым телом и типом JSON — работает как раньше
            mvc.perform(post("/api/runs/{runId}/cancel", runId))
                    .andExpect(status().isOk());
            mvc.perform(post("/api/runs/{runId}/cancel", runId).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk());
            assertThat(comments).containsExactly("wrong branch", null, null);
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
