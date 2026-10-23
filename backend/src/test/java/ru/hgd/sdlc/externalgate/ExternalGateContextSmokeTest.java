package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Smoke boots полного контекста: Liquibase-ченджлог 103 (5 таблиц на H2
 * в PostgreSQL-режиме), маппинг сущностей, производные запросы JPA-репозиториев
 * и связка бинов внешнего гейта. Конфиг тестового профиля дублируется здесь,
 * потому что src/test/resources переносится в src/main/test отдельно.
 */
@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:hgsdlc_external_gate_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.liquibase.enabled=true",
        "spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.yaml",
        "auth.initialization.mode=seed",
        "auth.seed-users[0].username=test",
        "auth.seed-users[0].display-name=Test User",
        "auth.seed-users[0].password=test",
        "auth.seed-users[0].global-role=FLOW_CONFIGURATOR",
        "auth.seed-users[1].username=admin",
        "auth.seed-users[1].display-name=Admin",
        "auth.seed-users[1].password=admin",
        "auth.seed-users[1].global-role=ADMIN",
        "catalog.seed.repo-url=https://git.example.com/test-owner/test-repo.git",
        "catalog.seed.default-branch=main",
        "bench.scheduler.enabled=false",
})
class ExternalGateContextSmokeTest {

    @Autowired
    private ExternalGateProviderRegistry providerRegistry;

    @Autowired
    private SecretStorePort secretStore;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("jenkinsExternalGateProvider")
    private ExternalGateProviderPort jenkinsProvider;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("gitLabExternalGateProvider")
    private ExternalGateProviderPort gitLabProvider;

    @Test
    void contextBootsWithExternalGateBeansAndChangelog() {
        assertThat(providerRegistry.require("jenkins")).isSameAs(jenkinsProvider);
        assertThat(jenkinsProvider).isInstanceOf(JenkinsExternalGateProvider.class);
        // gitlab-провайдер зарегистрирован тем же реестром
        assertThat(providerRegistry.require("gitlab")).isSameAs(gitLabProvider);
        assertThat(providerRegistry.supports("gitlab")).isTrue();
        // Без master key секрет-стор деградирует в in-memory, но остаётся рабочим
        String ref = secretStore.store("token".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(new String(secretStore.resolve(ref), java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo("token");
    }
}
