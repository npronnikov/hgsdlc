package ru.hgd.sdlc.adapters.http.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;

import static org.assertj.core.api.Assertions.assertThat;

/** Отказ межсетевого экрана отвечает в общем конверте ошибок API, не раскрывая правило экрана. */
class ApiRequestRejectedHandlerTest {

    @Test
    void rejectionIsAnsweredInTheApiErrorEnvelope() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new ApiRequestRejectedHandler(new ObjectMapper().findAndRegisterModules()).handle(null, response,
                new RequestRejectedException("The request was rejected because the URL contained a potentially malicious String"));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString())
                .contains("\"status\":\"error\"")
                .contains("\"code\":\"request_rejected\"")
                .contains("\"message\":\"The request was rejected\"")
                .doesNotContain("potentially malicious");
    }

    @Test
    void committedResponseIsLeftAlone() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.flushBuffer();

        new ApiRequestRejectedHandler(new ObjectMapper().findAndRegisterModules()).handle(null, response, new RequestRejectedException("x"));

        assertThat(response.getStatus()).isEqualTo(200);
    }
}
