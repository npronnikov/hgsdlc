package ru.hgd.sdlc.adapters.rest.idempotency;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Двойник аннотации идемпотентной команды контрольной плоскости — то же имя и тот же метод
 * {@code scope()}: журнал читает аннотацию по имени, а модуль контрольной плоскости в тестах журнала
 * отсутствует. Настоящую аннотацию проверяют интеграционные тесты журнала в standalone.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Idempotent {
    String scope();
}
