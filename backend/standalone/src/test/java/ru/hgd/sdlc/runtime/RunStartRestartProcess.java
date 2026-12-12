package ru.hgd.sdlc.runtime;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;

/** Forked test backend; halt deliberately skips shutdown hooks after durable bootstrap state. */
public final class RunStartRestartProcess {
    public static void main(String[] args) throws Exception {
        try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class, RuntimeIntegrationTestConfig.class)
                .profiles("test").run("--server.port=0", "--spring.datasource.url=" + args[0],
                        "--spring.datasource.username=" + args[1], "--spring.datasource.password=" + args[2])) {
            if ("halt".equals(args[3])) {
                var jdbc = context.getBean(JdbcTemplate.class);
                jdbc.update("update runs set status='CREATED', error_code=null, error_message=null, finished_at=null where id=?",
                        java.util.UUID.fromString(args[4]));
                jdbc.update("update runs set status='RUNNING', error_code=null, error_message=null, finished_at=null where id=?",
                        java.util.UUID.fromString(args[5]));
                String root = jdbc.queryForObject("select workspace_root from runs where id=?", String.class,
                        java.util.UUID.fromString(args[5]));
                java.nio.file.Files.createDirectories(java.nio.file.Path.of(root, "main", ".git"));
                Runtime.getRuntime().halt(0);
            }
        }
    }
}
