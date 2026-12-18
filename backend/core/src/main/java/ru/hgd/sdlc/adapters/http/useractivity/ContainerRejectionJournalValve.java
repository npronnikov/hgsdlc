package ru.hgd.sdlc.adapters.http.useractivity;

import org.apache.catalina.AccessLog;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;

/**
 * Запрос, отклонённый контейнером до цепочки фильтров: недопустимые символы в строке запроса,
 * неразбираемая строка запроса или заголовки. Ни один фильтр и valve цепочки его не видит — контейнер
 * отвечает 400 сам. Такой запрос всё же попадает в журнал доступа контейнера, и valve, который его
 * ведёт, видит его. Доходящие до приложения запросы valve помечает и в журнал не пишет: их пишет
 * само приложение.
 * <p>
 * Не видны и этому valve запросы, которые контейнер отклоняет при разборе самого адреса
 * (кодированная косая черта, нулевой байт, обратная косая черта): контейнер их не журналирует вовсе.
 */
public final class ContainerRejectionJournalValve extends ValveBase implements AccessLog {

    /** Причина, которую знает журнал: контейнер свою причину сообщает только в свой отладочный журнал. */
    static final String REASON = "Rejected by the servlet container before reaching the application";
    private static final String REACHED_APPLICATION = ContainerRejectionJournalValve.class.getName() + ".reached";

    private final AccessDeniedRecorder recorder;

    public ContainerRejectionJournalValve(AccessDeniedRecorder recorder) {
        this.recorder = recorder;
        // Tomcat считает поддержку async по всем клапанам конвейера: клапан без неё отключил бы
        // async у всех запросов, и потоковые ответы (SSE, NDJSON) отвечали бы 500
        setAsyncSupported(true);
    }

    @Override
    public void invoke(Request request, Response response) throws java.io.IOException, jakarta.servlet.ServletException {
        request.setAttribute(REACHED_APPLICATION, Boolean.TRUE);
        getNext().invoke(request, response);
    }

    /** Один запрос журнала доступа: отклонённый контейнером — событие журнала действий, затем следующий журнал доступа. */
    @Override
    public void log(Request request, Response response, long time) {
        if (request.getAttribute(REACHED_APPLICATION) != Boolean.TRUE && response.getStatus() >= 400) {
            recorder.recordRejected(request.getRequest(), response.getStatus(), REASON);
        }
        if (getNext() instanceof AccessLog next) {
            next.log(request, response, time);
        }
    }

    @Override
    public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
        // атрибуты запроса вместо данных соединения не используются
    }

    @Override
    public boolean getRequestAttributesEnabled() {
        return false;
    }
}
