package ru.hgd.sdlc.application.externalgate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@ConfigurationProperties(prefix = "runtime.external-gate")
public class ExternalGateProperties {
    /** Таймаут одного исходящего HTTP-запроса (trigger/poll). */
    private Duration httpTimeout = Duration.ofSeconds(15);

    /** Таймаут evidence-запросов (test report/console). */
    private Duration evidenceTimeout = Duration.ofSeconds(8);

    /** Публичный base URL для callback-режима; пусто — callback недоступен. */
    private String publicBaseUrl = "";

    /** Глобальный выключатель входящих callback-запросов. */
    private boolean inboundEnabled = false;

    /** Сколько exchange-строк хранить: первый (TRIGGER) + последние N-1. */
    private int maxExchanges = 10;

    /** Лимит тела/заголовков exchange в журнале. */
    private int bodyCapBytes = 262144;
    private int headersCapBytes = 16384;

    /** Максимальный размер тела входящего callback. */
    private int inboundBodyCapBytes = 262144;

    /** Потолок чтения тела ответа внешней системы: защищает heap от гигантских console-tail. */
    private int maxResponseBytes = 4194304;

    /**
     * Таймаут чтения тела ответа: у java.net.http нет read-таймаута (request/connect
     * timeout действуют только до заголовков), транспорт закрывает зависшее тело
     * по watchdog'у — trickle-сервер не должен вешать поток опроса.
     */
    private Duration bodyReadTimeout = Duration.ofSeconds(30);

    /** Запас срока жизни callback-токена сверх deadline. */
    private Duration callbackTokenGrace = Duration.ofMinutes(5);

    /** Сколько попыток dispatch при retryable-ошибках (5xx/сеть). */
    private int maxDispatchAttempts = 3;

    /** Задержка повтора dispatch. */
    private Duration dispatchRetryDelay = Duration.ofSeconds(10);

    public Duration getHttpTimeout() {
        return httpTimeout;
    }

    public void setHttpTimeout(Duration httpTimeout) {
        this.httpTimeout = httpTimeout;
    }

    public Duration getEvidenceTimeout() {
        return evidenceTimeout;
    }

    public void setEvidenceTimeout(Duration evidenceTimeout) {
        this.evidenceTimeout = evidenceTimeout;
    }

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl;
    }

    public boolean isInboundEnabled() {
        return inboundEnabled;
    }

    public void setInboundEnabled(boolean inboundEnabled) {
        this.inboundEnabled = inboundEnabled;
    }

    public int getMaxExchanges() {
        return maxExchanges;
    }

    public void setMaxExchanges(int maxExchanges) {
        this.maxExchanges = maxExchanges;
    }

    public int getBodyCapBytes() {
        return bodyCapBytes;
    }

    public void setBodyCapBytes(int bodyCapBytes) {
        this.bodyCapBytes = bodyCapBytes;
    }

    public int getHeadersCapBytes() {
        return headersCapBytes;
    }

    public void setHeadersCapBytes(int headersCapBytes) {
        this.headersCapBytes = headersCapBytes;
    }

    public int getInboundBodyCapBytes() {
        return inboundBodyCapBytes;
    }

    public void setInboundBodyCapBytes(int inboundBodyCapBytes) {
        this.inboundBodyCapBytes = inboundBodyCapBytes;
    }

    public int getMaxResponseBytes() {
        return maxResponseBytes;
    }

    public void setMaxResponseBytes(int maxResponseBytes) {
        this.maxResponseBytes = maxResponseBytes;
    }

    public Duration getBodyReadTimeout() {
        return bodyReadTimeout;
    }

    public void setBodyReadTimeout(Duration bodyReadTimeout) {
        this.bodyReadTimeout = bodyReadTimeout;
    }

    public Duration getCallbackTokenGrace() {
        return callbackTokenGrace;
    }

    public void setCallbackTokenGrace(Duration callbackTokenGrace) {
        this.callbackTokenGrace = callbackTokenGrace;
    }

    public int getMaxDispatchAttempts() {
        return maxDispatchAttempts;
    }

    public void setMaxDispatchAttempts(int maxDispatchAttempts) {
        this.maxDispatchAttempts = maxDispatchAttempts;
    }

    public Duration getDispatchRetryDelay() {
        return dispatchRetryDelay;
    }

    public void setDispatchRetryDelay(Duration dispatchRetryDelay) {
        this.dispatchRetryDelay = dispatchRetryDelay;
    }
}
