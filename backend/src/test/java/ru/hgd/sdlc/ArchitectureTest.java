package ru.hgd.sdlc;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.util.Arrays;

class ArchitectureTest {
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("ru.hgd.sdlc");

    @Test
    void domainMustNotDependOnSpringJacksonOrOuterLayers() {
        noClasses()
                .that()
                .resideInAPackage("ru.hgd.sdlc.domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "com.fasterxml..",
                        "ru.hgd.sdlc.application..",
                        "ru.hgd.sdlc.adapters..",
                        "ru.hgd.sdlc.bootstrap..")
                .check(CLASSES);
    }

    @Test
    void applicationMustNotDependOnAdaptersOrWebJpaDetails() {
        noClasses()
                .that()
                .resideInAPackage("ru.hgd.sdlc.application..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "ru.hgd.sdlc.adapters..",
                        "ru.hgd.sdlc.bootstrap..",
                        "jakarta.persistence..",
                        "org.springframework.web..")
                .check(CLASSES);
    }

    @Test
    void restControllersMustNotDependOnPersistenceAdapters() {
        noClasses()
                .that()
                .resideInAPackage("ru.hgd.sdlc.adapters.rest..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("ru.hgd.sdlc.adapters.persistence..", "..infrastructure..")
                .check(CLASSES);
    }

    @Test
    void codebaseMustNotDependOnLegacyPackages() {
        noClasses()
                .that()
                .resideInAPackage("ru.hgd.sdlc..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "ru.hgd.sdlc.common..",
                        "ru.hgd.sdlc.auth..",
                        "ru.hgd.sdlc.flow..",
                        "ru.hgd.sdlc.runtime..",
                        "ru.hgd.sdlc.rule..",
                        "ru.hgd.sdlc.skill..",
                        "ru.hgd.sdlc.project..",
                        "ru.hgd.sdlc.benchmark..",
                        "ru.hgd.sdlc.publication..",
                        "ru.hgd.sdlc.settings..",
                        "ru.hgd.sdlc.dashboard..",
                        "ru.hgd.sdlc.idempotency..",
                        "ru.hgd.sdlc.platform..",
                        "ru.hgd.sdlc.api..")
                .check(CLASSES);
    }

    @Test
    void projectDomainMustNotContainLegacyRepositoryMirrorFields() {
        var fieldNames = Arrays.stream(Project.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName)
                .toList();

        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("repoUrl"));
        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("defaultBranch"));
    }

    @Test
    void runDomainMustNotContainPerRepositoryPublishDetailFields() {
        var fieldNames = Arrays.stream(RunEntity.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName)
                .toList();

        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("publishCommitSha"));
        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("pushStatus"));
        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("prStatus"));
        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("prUrl"));
        org.junit.jupiter.api.Assertions.assertFalse(fieldNames.contains("prNumber"));
    }
}
