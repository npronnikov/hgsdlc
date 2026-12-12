package ru.hgd.sdlc.adapters.internal.worker;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunCrashRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRunControlService;
import ru.hgd.sdlc.application.execution.service.OwnedRunManualRetry;
import ru.hgd.sdlc.application.execution.service.OwnedRunPublicationRetry;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunResumePolicy;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkerRunLifecycleControllerTest {
    @Test
    void continuationRequiresTheLocalIncarnationCurrentRunAndAllowedState() throws Exception {
        var owner = new Identity("worker", UUID.randomUUID());
        var runId = UUID.randomUUID();
        var work = new RunWork(runId, owner.workerId(), owner.incarnationId(), 5L, "next", null);
        var actor = mock(User.class);
        when(actor.getUsername()).thenReturn("operator");
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(owner);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var queue = mock(RunWorkerQueueRepository.class);
        var authorization = mock(AuthorizationService.class);
        var recovery = mock(OwnedRunCrashRecovery.class);
        var manualRetry = mock(OwnedRunManualRetry.class);
        var dispatcher = mock(OwnedRunDispatcher.class);
        var publication = mock(RunPublishService.class);
        var activities = new RunActivityRegistry();
        var beans = new StaticListableBeanFactory(Map.of("session", session, "dispatcher", dispatcher, "writers", activities));
        var access = new WorkerRunAccess(beans.getBeanProvider(WorkerRegistrationSession.class), queue,
                mock(ExecutionGateInstanceRepository.class));
        var controller = new WorkerRunLifecycleController(access, new WorkerRunControlService(new RunResumePolicy(authorization), beans.getBeanProvider(RunActivityRegistry.class),
                beans.getBeanProvider(OwnedRunDispatcher.class), recovery, manualRetry, new OwnedRunPublicationRetry(authorization, publication)));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        try {
            var resume = "/internal/worker/runs/" + runId + "/resume";
            var recover = "/internal/worker/runs/" + runId + "/recover";
            var retry = "/internal/worker/runs/" + runId + "/retry";
            String body = """
                    {"worker_id":"worker","incarnation_id":"%s","expected_run_version":%d}
                    """;
            when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(new OwnedRun(work, RunStatus.CREATED)));
            var stale = mvc.perform(post(resume).contentType(MediaType.APPLICATION_JSON)
                            .content(body.formatted(UUID.randomUUID(), 5)))
                    .andExpect(status().isServiceUnavailable()).andReturn().getResponse();
            assertThat(stale.getHeader("X-HGSDLC-Worker-Route")).isEqualTo("stale");
            mvc.perform(post(resume).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 4)))
                    .andExpect(status().isConflict());
            mvc.perform(post(recover).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isConflict());

            when(authorization.requireRunOperate(runId, actor)).thenReturn(
                    RunEntity.builder().id(runId).resourceVersion(5L).clearedAt(Instant.now()).build());
            mvc.perform(post(resume).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isConflict());
            mvc.perform(post(retry).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isConflict());
            verifyNoInteractions(recovery, manualRetry, dispatcher);

            when(authorization.requireRunOperate(runId, actor)).thenReturn(
                    RunEntity.builder().id(runId).resourceVersion(5L).build());
            when(dispatcher.wake(owner, runId)).thenReturn(true);
            mvc.perform(post(resume).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isNoContent());
            verify(dispatcher).wake(owner, runId);

            when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(new OwnedRun(work, RunStatus.CRASHED)));
            when(recovery.recover(work, actor, activities)).thenReturn(true);
            mvc.perform(post(recover).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isNoContent());
            verify(recovery).recover(work, actor, activities);

            when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(new OwnedRun(work, RunStatus.FAILED)));
            mvc.perform(post(retry).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 4)))
                    .andExpect(status().isConflict());
            verifyNoInteractions(manualRetry);
            mvc.perform(post(retry).contentType(MediaType.APPLICATION_JSON).content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isNoContent());
            verify(manualRetry).retry(work, actor);

            var retryPublish = "/internal/worker/runs/" + runId + "/retry-publish";
            when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(new OwnedRun(work, RunStatus.PUBLISH_FAILED)));
            mvc.perform(post(retryPublish).contentType(MediaType.APPLICATION_JSON)
                            .content(body.formatted(owner.incarnationId(), 4)))
                    .andExpect(status().isConflict());
            doThrow(new ForbiddenException("Run operation is forbidden")).when(authorization).requireRunOperate(runId, actor);
            mvc.perform(post(retryPublish).contentType(MediaType.APPLICATION_JSON)
                            .content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(publication);
            doReturn(RunEntity.builder().id(runId).resourceVersion(5L).build()).when(authorization).requireRunOperate(runId, actor);
            mvc.perform(post(retryPublish).contentType(MediaType.APPLICATION_JSON)
                            .content(body.formatted(owner.incarnationId(), 5)))
                    .andExpect(status().isNoContent());
            verify(publication).retryOwnedPublish(work, "operator");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
