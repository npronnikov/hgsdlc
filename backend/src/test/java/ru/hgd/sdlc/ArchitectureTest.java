package ru.hgd.sdlc;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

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
}
