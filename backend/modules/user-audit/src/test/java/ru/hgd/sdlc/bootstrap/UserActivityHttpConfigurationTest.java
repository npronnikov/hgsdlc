package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.http.ResponseFacts;

import java.util.AbstractCollection;
import java.util.Collection;
import java.util.Iterator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

// сбой фактов ответа остаётся в журнале приложения: ответ клиенту уходит тем же
@ExtendWith(OutputCaptureExtension.class)
class UserActivityHttpConfigurationTest {

    /** Список, из которого факт ответа собрать нельзя: любое обращение к нему падает. */
    private static final Collection<Object> UNREADABLE = new AbstractCollection<>() {
        @Override
        public int size() {
            throw new IllegalStateException("boom");
        }

        @Override
        public Iterator<Object> iterator() {
            throw new IllegalStateException("boom");
        }
    };

    @Test
    void failedResponseFactsStayInTheApplicationLogAndNeverReachTheResponse(CapturedOutput output) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/runs");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/runs");

        assertThatCode(() -> new UserActivityHttpConfiguration().responseFacts().capture(request, UNREADABLE))
                .doesNotThrowAnyException();

        // отказ назван методом и шаблоном маршрута: в самом адресе запроса бывает токен, в тексте сбоя — значение
        assertThat(output).contains("user_activity_response_facts_failed method=GET route=/api/runs")
                .doesNotContain("boom");
    }
}
