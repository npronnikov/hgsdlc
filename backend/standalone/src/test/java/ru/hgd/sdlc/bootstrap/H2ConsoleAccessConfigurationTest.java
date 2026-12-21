package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.h2.H2ConsoleAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Консоль H2 открыта анонимно и подключается к любой базе по JDBC: с настоящей базой она читает
 * журнал в обход приложения. Консоль отдаётся только в документированном режиме H2; комбинации
 * профилей и переменных окружения взяты из руководства локальной установки.
 */
class H2ConsoleAccessConfigurationTest {

    private static final String CONSOLE_PAGE = "/h2-console/login.jsp";

    @Test
    void consoleStaysClosedInLocalProfile() {
        // Профиль local больше не включает консоль: база в памяти как режим по умолчанию отменена,
        // консоль во всех профилях закрыта настройкой
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "local"))).returns(404, Answer::status);
    }

    @Test
    void consoleIsClosedWithPostgresqlProfile() {
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "local,postgres"))).returns(404, Answer::status);
    }

    @Test
    void consoleIsClosedWhenDbUrlIsSet() {
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "local",
                "DB_URL", "jdbc:postgresql://localhost:5432/hgsdlc"))).returns(404, Answer::status);
    }

    @Test
    void consoleIsClosedWhenSpringDatasourceUrlIsSet() {
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "local,postgres,e2e",
                "SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/hgsdlc"))).returns(404, Answer::status);
    }

    @Test
    void consoleIsClosedForAnyOtherWayToConfigureADatabase() {
        // адрес базы задан не переменной окружения, а параметром запуска
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "local"),
                "--spring.datasource.url=jdbc:h2:file:./hgsdlc")).returns(404, Answer::status);
        // переменная окружения задана, даже если база по ней всё ещё в памяти
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "local",
                "DB_URL", "jdbc:h2:mem:kept;MODE=PostgreSQL"))).returns(404, Answer::status);
    }

    @Test
    void consoleStaysClosedWithoutTheLocalProfile() {
        assertThat(console(Map.of("SPRING_PROFILES_ACTIVE", "prod,postgres"))).returns(404, Answer::status);
        assertThat(console(Map.of())).returns(404, Answer::status);
    }

    /** Параметры процесса — как у запуска из руководства: профили и база заданы окружением. */
    private static Answer console(Map<String, Object> processEnvironment, String... arguments) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        processEnvironment));
        String[] allArguments = Arrays.copyOf(arguments, arguments.length + 2);
        allArguments[arguments.length] = "--server.port=0";
        allArguments[arguments.length + 1] = "--logging.level.root=WARN";
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(ConsoleOnly.class)
                .web(WebApplicationType.SERVLET)
                .environment(environment)
                .run(allArguments)) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            return new Answer(status("http://127.0.0.1:" + port + CONSOLE_PAGE),
                    context.getEnvironment().getProperty("spring.h2.console.enabled"));
        }
    }

    private static int status(String url) {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).GET().build();
        try {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (Exception failure) {
            throw new IllegalStateException("console request failed: " + url, failure);
        }
    }

    /** Веб-сервер и консоль — те же, что собирает приложение; база данных консоли не нужна. */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class, H2ConsoleAutoConfiguration.class})
    static class ConsoleOnly {
    }

    private record Answer(int status, String consoleEnabled) {
    }
}
