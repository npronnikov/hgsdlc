package ru.hgd.sdlc.useractivity;

import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Потоковый ответ в MockMvc без гонки с фильтрами безопасности.
 *
 * <p>Spring Security пишет заголовки безопасности дважды: когда ответ фиксируется — это делает нить
 * потокового тела, — и когда нить запроса выходит из цепочки фильтров. Короткое тело фиксирует ответ сразу
 * после возврата контроллера, и в {@code MockHttpServletResponse} обе нити пишут в одну карту заголовков,
 * которая к одновременной записи не готова: под нагрузкой тест падает с {@code ConcurrentModificationException}
 * в {@code setHeader}. Это гонка тестовой обвязки, не приложения.
 *
 * <p>Исполнитель асинхронной работы контроллеров получает прозрачную обёртку: тело помеченного запроса
 * не стартует, пока нить запроса не вышла из цепочки фильтров, — его запускает тест ({@link #write}).
 * Прочие запросы исполняются как прежде.
 */
final class StreamingResponses {

    /** Одна обёртка на контекст: адаптер — бин контекста, тесты одного контекста идут по очереди. */
    private static StreamingResponses installed;

    private final RequestMappingHandlerAdapter handlerAdapter;
    private final BodyOnCommand executor;

    private StreamingResponses(RequestMappingHandlerAdapter handlerAdapter, AsyncTaskExecutor applicationTaskExecutor) {
        this.handlerAdapter = handlerAdapter;
        this.executor = new BodyOnCommand(applicationTaskExecutor);
        handlerAdapter.setTaskExecutor(executor);
    }

    static synchronized StreamingResponses install(RequestMappingHandlerAdapter handlerAdapter,
                                                    AsyncTaskExecutor applicationTaskExecutor) {
        if (installed == null || installed.handlerAdapter != handlerAdapter) {
            installed = new StreamingResponses(handlerAdapter, applicationTaskExecutor);
        }
        return installed;
    }

    /** Запрос, ответ которого — потоковое тело: контроллер вернул его, но тело ещё не писало. */
    MvcResult open(MockMvc mockMvc, RequestBuilder request, ResultMatcher... matchers) throws Exception {
        executor.deferNext = true;
        try {
            ResultActions actions = mockMvc.perform(request);
            for (ResultMatcher matcher : matchers) {
                matcher.match(actions.andReturn());
            }
            return actions.andExpect(request().asyncStarted()).andReturn();
        } finally {
            executor.deferNext = false;
        }
    }

    /** Пишет тело ответа отдельной нитью и завершает асинхронный цикл запроса, как настоящий контейнер. */
    void write(MockMvc mockMvc, MvcResult opened) throws Exception {
        FutureTask<?> body = executor.takeQueued();
        assertThat(body).as("the controller returned a streaming body").isNotNull();
        Thread thread = new Thread(body::run, "streaming-body");
        thread.start();
        body.get(30, TimeUnit.SECONDS);
        mockMvc.perform(asyncDispatch(opened)).andExpect(status().isOk());
    }

    /** Исполнитель контроллеров: тело помеченного запроса ждёт команды теста, остальное — как прежде. */
    private static final class BodyOnCommand implements AsyncTaskExecutor {

        private final AsyncTaskExecutor delegate;
        private boolean deferNext;
        private FutureTask<?> queued;

        BodyOnCommand(AsyncTaskExecutor delegate) {
            this.delegate = delegate;
        }

        FutureTask<?> takeQueued() {
            FutureTask<?> body = queued;
            queued = null;
            return body;
        }

        @Override
        public void execute(Runnable task) {
            if (!deferNext) {
                delegate.execute(task);
                return;
            }
            deferNext = false;
            queued = task instanceof FutureTask<?> future ? future : null;
        }
    }
}
