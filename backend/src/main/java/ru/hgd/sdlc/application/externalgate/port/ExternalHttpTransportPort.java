package ru.hgd.sdlc.application.externalgate.port;

import java.time.Duration;

/**
 * Единственная точка выполнения исходящего HTTP ядра внешнего гейта:
 * таймауты, классификация транспортных ошибок и retry-политика — в ядре,
 * а не в провайдере.
 */
public interface ExternalHttpTransportPort {

    ExternalGateProviderPort.ExternalGateHttpResponse execute(
            ExternalGateProviderPort.ExternalGateHttpRequest request,
            Duration timeout
    ) throws ExternalGateTransportException;

    /**
     * @param requestPossiblySent true, когда запрос мог дойти до внешней системы
     *                            (таймаут ответа/обрыв после отправки body): повтор
     *                            триггера небезопасен, ядро помечает DELIVERY_UNKNOWN.
     */
    class ExternalGateTransportException extends RuntimeException {
        private final boolean requestPossiblySent;

        public ExternalGateTransportException(String message, boolean requestPossiblySent, Throwable cause) {
            super(message, cause);
            this.requestPossiblySent = requestPossiblySent;
        }

        public boolean isRequestPossiblySent() {
            return requestPossiblySent;
        }
    }
}
