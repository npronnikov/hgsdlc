package ru.hgd.sdlc.worker.http;

import java.net.URI;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import ru.hgd.sdlc.worker.application.port.in.WorkerLifecyclePort;
import ru.hgd.sdlc.worker.infrastructure.LabVolumeAdapter;

@EnableScheduling
@SpringBootApplication(scanBasePackages = "ru.hgd.sdlc.worker")
public class WorkerLabMain {
    public static void main(String[] args) {
        SpringApplication.run(WorkerLabMain.class, args);
    }

    @Bean
    SpringLiquibase liquibase(DataSource source) throws Exception {
        SpringLiquibase migrations = new SpringLiquibase() {
            @Override
            public void afterPropertiesSet() throws liquibase.exception.LiquibaseException {
                try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                    String database = connection.getCatalog();
                    if (!connection.getMetaData().getDatabaseProductName().equals("PostgreSQL")
                            || database == null || !database.matches("hgsdlc_worker_lab(?:_[a-z0-9_]+)?")) {
                        throw new IllegalStateException("Expected a dedicated hgsdlc_worker_lab PostgreSQL database");
                    }
                    connection.setAutoCommit(false);
                    // Liquibase creates its history table before taking its own changelog lock.
                    statement.execute("SELECT pg_advisory_xact_lock(386540, 1)");
                    try {
                        super.afterPropertiesSet();
                    } finally {
                        connection.rollback();
                    }
                } catch (java.sql.SQLException failure) {
                    throw new liquibase.exception.LiquibaseException(failure);
                }
            }
        };
        migrations.setDataSource(source);
        migrations.setLiquibaseSchema("public");
        migrations.setChangeLog("classpath:db/worker-lab.sql");
        return migrations;
    }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("lab-scan-");
        return scheduler;
    }

    @Bean(destroyMethod = "close")
    WorkerLifecycleAdapter workerLifecycle(LabVolumeAdapter volume, WorkerLifecyclePort lifecycle,
                                           WebServerApplicationContext context,
                                    @Value("${lab.advertised-host}") String host) {
        return new WorkerLifecycleAdapter(volume, lifecycle, context, host);
    }

    record WorkerLifecycleAdapter(LabVolumeAdapter volume, WorkerLifecyclePort lifecycle,
                                  WebServerApplicationContext context, String host)
            implements ApplicationRunner, AutoCloseable {
        @Override
        public void run(org.springframework.boot.ApplicationArguments arguments) throws Exception {
            var identity = volume.acquire();
            var address = new URI("http", null, host, context.getWebServer().getPort(), null, null, null);
            lifecycle.start(address, identity);
        }

        @Override
        public void close() {
            lifecycle.stop();
        }
    }
}
