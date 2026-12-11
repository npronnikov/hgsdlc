package ru.hgd.sdlc.application.useractivity.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Привязка {@code audit.user-activity.trusted-proxies} поверх настоящего application.yml:
 * имя переменной из deploy/compose.prod.yml и документации закреплено только этим тестом.
 */
class AuditUserActivityPropertiesBindingTest {

    private static final String VARIABLE = "AUDIT_USER_ACTIVITY_TRUSTED_PROXIES";
    private static final Bindable<AuditUserActivityProperties> TARGET = Bindable.of(AuditUserActivityProperties.class);

    @Test
    void trustedProxiesAreEmptyByDefault() throws IOException {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.getTrustedProxies()).isEmpty();
        assertThat(properties.getApiKeyCoalesceSeconds()).isEqualTo(60);
        assertThat(properties.defaultsFor(ActivityCategory.AUTH).getRetentionDays())
                .isEqualTo(365);
        // год для каждого типа: журнал переживает инцидент, о котором узнают не сразу
        for (ActivityCategory category : ActivityCategory.values()) {
            assertThat(properties.defaultsFor(category).getRetentionDays()).isEqualTo(365);
        }
    }

    @Test
    void journalPoliciesAreOffUnlessConfigured() throws IOException {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.isMandatory(ActivityCategory.AUTH)).isFalse();
        assertThat(properties.getMandatoryCategories()).isEmpty();
        assertThat(properties.getMinRetentionDays()).isZero();
        assertThat(properties.getArchiveDir()).isEmpty();
        assertThat(properties.getStorageMaxRows()).isZero();
        assertThat(properties.getStorageWarnPercent()).isEqualTo(80);
        assertThat(properties.getStorageForcePercent()).isEqualTo(95);
    }

    @Test
    void journalPolicyVariablesUsedInDeployAndDocsAreRead() throws IOException {
        AuditUserActivityProperties properties = bind(new SystemEnvironmentPropertySource("env", Map.of(
                "AUDIT_USER_ACTIVITY_MANDATORY_CATEGORIES", "user-view,auth",
                "AUDIT_USER_ACTIVITY_MIN_RETENTION_DAYS", "180",
                "AUDIT_USER_ACTIVITY_ARCHIVE_DIR", "/var/lib/hgsdlc/audit-archive",
                "AUDIT_USER_ACTIVITY_STORAGE_MAX_ROWS", "50000000",
                "AUDIT_USER_ACTIVITY_SPOOL_DIR", "/var/lib/hgsdlc/audit-spool",
                "AUDIT_USER_ACTIVITY_SOURCE_NODE", "backend-2")));

        assertThat(properties.isMandatory(ActivityCategory.USER_VIEW)).isTrue();
        assertThat(properties.isMandatory(ActivityCategory.AUTH)).isTrue();
        assertThat(properties.isMandatory(ActivityCategory.ADMIN)).isFalse();
        assertThat(properties.retentionFloorDays(90)).isEqualTo(180);
        assertThat(properties.retentionFloorDays(365)).isEqualTo(365);
        assertThat(properties.getArchiveDir()).isEqualTo("/var/lib/hgsdlc/audit-archive");
        assertThat(properties.getStorageMaxRows()).isEqualTo(50_000_000L);
        assertThat(properties.getSpoolDir()).isEqualTo("/var/lib/hgsdlc/audit-spool");
        assertThat(properties.getSourceNode()).isEqualTo("backend-2");
    }

    @Test
    void environmentVariableUsedInComposeAndDocsIsRead() throws IOException {
        AuditUserActivityProperties properties = bind(environment(VARIABLE, "172.16.0.0/12, 10.0.0.1"));

        assertThat(properties.getTrustedProxies()).containsExactly("172.16.0.0/12", "10.0.0.1");
    }

    @Test
    void emptyEnvironmentVariableDisablesTrust() throws IOException {
        AuditUserActivityProperties properties = bind(environment(VARIABLE, ""));

        assertThat(properties.getTrustedProxies()).isEmpty();
    }

    @Test
    void explicitPropertyOverridesTheVariable() throws IOException {
        AuditUserActivityProperties properties = bind(environment(VARIABLE, "172.16.0.0/12"),
                new MapPropertySource("cli", Map.of(
                        "audit.user-activity.trusted-proxies", "10.0.0.0/8")));

        assertThat(properties.getTrustedProxies()).containsExactly("10.0.0.0/8");
    }

    @Test
    void storageAdaptersAreOffByDefault() throws IOException {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.getSink()).isEqualTo(AuditUserActivityProperties.Sink.JDBC);
        assertThat(properties.getBatchMaxSize()).isEqualTo(500);
        assertThat(properties.getKafka().getTopic()).isEqualTo("user-activity-events");
        assertThat(properties.getKafka().getConsumer().isEnabled()).isFalse();
        assertThat(properties.getKafka().getConsumer().getGroupId()).isEqualTo("user-activity-audit");
    }

    @Test
    void storageVariablesUsedInDeployAndDocsAreRead() throws IOException {
        AuditUserActivityProperties properties = bind(new SystemEnvironmentPropertySource("env", Map.of(
                "AUDIT_USER_ACTIVITY_SINK", "kafka",
                "AUDIT_USER_ACTIVITY_KAFKA_TOPIC", "audit-events",
                "AUDIT_USER_ACTIVITY_KAFKA_CONSUMER_ENABLED", "true",
                "AUDIT_USER_ACTIVITY_KAFKA_GROUP_ID", "audit-service")));

        assertThat(properties.getSink()).isEqualTo(AuditUserActivityProperties.Sink.KAFKA);
        assertThat(properties.getKafka().getTopic()).isEqualTo("audit-events");
        assertThat(properties.getKafka().getConsumer().isEnabled()).isTrue();
        assertThat(properties.getKafka().getConsumer().getGroupId()).isEqualTo("audit-service");
    }

    @Test
    void blankSourceNodeFallsBackToTheHostNameOfTheNode() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();

        properties.setSourceNode("node-1");
        assertThat(properties.getSourceNode()).isEqualTo("node-1");
        // пустое значение из окружения не должно превращать все узлы в один «localhost»
        properties.setSourceNode("  ");
        assertThat(properties.getSourceNode()).isNotBlank().isEqualTo(new AuditUserActivityProperties().getSourceNode());
        properties.setSourceNode(null);
        assertThat(properties.getSourceNode()).isNotBlank();
    }

    private static SystemEnvironmentPropertySource environment(String name, String value) {
        return new SystemEnvironmentPropertySource("env", Map.of(name, value));
    }

    /** Без источников самого JVM теста: только application.yml и поданные поверх него значения. */
    private static AuditUserActivityProperties bind(PropertySource<?>... overrides) throws IOException {
        ConfigurableEnvironment environment = new StandardEnvironment() {
            @Override
            protected void customizePropertySources(MutablePropertySources propertySources) {
            }
        };
        for (PropertySource<?> source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addLast(source);
        }
        for (PropertySource<?> override : overrides) {
            environment.getPropertySources().addFirst(override);
        }
        return Binder.get(environment).bindOrCreate("audit.user-activity", TARGET);
    }
}
