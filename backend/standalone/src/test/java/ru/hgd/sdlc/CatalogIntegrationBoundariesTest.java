package ru.hgd.sdlc;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class CatalogIntegrationBoundariesTest {
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("ru.hgd.sdlc");

    @Test
    void catalogModelsAreDetachedFromJpa() {
        noClasses().that().resideInAnyPackage("ru.hgd.sdlc.domain.catalog..", "ru.hgd.sdlc.domain.publication..")
                .should().dependOnClassesThat().resideInAPackage("jakarta.persistence..")
                .check(CLASSES);
    }

    @Test
    void integrationConfigurationModelsAreDetachedFromJpa() {
        noClasses().that().haveFullyQualifiedName("ru.hgd.sdlc.domain.settings.ScmProviderConfig")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity")
                .should().dependOnClassesThat().resideInAPackage("jakarta.persistence..")
                .check(CLASSES);
    }

    @Test
    void runtimeAndProjectLogicUsePublicCatalogReadContracts() {
        noClasses().that().resideInAnyPackage("ru.hgd.sdlc.application.execution..",
                        "ru.hgd.sdlc.application.project..", "ru.hgd.sdlc.application.benchmark..",
                        "ru.hgd.sdlc.application.externalgate..", "ru.hgd.sdlc.adapters.plugin.agent..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "ru.hgd.sdlc.application.catalog.workflow.port.out..",
                        "ru.hgd.sdlc.application.catalog.skill.port.out..",
                        "ru.hgd.sdlc.application.catalog.subagent.port.out..",
                        "ru.hgd.sdlc.adapters.persistence.catalog..")
                .check(CLASSES);
    }
}
