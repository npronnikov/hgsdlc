package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpProtocolConfiguration;
import ru.hgd.sdlc.adapters.rest.auth.JsonAuthErrorHandler;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(properties = {
        "hgsdlc.application.role=worker", "hgsdlc.worker.enabled=true",
        "hgsdlc.worker.local-control-enabled=true", "server.forward-headers-strategy=none",
        "runtime.worker.shutdown-drain-timeout=8s"
})
@ContextConfiguration(classes = {WorkerDrainConfiguration.class, WorkerHttpProtocolConfiguration.class,
        WorkerDrainConfigurationTest.Errors.class})
class WorkerDrainConfigurationTest {
    private static final String PATH = "/internal/worker/control/drain";
    private static final String VERSION_HEADER = "X-HGSDLC-Worker-Protocol-Version";

    @Autowired MockMvc mvc;
    @MockBean WorkerRuntimeLifecycle lifecycle;

    @Test
    void acceptsLoopbackControlWithoutABearerAndUsesConfiguredBudget() throws Exception {
        when(lifecycle.beginDrain(Duration.ofSeconds(8))).thenReturn(true);
        mvc.perform(post(PATH).with(request -> {
            request.setRemoteAddr("127.0.0.1");
            request.setLocalAddr("127.0.0.1");
            return request;
        })).andExpect(status().isNoContent());

        verify(lifecycle).beginDrain(Duration.ofSeconds(8));
    }

    @Test
    void rejectsAnUnsupportedProtocolBeforeBeginningDrain() throws Exception {
        mvc.perform(post(PATH).header(VERSION_HEADER, "2").with(request -> {
            request.setRemoteAddr("127.0.0.1");
            request.setLocalAddr("127.0.0.1");
            return request;
        })).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_WORKER_PROTOCOL_VERSION"));

        verify(lifecycle, never()).beginDrain(any());
    }

    @Test
    void returnsUnavailableWhenShutdownCouldNotConfirmWriterExit() throws Exception {
        mvc.perform(post(PATH).with(request -> {
            request.setRemoteAddr("127.0.0.1");
            request.setLocalAddr("127.0.0.1");
            return request;
        })).andExpect(status().isServiceUnavailable());
    }

    @Test
    void rejectsTrafficReceivedOnThePodInterfaceEvenWithForwardedHeaders() throws Exception {
        mvc.perform(post(PATH).header("X-Forwarded-For", "127.0.0.1").header(VERSION_HEADER, "2")
                .header("Forwarded", "for=127.0.0.1").with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setLocalAddr("10.244.0.10");
                    return request;
                })).andExpect(status().isUnauthorized());

        mvc.perform(post(PATH).header("X-Forwarded-For", "127.0.0.1")
                .with(request -> {
                    request.setRemoteAddr("10.244.0.11");
                    request.setLocalAddr("127.0.0.1");
                    return request;
                })).andExpect(status().isUnauthorized());

        verify(lifecycle, never()).beginDrain(any());
    }

    static class Errors {
        @Bean
        JsonAuthErrorHandler jsonAuthErrorHandler(ObjectMapper mapper) {
            return new JsonAuthErrorHandler(mapper);
        }
    }
}
