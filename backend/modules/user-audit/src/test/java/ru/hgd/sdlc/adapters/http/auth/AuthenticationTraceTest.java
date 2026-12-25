package ru.hgd.sdlc.adapters.http.auth;

import ru.hgd.sdlc.adapters.http.auth.AuthenticationTrace;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuthenticationTraceTest {

    @Test
    void methodAndSessionAreReadBackFromTheRequestAttributes() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        UUID session = UUID.randomUUID();

        AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY, null);
        assertThat(AuthenticationTrace.method(request)).isEqualTo("api_key");
        assertThat(AuthenticationTrace.sessionId(request)).isNull();

        AuthenticationTrace.mark(request, AuthenticationTrace.SESSION, session);
        assertThat(AuthenticationTrace.method(request)).isEqualTo("session");
        assertThat(AuthenticationTrace.sessionId(request)).isEqualTo(session.toString());
    }

    @Test
    void requestWithoutTraceHasNeither() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThat(AuthenticationTrace.method(request)).isNull();
        assertThat(AuthenticationTrace.sessionId(request)).isNull();
    }
}
