package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Консоль H2 открыта анонимно и подключается к любой базе по JDBC: с настоящей базой она читает
 * журнал в обход приложения. Консоль разрешена только базе в памяти. Когда настроена настоящая
 * база — профиль {@code postgres}, {@code DB_URL}, {@code SPRING_DATASOURCE_URL} или адрес данных,
 * отличный от {@code jdbc:h2:mem:}, — свойство включения принудительно снимается: файл профиля
 * {@code local} включал консоль поверх запрета профиля {@code postgres}.
 */
public class H2ConsoleEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String CONSOLE_ENABLED = "spring.h2.console.enabled";
    static final String DATASOURCE_URL = "spring.datasource.url";
    static final String IN_MEMORY_URL_PREFIX = "jdbc:h2:mem:";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (realDatabaseConfigured(environment)) {
            environment.getPropertySources().addFirst(new MapPropertySource("h2ConsoleGuard",
                    Map.of(CONSOLE_ENABLED, "false")));
        }
    }

    /** После загрузки application*.yml: решение принимается по итоговым значениям свойств. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    static boolean realDatabaseConfigured(Environment environment) {
        String url;
        try {
            url = environment.getProperty(DATASOURCE_URL);
        } catch (IllegalArgumentException unresolved) {
            // адрес базы задан переменной окружения без значения: приложение не запустится на дата-соурсе,
            // консоль тем более закрыта
            return true;
        }
        return environment.matchesProfiles("postgres")
                || configured(environment, "DB_URL")
                || configured(environment, "SPRING_DATASOURCE_URL")
                || url == null || !url.startsWith(IN_MEMORY_URL_PREFIX);
    }

    private static boolean configured(Environment environment, String name) {
        String value = environment.getProperty(name);
        return value != null && !value.isBlank();
    }
}
