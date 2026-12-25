package ru.hgd.sdlc.adapters.http.useractivity;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Пометка контроллера, вызовы которого журнал действий записывает механизмами Spring MVC —
 * перехватчиком и советом тела; вызов метода контроллера журнал не обёртывает. Перехватчик пишет
 * событие по итогу запроса для контроллера, входящего в правило журнала.
 * <p>
 * Контроллеры API в {@code ru.hgd.sdlc.adapters.rest} журнал получает без аннотации.
 * Аннотация нужна контроллеру вне этого пакета, чтобы журнал записывал его вызовы,
 * или со значением {@link #disabled()} {@code true}, чтобы не записывал.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ActivityJournal {

    /** {@code true} — вызовы контроллера журнал не записывает. */
    boolean disabled() default false;
}
