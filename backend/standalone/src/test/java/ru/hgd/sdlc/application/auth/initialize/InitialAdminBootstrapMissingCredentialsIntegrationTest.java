package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InitialAdminBootstrapMissingCredentialsIntegrationTest {
    @TempDir Path workspace;
    @Test
    void realApplicationStartupWithoutCredentialsFailsAndStaysPending() {
        String databaseUrl = "jdbc:h2:mem:auth_bootstrap_failed_startup;DB_CLOSE_DELAY=-1;MODE=PostgreSQL";
        SpringApplication application = new SpringApplication(HgdSdlcApplication.class);
        application.setWebApplicationType(WebApplicationType.SERVLET);

        RuntimeException error = assertThrows(RuntimeException.class, () -> application.run(
                "--spring.profiles.active=test,test-v2",
                "--hgsdlc.worker.workspace-root=" + workspace,
                "--catalog.seed.repo-url=",
                "--spring.datasource.url=" + databaseUrl,
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--server.port=0",
                "--auth.initialization.mode=bootstrap",
                "--auth.bootstrap.username=",
                "--auth.bootstrap.password-file="
        ));

        assertTrue(hasMessage(error, "Username is required"));

        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(databaseUrl, "sa", ""));
        assertEquals(
                "PENDING",
                jdbc.queryForObject("select status from auth_bootstrap_state where id = 1", String.class)
        );
        assertEquals(0L, jdbc.queryForObject("select count(*) from users", Long.class));
    }

    private boolean hasMessage(Throwable error, String expected) {
        Throwable current = error;
        while (current != null) {
            if (expected.equals(current.getMessage())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
