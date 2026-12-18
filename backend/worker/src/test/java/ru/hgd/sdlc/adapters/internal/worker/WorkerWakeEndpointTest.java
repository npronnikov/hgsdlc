package ru.hgd.sdlc.adapters.internal.worker;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.function.RouterFunction;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;

import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkerWakeEndpointTest {
    @Test
    void validSignalUsesTheDispatcherAndReportsAStaleIncarnation() throws Exception {
        var dispatcher = mock(OwnedRunDispatcher.class);
        var runId = UUID.randomUUID();
        var current = new Identity("dc1/hgsdlc/worker-0", UUID.randomUUID());
        var stale = new Identity(current.workerId(), UUID.randomUUID());
        when(dispatcher.wake(current, runId)).thenReturn(true);

        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            new AnnotatedBeanDefinitionReader(context).register(TestMvcConfig.class);
            context.registerBean("wakeRoute", RouterFunction.class,
                    () -> new WorkerWakeEndpoint(dispatcher, mock(AuthorizationViews.class), true).routes());
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            String path = "/internal/worker/runs/" + runId + "/wake";

            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json(current)))
                    .andExpect(status().isAccepted());
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json(stale)))
                    .andExpect(status().isConflict());
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{"))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/internal/worker/runs/invalid/wake").contentType(MediaType.APPLICATION_JSON)
                            .content(json(current)))
                    .andExpect(status().isBadRequest());

            verify(dispatcher).wake(current, runId);
            verify(dispatcher).wake(stale, runId);
            verifyNoMoreInteractions(dispatcher);
        }
    }

    private String json(Identity identity) {
        return """
                {"worker_id":"%s","incarnation_id":"%s"}
                """.formatted(identity.workerId(), identity.incarnationId());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class TestMvcConfig {}
}
