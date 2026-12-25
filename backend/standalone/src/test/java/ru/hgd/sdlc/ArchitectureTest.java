package ru.hgd.sdlc;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import jakarta.persistence.Converter;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.MappedSuperclass;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.RepositoryDefinition;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.project.ProjectAuthorization;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.RuntimeCompositionConfiguration;
import ru.hgd.sdlc.bootstrap.RuntimePersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

class ArchitectureTest {
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("ru.hgd.sdlc");

    /** Max tolerated constructor parameter count in the assistant module (god-class prevention, #12). */
    private static final int GOD_CLASS_CTOR_CEILING = 12;

    @Test
    void architectureScanIncludesAllBackendModules() {
        assertTrue(CLASSES.contain(RunEntity.class));
        assertTrue(CLASSES.contain(WorkerHttpClient.class));
        assertTrue(CLASSES.contain(RunCodeViewService.class));
        assertTrue(CLASSES.contain("ru.hgd.sdlc.adapters.internal.worker.WorkerWakeEndpoint"));
        assertTrue(CLASSES.contain("ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager"));
        assertTrue(CLASSES.contain("ru.hgd.sdlc.application.execution.result.RuntimeViews$RunView"));
    }

    @Test
    void ownedStepCoordinationTypesBelongToTheExecutionArtifact() {
        String execution = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.execution.service.RunStepService"));
        for (String type : Set.of("ru.hgd.sdlc.application.execution.service.OwnedStepTransitions",
                "ru.hgd.sdlc.application.execution.service.OwnedNodeStep",
                "ru.hgd.sdlc.application.execution.result.StepResult",
                "ru.hgd.sdlc.application.execution.result.StepResult$Kind",
                "ru.hgd.sdlc.application.execution.result.StepResult$TickBoundary")) {
            assertEquals(execution, moduleOrigin(CLASSES.get(type)), type);
        }
    }

    @Test
    void runtimeRolesAndDomainOwnersRespectArtifactBoundaries() {
        String api = moduleOrigin(CLASSES.get(ApiApplication.class));
        String worker = moduleOrigin(CLASSES.get(WorkerApplication.class));
        String standalone = moduleOrigin(CLASSES.get(HgdSdlcApplication.class));
        String composition = moduleOrigin(CLASSES.get(RuntimeCompositionConfiguration.class));
        Set<String> roleOrigins = Set.of(api, worker, standalone, composition);
        noClasses().that(DescribedPredicate.not(outsideModules(Set.of(api, composition))))
                .should().dependOnClassesThat(DescribedPredicate.not(outsideModules(Set.of(worker, standalone))))
                .check(CLASSES);
        noClasses().that(DescribedPredicate.not(outsideModules(Set.of(worker, composition))))
                .should().dependOnClassesThat(DescribedPredicate.not(outsideModules(Set.of(api, standalone))))
                .check(CLASSES);

        var domainOrigins = CLASSES.stream()
                .filter(type -> type.getPackageName().startsWith("ru.hgd.sdlc.domain.")
                        || type.getPackageName().startsWith("ru.hgd.sdlc.application."))
                .map(ArchitectureTest::moduleOrigin)
                .filter(origin -> !roleOrigins.contains(origin))
                .collect(Collectors.toSet());
        noClasses().that(DescribedPredicate.not(outsideModules(domainOrigins)))
                .should().dependOnClassesThat(DescribedPredicate.not(outsideModules(roleOrigins)))
                .check(CLASSES);
    }

    @Test
    void jpaRegistrationScansOnlyManagedOwnerPackagesOnce() {
        Set<String> sharedRegistration = Set.of(RuntimePersistenceConfiguration.class.getName());
        assertEquals(sharedRegistration, CLASSES.stream()
                .filter(type -> type.isAnnotatedWith(EntityScan.class) || type.isMetaAnnotatedWith(EntityScan.class))
                .map(JavaClass::getName).collect(Collectors.toSet()));
        assertEquals(sharedRegistration, CLASSES.stream()
                .filter(type -> type.isAnnotatedWith(EnableJpaRepositories.class)
                        || type.isMetaAnnotatedWith(EnableJpaRepositories.class))
                .map(JavaClass::getName).collect(Collectors.toSet()));

        var managedPackages = CLASSES.stream()
                .filter(type -> type.isAnnotatedWith(Entity.class) || type.isAnnotatedWith(Converter.class)
                        || type.isAnnotatedWith(Embeddable.class) || type.isAnnotatedWith(MappedSuperclass.class))
                .map(JavaClass::getPackageName).collect(Collectors.toSet());
        var repositoryPackages = CLASSES.stream()
                .filter(type -> type.isInterface() && (type.isAssignableTo(Repository.class)
                        || type.isAnnotatedWith(RepositoryDefinition.class)))
                .map(JavaClass::getPackageName).collect(Collectors.toSet());
        var entities = RuntimePersistenceConfiguration.class.getAnnotation(EntityScan.class);
        var repositories = RuntimePersistenceConfiguration.class.getAnnotation(EnableJpaRepositories.class);
        assertOwnerScanScopes(entities.value(), entities.basePackages(), entities.basePackageClasses(), managedPackages);
        assertOwnerScanScopes(repositories.value(), repositories.basePackages(), repositories.basePackageClasses(), repositoryPackages);
    }

    private static void assertOwnerScanScopes(String[] values, String[] packages, Class<?>[] markers,
            Set<String> ownerPackages) {
        var scopes = new ArrayList<>(Arrays.asList(values));
        scopes.addAll(Arrays.asList(packages));
        Arrays.stream(markers).map(Class::getPackageName).forEach(scopes::add);
        // A recursive scan of an owner package includes its subpackages, such as settings.mcp.
        var expectedScopes = ownerPackages.stream()
                .filter(pkg -> ownerPackages.stream().noneMatch(parent -> pkg.startsWith(parent + ".")))
                .collect(Collectors.toSet());
        assertEquals(expectedScopes, Set.copyOf(scopes));
        assertEquals(expectedScopes.size(), scopes.size(), "Duplicate JPA scan scope");
    }

    @Test
    void benchmarkUsesDetachedRunFactsAndNotExecutionPersistence() {
        Set<String> executionPersistence = Set.of(
                "ru.hgd.sdlc.domain.execution.RunEntity",
                "ru.hgd.sdlc.domain.execution.RunRepositoryEntity",
                "ru.hgd.sdlc.domain.execution.NodeExecutionEntity",
                "ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository",
                "ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository");
        noClasses()
                .that().resideInAPackage("ru.hgd.sdlc.application.benchmark..")
                .should().dependOnClassesThat(new DescribedPredicate<JavaClass>("Run persistence contracts") {
                    @Override public boolean test(JavaClass type) {
                        return executionPersistence.contains(type.getName());
                    }
                })
                .check(CLASSES);
    }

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

    /**
     * God-class prevention for the assistant module (#12): no class may have a
     * constructor with more than {@code GOD_CLASS_CTOR_CEILING} parameters. The
     * original {@code AssistantPageContextService} had 17 collaborators before
     * decomposition; this ceiling keeps a re-growth (re-accumulating injected
     * collaborators in one class) from slipping through review unnoticed.
     */
    @Test
    void assistantClassesMustStayBelowGodClassConstructorCeiling() {
        int ceiling = GOD_CLASS_CTOR_CEILING;
        ArchCondition<JavaClass> atMostCtorParams = new ArchCondition<JavaClass>(
                "have at most " + ceiling + " constructor parameters (god-class prevention)") {
            @Override
            public void check(JavaClass clazz, ConditionEvents events) {
                for (JavaConstructor ctor : clazz.getConstructors()) {
                    int n = ctor.getRawParameterTypes().size();
                    if (n > ceiling) {
                        events.add(SimpleConditionEvent.violated(
                                clazz, clazz.getSimpleName() + " constructor has " + n
                                        + " parameters (> " + ceiling + ")"));
                    }
                }
            }
        };
        classes()
                .that().resideInAPackage("..application.assistant..")
                .should(atMostCtorParams)
                .check(CLASSES);
    }

    @Test
    void publicAssistantModelsAreIndependentOfJpa() {
        noClasses().that().haveFullyQualifiedName("ru.hgd.sdlc.domain.assistant.AssistantConversationEntity")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.assistant.AssistantProposalEntity")
                .should().dependOnClassesThat().resideInAPackage("jakarta.persistence..")
                .check(CLASSES);
    }

    @Test
    void assistantPersistenceIsPrivateToAssistant() {
        for (String repository : java.util.List.of("AssistantConversationRepository", "AssistantChatMessageRepository",
                "AssistantProposalRepository", "AssistantConversationOwnerStore", "AssistantConversationCleanup")) {
            noClasses().that(DescribedPredicate.not(journalReader())).and().resideOutsideOfPackages(
                            "ru.hgd.sdlc.application.assistant..",
                            "ru.hgd.sdlc.adapters.persistence.assistant..",
                            "ru.hgd.sdlc.bootstrap.assistant..")
                    .should().dependOnClassesThat().haveFullyQualifiedName("ru.hgd.sdlc.application.assistant.port.out." + repository)
                    .check(CLASSES);
        }
    }

    @Test
    void publicProjectModelsAreIndependentOfJpa() {
        noClasses().that().haveFullyQualifiedName("ru.hgd.sdlc.domain.project.Project")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.project.ProjectRepositoryEntity")
                .should().dependOnClassesThat().resideInAPackage("jakarta.persistence..")
                .check(CLASSES);
    }

    @Test
    void projectRepositoriesArePrivateToProjects() {
        noClasses().that(DescribedPredicate.not(journalReader())).and().resideOutsideOfPackages(
                        "ru.hgd.sdlc.application.project..",
                        "ru.hgd.sdlc.adapters.persistence.project..",
                        "ru.hgd.sdlc.bootstrap.projects..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "ru.hgd.sdlc.application.project.port.out.ProjectRepository")
                .check(CLASSES);
        noClasses().that(DescribedPredicate.not(journalReader())).and().resideOutsideOfPackages(
                        "ru.hgd.sdlc.application.project..",
                        "ru.hgd.sdlc.adapters.persistence.project..",
                        "ru.hgd.sdlc.bootstrap.projects..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository")
                .check(CLASSES);
        noClasses().that(DescribedPredicate.not(journalReader())).and().resideOutsideOfPackages(
                        "ru.hgd.sdlc.application.project..",
                        "ru.hgd.sdlc.adapters.persistence.project..",
                        "ru.hgd.sdlc.bootstrap.projects..")
                .should().dependOnClassesThat().resideInAPackage("ru.hgd.sdlc.adapters.persistence.project..")
                .check(CLASSES);
    }

    @Test
    void catalogAndIntegrationPublicModelsAreDetached() {
        Set<String> models = Set.of(
                "ru.hgd.sdlc.domain.catalog.workflow.FlowVersion",
                "ru.hgd.sdlc.domain.catalog.skill.SkillVersion",
                "ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity",
                "ru.hgd.sdlc.domain.catalog.skill.TagEntity",
                "ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion",
                "ru.hgd.sdlc.domain.publication.PublicationRequest",
                "ru.hgd.sdlc.domain.publication.PublicationJob",
                "ru.hgd.sdlc.domain.publication.PublicationApproval",
                "ru.hgd.sdlc.domain.settings.ScmProviderConfig",
                "ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity",
                "ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity",
                "ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity");
        models.forEach(name -> assertTrue(CLASSES.contain(name), name));
        noClasses().that(named("public catalog and integration models", models))
                .should().dependOnClassesThat().resideInAPackage("jakarta.persistence..")
                .check(CLASSES);
    }

    @Test
    void catalogPersistenceIsPrivateToCatalogAndAuthoring() {
        String catalog = moduleOrigin(CLASSES.get("ru.hgd.sdlc.domain.catalog.workflow.FlowVersion"));
        String authoring = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.settings.CatalogUpsertService"));
        Set<String> repositories = Set.of(
                "ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository",
                "ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository",
                "ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository",
                "ru.hgd.sdlc.application.publication.port.out.PublicationRepository");
        noClasses().that(outsideModules(Set.of(catalog, authoring)).and(DescribedPredicate.not(journalReader())))
                .should().dependOnClassesThat(named("catalog repositories", repositories)).check(CLASSES);
        noClasses().that(outsideModules(Set.of(catalog)))
                .should().dependOnClassesThat().resideInAnyPackage(
                        "ru.hgd.sdlc.adapters.persistence.catalog..", "ru.hgd.sdlc.adapters.persistence.publication..")
                .check(CLASSES);
    }

    @Test
    void integrationPersistenceIsPrivateToIntegrations() {
        String integrations = moduleOrigin(CLASSES.get("ru.hgd.sdlc.domain.settings.ScmProviderConfig"));
        Set<String> repositories = Set.of(
                "ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository",
                "ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository",
                "ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository",
                "ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository",
                "ru.hgd.sdlc.adapters.persistence.externalgate.ExternalAdapterConfigJpaRepository",
                "ru.hgd.sdlc.adapters.persistence.externalgate.ExternalAdapterPersistenceEntity",
                "ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigJpaRepository",
                "ru.hgd.sdlc.adapters.persistence.settings.ScmProviderPersistenceEntity",
                "ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsJpaRepository",
                "ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretJpaRepository",
                "ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingPersistenceEntity",
                "ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretPersistenceEntity");
        repositories.forEach(name -> assertTrue(CLASSES.contain(name), name));
        noClasses().that(outsideModules(Set.of(integrations)).and(DescribedPredicate.not(journalReader())))
                .should().dependOnClassesThat(named("integration persistence", repositories)).check(CLASSES);
    }

    @Test
    void secretStoreImplementationIsPrivateToRuntimeComposition() {
        String composition = moduleOrigin(CLASSES.get("ru.hgd.sdlc.bootstrap.secret.EncryptedDbSecretStore"));
        noClasses().that(outsideModules(Set.of(composition)))
                .should().dependOnClassesThat().resideInAPackage("ru.hgd.sdlc.bootstrap.secret..")
                .check(CLASSES);
    }

    @Test
    void notificationPersistenceIsPrivateToNotifications() {
        String notifications = moduleOrigin(CLASSES.get("ru.hgd.sdlc.domain.webhook.OutboundHookEntity"));
        Set<String> privateTypes = Set.of(
                "ru.hgd.sdlc.application.webhook.port.out.WebhookRepository",
                "ru.hgd.sdlc.application.webhook.port.out.NotificationOutboxPort",
                "ru.hgd.sdlc.domain.webhook.OutboundHookEntity",
                "ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity",
                "ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity");
        noClasses().that(outsideModules(Set.of(notifications)).and(DescribedPredicate.not(journalReader())))
                .should().dependOnClassesThat(named("notification persistence", privateTypes)).check(CLASSES);
        noClasses().that(outsideModules(Set.of(notifications)))
                .should().dependOnClassesThat().resideInAPackage("ru.hgd.sdlc.adapters.persistence.webhook..")
                .check(CLASSES);
    }

    @Test
    void apiAndPhysicalProcessAdaptersUseRunStateContracts() {
        String api = moduleOrigin(CLASSES.get(WorkerHttpClient.class));
        Set<String> repositories = Set.of(
                "ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository",
                "ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository",
                "ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository");
        noClasses().that(new DescribedPredicate<JavaClass>("API or physical process adapter") {
                    @Override public boolean test(JavaClass type) {
                        return (moduleOrigin(type).equals(api) && !journalReader().test(type))
                                || type.getName().startsWith("ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter")
                                || type.getName().startsWith("ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager");
                    }
                })
                .should().dependOnClassesThat(named("Run persistence", repositories)).check(CLASSES);
    }

    @Test
    void acpRuntimeBoundaryUsesDetachedLaunchAndAttemptState() {
        Set<String> managed = Set.of(
                "ru.hgd.sdlc.domain.execution.RunEntity",
                "ru.hgd.sdlc.domain.execution.NodeExecutionEntity");
        noClasses().that(new DescribedPredicate<JavaClass>("ACP port or physical ACP adapter") {
                    @Override public boolean test(JavaClass type) {
                        String name = type.getName();
                        return name.startsWith("ru.hgd.sdlc.adapters.plugin.agent.acp.")
                                || name.startsWith("ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort")
                                || name.startsWith("ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort");
                    }
                })
                .should().dependOnClassesThat(named("managed execution entities", managed)).check(CLASSES);
    }

    private static DescribedPredicate<JavaClass> named(String description, Set<String> names) {
        return new DescribedPredicate<>(description) {
            @Override public boolean test(JavaClass type) {
                return names.contains(type.getName());
            }
        };
    }

    @Test
    void journalReadsOwnersThroughPortsOnly() {
        JOURNAL_READERS.forEach(name -> assertTrue(CLASSES.contain(name), name));
        noClasses().that(journalReader())
                .should().dependOnClassesThat().resideInAnyPackage(
                        "ru.hgd.sdlc.adapters.persistence..", "ru.hgd.sdlc.adapters.plugin..")
                .check(CLASSES);
    }

    /**
     * Readers of the activity journal: to tell who acted they read the owners' repositories. The journal does
     * not read the owners' persistence to name an object or project its change: an event carries only the facts
     * of the request itself. Together with the composition they are the only classes outside an owner that may
     * use its repository ports; {@link #journalReadsOwnersThroughPortsOnly()} keeps them on the ports.
     */
    private static final Set<String> JOURNAL_READERS = Set.of(
            "ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor",
            // логин отклонённого до службы входа: журнал сам узнаёт, называет ли тот учётную запись
            "ru.hgd.sdlc.adapters.rest.auth.LoginFailureJournal",
            "ru.hgd.sdlc.application.useractivity.service.DefaultUserActivityRecorder",
            // признак повтора команды: идемпотентный совет контрольной плоскости читает квитанции, журнал читает только признак
            "ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect");

    /**
     * HTTP- и REST-адаптеры журнала принадлежат модулю журнала вместе с сервлетной обвязкой; в контрольной
     * плоскости и общей сборке ролей остаётся только то, что её вызывает. Пакеты при этом неизменны,
     * поэтому исключения по именам читателей журнала действуют, где бы класс ни лежал.
     */
    @Test
    void journalHttpAdaptersBelongToTheJournalModule() {
        String journal = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.useractivity.service.UserActivityWriter"));
        String contracts = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder"));
        List<String> elsewhere = new ArrayList<>();
        for (String name : JOURNAL_HTTP_ADAPTERS) {
            String origin = moduleOrigin(CLASSES.get(name));
            if (!journal.equals(origin)) {
                elsewhere.add(name + " in " + origin);
            }
        }
        if (!contracts.equals(moduleOrigin(CLASSES.get("ru.hgd.sdlc.adapters.http.useractivity.ActivityJournal")))) {
            elsewhere.add("ActivityJournal outside the journal contracts");
        }
        assertTrue(elsewhere.isEmpty(), () -> "journal HTTP adapters outside the journal module: " + elsewhere);
    }

    /**
     * Общая цепочка безопасности — ядро и общая сборка ролей — знает журнал действий только по двум портам
     * ядра: сообщениям об аутентификации и расширению цепочки. Ни типов журнала, ни его обработчиков вне
     * модулей журнала: worker, где журнала нет, получает ту же цепочку без единой ссылки на него.
     */
    @Test
    void sharedSecurityChainDoesNotDependOnTheJournal() {
        Set<String> chain = Set.of(
                moduleOrigin(existing("ru.hgd.sdlc.adapters.http.auth.AuthenticationEvents")),
                moduleOrigin(existing(RuntimeCompositionConfiguration.class.getName())));

        noClasses().that(insideModules(chain))
                .should().dependOnClassesThat(insideModules(journalModules()))
                .check(CLASSES);
    }

    /**
     * Внутренние порты журнала — контракты между его же классами, бизнес-код их не знает: порт архива,
     * приёмник событий, порты целостности, аренды работы и транзакции соединяют службы журнала с адаптерами
     * его хранилища — в хранилище журнала пишет и читает он сам. Порт чтения {@code UserActivityRepository} внутренним не
     * объявлен — им пользуются и проверки ролей.
     */
    private static final Set<String> JOURNAL_INTERNAL_PORTS = Set.of(
            "ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort",
            "ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink",
            "ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease",
            "ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions");

    private static final List<String> JOURNAL_HTTP_ADAPTERS = List.of(
            "ru.hgd.sdlc.adapters.rest.useractivity.ActivityDecisionBodyAdvice",
            "ru.hgd.sdlc.adapters.rest.useractivity.ActivityReplays",
            "ru.hgd.sdlc.adapters.rest.useractivity.ActivityRequestDetails", "ru.hgd.sdlc.adapters.rest.useractivity.ActivityRequestFacts",
            "ru.hgd.sdlc.adapters.rest.useractivity.ActivitySearchFingerprint",
            "ru.hgd.sdlc.adapters.rest.useractivity.UserActivityController", "ru.hgd.sdlc.adapters.rest.useractivity.UserActivityCsvWriter",
            "ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor",
            "ru.hgd.sdlc.adapters.rest.useractivity.UserActivityRestMapper",
            "ru.hgd.sdlc.adapters.rest.useractivity.UserActivitySettingsController",
            "ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder", "ru.hgd.sdlc.adapters.http.useractivity.ActivityErrorCodes",
            "ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts", "ru.hgd.sdlc.adapters.http.useractivity.ClientAddressResolver",
            "ru.hgd.sdlc.adapters.http.useractivity.IpLiterals", "ru.hgd.sdlc.adapters.http.useractivity.RequestRejectedRecorder",
            "ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter",
            "ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes",
            // порт отказа в доступе, контракт входа через провайдера и след способа входа — классы журнала:
            // общая цепочка безопасности знает о нём только порты ядра AuthenticationEvents и SecurityChainExtension
            "ru.hgd.sdlc.adapters.http.auth.AccessDeniedJournal", "ru.hgd.sdlc.adapters.http.auth.ProviderLoginJournal",
            "ru.hgd.sdlc.adapters.http.auth.AuthenticationTrace",
            // разбор отказов декодера (JwtRejection, JwtRejections) — тоже классы журнала
            "ru.hgd.sdlc.adapters.http.auth.JwtRejection", "ru.hgd.sdlc.adapters.http.auth.JwtRejections",
            "ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer", "ru.hgd.sdlc.adapters.http.auth.AuthJournal",
            "ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint", "ru.hgd.sdlc.adapters.http.auth.CredentialIdentifier",
            "ru.hgd.sdlc.adapters.http.auth.AuditorScopeFilter",
            "ru.hgd.sdlc.adapters.http.useractivity.AppLogStreamAccessFilter",
            "ru.hgd.sdlc.adapters.http.useractivity.ContainerRejectionJournalValve",
            "ru.hgd.sdlc.bootstrap.UserActivitySecurityConfiguration", "ru.hgd.sdlc.bootstrap.UserActivityHttpConfiguration",
            "ru.hgd.sdlc.bootstrap.UserActivityStoreConfig", "ru.hgd.sdlc.bootstrap.UserActivityRestConfiguration",
            "ru.hgd.sdlc.adapters.rest.auth.LoginFailureJournal", "ru.hgd.sdlc.bootstrap.UserActivitySchedulerConfiguration",
            "ru.hgd.sdlc.application.auth.oidc.DefaultOidcLoginJournal");

    /** Читатель топика — отдельный процесс: его сборку знает только модуль журнала, ни одна роль его не импортирует. */
    @Test
    void kafkaReaderIsWiredOnlyInsideTheJournalModule() {
        existing("ru.hgd.sdlc.bootstrap.JournalConsumerApplication");
        Set<String> reader = Set.of("ru.hgd.sdlc.bootstrap.UserActivityKafkaConsumerConfig",
                "ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer");
        noClasses().that(outsideModules(journalModules()))
                .should().dependOnClassesThat(insideTheList(reader))
                .check(CLASSES);
    }

    /** Контрольная плоскость берёт из пакета REST-адаптеров журнала только открытые контракты (user-audit-api). */
    @Test
    void controlPlaneUsesOnlyJournalContractsOfTheRestAdapterPackage() {
        String api = moduleOrigin(CLASSES.get(ApiApplication.class));
        String contracts = moduleOrigin(existing("ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder"));
        assertEquals(contracts, moduleOrigin(existing("ru.hgd.sdlc.adapters.rest.useractivity.ActivityStreamOutcome")));
        List<String> violations = new ArrayList<>();
        for (JavaClass type : CLASSES) {
            if (!api.equals(moduleOrigin(type))) {
                continue;
            }
            for (var dependency : type.getDirectDependenciesFromSelf()) {
                String target = dependency.getTargetClass().getName();
                if (target.startsWith("ru.hgd.sdlc.adapters.rest.useractivity.")
                        && !contracts.equals(moduleOrigin(CLASSES.get(target)))) {
                    violations.add(type.getName() + " -> " + target);
                }
            }
        }
        assertTrue(violations.isEmpty(), () -> "control plane imports the journal implementation: " + violations);
    }

    /**
     * Внутренние порты журнала не покидают его модули.
     */
    @Test
    void journalInternalPortsStayInsideTheJournalModules() {
        Set<String> journal = journalModules();
        for (String port : JOURNAL_INTERNAL_PORTS) {
            JavaClass contract = existing(port);
            // правило не пусто: портом пользуются, и именно классы журнала
            assertTrue(CLASSES.stream().anyMatch(insideModules(journal).and(dependsOn(contract))),
                    () -> port + " is used by no class of the journal modules");
        }
        noClasses().that(outsideModules(journal))
                .should().dependOnClassesThat(insideTheList(JOURNAL_INTERNAL_PORTS))
                .check(CLASSES);
    }

    /**
     * Журнал захватывает действия только механизмами Spring MVC (перехватчик, советы тела и ответа, фильтры)
     * и не обёртывает вызов контроллера: среди его HTTP- и REST-адаптеров нет аспекта и зависимостей от AspectJ.
     */
    @Test
    void journalHttpAdaptersAreNotAspects() {
        assertTrue(CLASSES.contain("ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor"));
        noClasses().that().resideInAnyPackage("ru.hgd.sdlc.adapters.rest.useractivity..",
                "ru.hgd.sdlc.adapters.http.useractivity..")
                .should().beAnnotatedWith("org.aspectj.lang.annotation.Aspect")
                .orShould().dependOnClassesThat().resideInAnyPackage("org.aspectj..")
                .check(CLASSES);
    }

    /** Модули журнала действий: реализация и её открытые контракты — два артефакта с общими именами пакетов. */
    private static Set<String> journalModules() {
        Set<String> journal = Set.of(
                moduleOrigin(existing("ru.hgd.sdlc.application.useractivity.service.UserActivityWriter")),
                moduleOrigin(existing("ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder")));
        // два разных артефакта: совпавшие происхождения сделали бы правило слепым к одному из модулей
        assertEquals(2, journal.size());
        return journal;
    }

    /** Класс входит в модули журнала — в реализацию или в её открытые контракты. */
    private static DescribedPredicate<JavaClass> insideModules(Set<String> origins) {
        return new DescribedPredicate<>("classes of the journal modules") {
            @Override public boolean test(JavaClass type) {
                return origins.contains(moduleOrigin(type));
            }
        };
    }

    /** Класс зависит от данного типа — от него самого или от класса, в него вложенного. */
    private static DescribedPredicate<JavaClass> dependsOn(JavaClass target) {
        Set<String> names = Set.of(target.getName());
        return new DescribedPredicate<>("classes that depend on " + target.getName()) {
            @Override public boolean test(JavaClass type) {
                return type.getDirectDependenciesFromSelf().stream()
                        .anyMatch(dependency -> insideTheList(names).test(dependency.getTargetClass()));
            }
        };
    }


    /**
     * Транзакционные сервисы не знают журнала действий: аудит ради журнала в транзакции домена не пишется,
     * журнал пишут явные точки подключения контрольной плоскости. Правило без исключений и по всем модулям:
     * транзакционному сервису не нужен ни один из пакетов журнала.
     */
    @Test
    void transactionServicesDoNotKnowTheJournal() {
        List<String> services = CLASSES.stream().filter(transactionService()).map(JavaClass::getName).toList();
        // правило проверяет не пустоту и не один модуль: транзакционные сервисы есть и в оркестрации, и в каталоге
        assertTrue(services.containsAll(List.of(
                "ru.hgd.sdlc.application.execution.GateTxService",
                "ru.hgd.sdlc.application.execution.NodeExecutionTxService",
                "ru.hgd.sdlc.application.publication.PublicationTxService")),
                () -> "transaction services are not found: " + services);
        noClasses().that(transactionService())
                .should().dependOnClassesThat(journalContract())
                .check(CLASSES);
    }

    /**
     * Классы обоих артефактов оркестрации не знают журнала действий: шедулер и службы запуска журнал не
     * пишут, их итоги журнал узнаёт на уровне HTTP. Правило без исключений; проверка не пуста — классы
     * есть в каждом из двух артефактов.
     */
    @Test
    void orchestrationDoesNotKnowTheJournal() {
        Set<String> artifacts = orchestrationArtifacts();
        for (String artifact : artifacts) {
            assertTrue(CLASSES.stream().anyMatch(inArtifacts(Set.of(artifact))),
                    () -> "no classes of the orchestration artifact " + artifact);
        }
        noClasses().that(inArtifacts(artifacts))
                .should().dependOnClassesThat(journalContract())
                .check(CLASSES);
    }

    /**
     * Артефакты оркестрации — модуль и его артефакт выполнения. Пакет {@code ru.hgd.sdlc.application.execution}
     * у них общий, поэтому модуль узнаётся по происхождению класса, а не по пакету.
     */
    private static Set<String> orchestrationArtifacts() {
        Set<String> artifacts = Set.of(
                moduleOrigin(existing("ru.hgd.sdlc.application.execution.GateTxService")),
                moduleOrigin(existing("ru.hgd.sdlc.application.execution.NodeExecutionTxService")));
        // два разных артефакта: совпавшие происхождения сделали бы правила слепыми к одному из модулей
        assertEquals(2, artifacts.size());
        return artifacts;
    }

    /** Класс main-кода по имени: отсутствующее имя делает правило пустым, поэтому проверка на нём и останавливается. */
    private static JavaClass existing(String name) {
        assertTrue(CLASSES.contain(name), name);
        return CLASSES.get(name);
    }


    private static DescribedPredicate<JavaClass> inArtifacts(Set<String> artifacts) {
        return new DescribedPredicate<>("classes of the orchestration artifacts") {
            @Override public boolean test(JavaClass type) {
                return artifacts.contains(moduleOrigin(type));
            }
        };
    }

    /** Транзакционный сервис: само имя класса или имя класса, в который он вложен, оканчивается на {@code TxService}. */
    private static DescribedPredicate<JavaClass> transactionService() {
        return new DescribedPredicate<>("transaction service") {
            @Override public boolean test(JavaClass type) {
                String name = type.getName();
                return type.getPackageName().startsWith("ru.hgd.sdlc.application.")
                        && Arrays.stream(name.split("\\$", -1)).anyMatch(part -> part.endsWith("TxService"));
            }
        };
    }

    /** Контракты журнала действий и его HTTP- и REST-адаптеры. */
    private static DescribedPredicate<JavaClass> journalContract() {
        return new DescribedPredicate<>("activity journal") {
            @Override public boolean test(JavaClass type) {
                String name = type.getName();
                return name.startsWith("ru.hgd.sdlc.application.useractivity.")
                        || name.startsWith("ru.hgd.sdlc.adapters.http.useractivity.")
                        || name.startsWith("ru.hgd.sdlc.adapters.rest.useractivity.");
            }
        };
    }

    /** Класс входит в список сам или тем классом верхнего уровня, в который вложен. */
    private static DescribedPredicate<JavaClass> insideTheList(Set<String> names) {
        return new DescribedPredicate<>("listed classes") {
            @Override public boolean test(JavaClass type) {
                String name = type.getName();
                int nested = name.indexOf('$');
                return names.contains(nested < 0 ? name : name.substring(0, nested));
            }
        };
    }

    private static DescribedPredicate<JavaClass> journalReader() {
        return new DescribedPredicate<>("activity journal reader") {
            @Override public boolean test(JavaClass type) {
                String name = type.getName();
                return JOURNAL_READERS.stream().anyMatch(reader -> name.equals(reader) || name.startsWith(reader + "$"));
            }
        };
    }

    private static DescribedPredicate<JavaClass> outsideModules(Set<String> allowedOrigins) {
        return new DescribedPredicate<>("outside the owning module artifacts") {
            @Override public boolean test(JavaClass type) {
                return !allowedOrigins.contains(moduleOrigin(type));
            }
        };
    }

    private static String moduleOrigin(JavaClass type) {
        return type.getSource().map(source -> {
            String uri = source.getUri().toString();
            int resourceStart = uri.lastIndexOf("/ru/hgd/sdlc/");
            return resourceStart >= 0 ? uri.substring(0, resourceStart + 1) : uri;
        }).orElse("");
    }

    @Test
    void observabilityUsesPublicOrchestrationContracts() throws IOException {
        String observability = moduleOrigin(CLASSES.get(
                "ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability"));
        String orchestration = moduleOrigin(CLASSES.get(RunEntity.class));
        String orchestrationApi = moduleOrigin(CLASSES.get(
                "ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries"));
        noClasses().that(DescribedPredicate.not(outsideModules(Set.of(observability))))
                .should().dependOnClassesThat(DescribedPredicate.not(outsideModules(Set.of(orchestration))))
                .check(CLASSES);

        for (String dto : Set.of("AcpRuntimeStatusSnapshot", "AcpRuntimeStatusSnapshot$Pool",
                "AcpRuntimeStatusSnapshot$ProcessSnapshot", "DiskSpaceInfo")) {
            String className = "ru.hgd.sdlc.application.execution.result." + dto;
            assertEquals(orchestrationApi, moduleOrigin(CLASSES.get(className)));
            String classResource = className.replace('.', '/') + ".class";
            assertEquals(1, Collections.list(getClass().getClassLoader().getResources(classResource)).size(), className);
        }
    }

    @Test
    void runtimeSettingsUsesModelCatalogOwnerPorts() {
        String settings = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.settings.FirstRunDefaultModel"));
        String orchestration = moduleOrigin(CLASSES.get(RunEntity.class));
        for (String contract : Set.of("CodingAgentCheckQueries", "CodingAgentModelQueries",
                "CodingAgentModelCatalogCommands")) {
            assertEquals(orchestration, moduleOrigin(CLASSES.get(
                    "ru.hgd.sdlc.application.execution.port.in." + contract)));
        }
        Set<String> internalTypes = Set.of(
                "ru.hgd.sdlc.application.execution.service.CodingAgentCheckService",
                "ru.hgd.sdlc.application.execution.service.RunModelResolutionService",
                "ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore",
                "ru.hgd.sdlc.adapters.persistence.execution.WorkerModelCatalogStoreImpl");
        noClasses().that(DescribedPredicate.not(outsideModules(Set.of(settings))))
                .should().dependOnClassesThat(new DescribedPredicate<JavaClass>("internal model catalog types") {
                    @Override public boolean test(JavaClass type) {
                        return internalTypes.stream().anyMatch(name -> type.getName().equals(name)
                                || type.getName().startsWith(name + "$"));
                    }
                })
                .check(CLASSES);
    }

    @Test
    void managedEntitiesArePrivateToTheirOwningDomain() {
        String orchestration = moduleOrigin(CLASSES.get(RunEntity.class));
        String execution = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.execution.service.RunStepService"));
        var entitiesByOrigin = CLASSES.stream()
                .filter(type -> type.isAnnotatedWith(jakarta.persistence.Entity.class))
                .collect(Collectors.groupingBy(ArchitectureTest::moduleOrigin,
                        Collectors.mapping(JavaClass::getName, Collectors.toSet())));
        assertTrue(entitiesByOrigin.containsKey(orchestration));
        assertTrue(entitiesByOrigin.size() > 1);
        entitiesByOrigin.forEach((origin, managedTypes) -> {
            Set<String> ownerArtifacts = origin.equals(orchestration) ? Set.of(origin, execution) : Set.of(origin);
            noClasses().that(outsideModules(ownerArtifacts).and(DescribedPredicate.not(journalReader())))
                    .should().dependOnClassesThat(named("entities owned by " + origin, managedTypes))
                    .check(CLASSES);
        });
    }

    @Test
    void businessRepositoryPortsArePrivateToTheirOwner() {
        String orchestration = moduleOrigin(CLASSES.get(RunEntity.class));
        String execution = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.execution.service.RunStepService"));
        String catalog = moduleOrigin(CLASSES.get("ru.hgd.sdlc.domain.catalog.workflow.FlowVersion"));
        String authoring = moduleOrigin(CLASSES.get("ru.hgd.sdlc.application.settings.CatalogUpsertService"));
        var repositoriesByOrigin = CLASSES.stream()
                .filter(type -> type.getPackageName().contains(".port.out")
                        && type.getSimpleName().endsWith("Repository"))
                .collect(Collectors.groupingBy(ArchitectureTest::moduleOrigin,
                        Collectors.mapping(JavaClass::getName, Collectors.toSet())));
        assertTrue(repositoriesByOrigin.get(orchestration)
                .contains("ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository"));
        var extendedOwnerArtifacts = java.util.Map.of(
                orchestration, Set.of(orchestration, execution),
                catalog, Set.of(catalog, authoring));
        repositoriesByOrigin.forEach((origin, repositoryPorts) -> {
            Set<String> ownerArtifacts = extendedOwnerArtifacts.getOrDefault(origin, Set.of(origin));
            noClasses().that(new DescribedPredicate<JavaClass>("outside the owner and role composition") {
                        @Override public boolean test(JavaClass type) {
                            return !ownerArtifacts.contains(moduleOrigin(type))
                                    && !type.getPackageName().startsWith("ru.hgd.sdlc.bootstrap")
                                    && !journalReader().test(type);
                        }
                    })
                    .should().dependOnClassesThat(named("repository ports owned by " + origin, repositoryPorts))
                    .check(CLASSES);
        });
    }

    @Test
    void settingsConsumersUseReadAndCommandPorts() {
        String repository = "ru.hgd.sdlc.application.settings.port.out.SettingsRepository";
        String configuration = moduleOrigin(CLASSES.get(repository));
        noClasses().that(outsideModules(Set.of(configuration)))
                .should().dependOnClassesThat(named("settings store repository", Set.of(repository)))
                .check(CLASSES);
    }

    @Test
    void compositionAndSharedKernelDoNotOwnBusinessPersistence() {
        String composition = moduleOrigin(CLASSES.get(ru.hgd.sdlc.bootstrap.RuntimeCompositionConfiguration.class));
        String shared = moduleOrigin(CLASSES.get(ru.hgd.sdlc.domain.shared.ValidationException.class));
        DescribedPredicate<JavaClass> technicalModules = new DescribedPredicate<>("composition or shared kernel") {
            @Override public boolean test(JavaClass type) {
                return Set.of(composition, shared).contains(moduleOrigin(type))
                        && !Set.of("ru.hgd.sdlc.bootstrap.secret.SecretStoreEntry",
                                "ru.hgd.sdlc.bootstrap.secret.SecretStoreJpaRepository").contains(type.getName());
            }
        };
        noClasses().that(technicalModules).should().beAnnotatedWith(jakarta.persistence.Entity.class).check(CLASSES);
        noClasses().that(technicalModules).should().beAssignableTo(Repository.class)
                .check(CLASSES);
    }

    @Test
    void publicIdentityModelsAreIndependentOfJpa() {
        noClasses().that().haveFullyQualifiedName("ru.hgd.sdlc.domain.auth.User")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.auth.AuthSession")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.auth.ApiKeyEntity")
                .or().haveFullyQualifiedName("ru.hgd.sdlc.domain.team.Team")
                .should().dependOnClassesThat().resideInAPackage("jakarta.persistence..")
                .check(CLASSES);
    }

    @Test
    void identityPersistenceIsPrivateToIdentity() {
        noClasses().that(DescribedPredicate.not(journalReader())).and().resideOutsideOfPackages(
                        "ru.hgd.sdlc.application.auth..",
                        "ru.hgd.sdlc.application.team..",
                        "ru.hgd.sdlc.adapters.persistence.auth..",
                        "ru.hgd.sdlc.adapters.persistence.team..",
                        "ru.hgd.sdlc.bootstrap.identity..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "ru.hgd.sdlc.application.auth.port.out..",
                        "ru.hgd.sdlc.application.team.port.out..",
                        "ru.hgd.sdlc.adapters.persistence.auth..",
                        "ru.hgd.sdlc.adapters.persistence.team..")
                .check(CLASSES);
    }

    @Test
    void securityConfigurationUsesIdentityAuthorization() {
        String security = "ru.hgd.sdlc.bootstrap.SecurityConfig";
        classes().that().haveFullyQualifiedName(security)
                .should().dependOnClassesThat().haveFullyQualifiedName(IdentityAuthorization.class.getName())
                .check(CLASSES);
        noClasses().that().haveFullyQualifiedName(security)
                .should().dependOnClassesThat(named("execution authorization", Set.of(
                        AuthorizationService.class.getName(), AuthorizeUseCase.class.getName(),
                        AuthorizationViews.class.getName(), RunAccess.class.getName())))
                .check(CLASSES);
    }

    @Test
    void projectAccessPolicyBelongsToProjects() {
        assertFalse(ProjectAccess.class.isAssignableFrom(RunAccess.class));
        Set<String> projectMethods = Arrays.stream(ProjectAccess.class.getMethods())
                .map(java.lang.reflect.Method::getName)
                .filter(name -> !name.equals("isPlatformOperator"))
                .collect(Collectors.toSet());
        for (Class<?> contract : Set.of(RunAccess.class, AuthorizeUseCase.class,
                AuthorizationViews.class, AuthorizationService.class)) {
            assertTrue(Arrays.stream(contract.getMethods()).noneMatch(method -> projectMethods.contains(method.getName())),
                    "Project-specific operation in " + contract.getName());
        }
        String owner = moduleOrigin(CLASSES.get(ProjectAccess.class));
        assertEquals(owner, moduleOrigin(CLASSES.get(ProjectAuthorization.class)));
        noClasses().that(outsideModules(Set.of(owner)))
                .should().dependOnClassesThat().haveFullyQualifiedName(ProjectAuthorization.class.getName())
                .check(CLASSES);
        assertEquals(Set.of(ProjectAuthorization.class.getName()), CLASSES.stream()
                .filter(type -> !type.isInterface() && type.isAssignableTo(ProjectAccess.class))
                .map(JavaClass::getName).collect(Collectors.toSet()));
    }

    @Test
    void projectAuthorizationConsumersUseTheOwnerPort() {
        Set<String> pureProjectConsumers = Set.of(
                "ProjectMcpSettingsController", "ExternalGateAdapterController", "ExternalGatePreflightService",
                "RunModelPreflightService", "RunMcpPreflightService", "RunCreationFacade", "RunCreationController",
                "BenchmarkDefinitionController", "BenchmarkBasketController", "BenchmarkCommandController",
                "BenchmarkRunReadController", "BenchmarkRunDeletionController", "BenchmarkReportReadController",
                "ProjectPageContextResolver", "BenchPageContextResolver", "BenchmarkAssistantRunReader",
                "ProjectLaunchProfileService", "BenchmarkSourceAccess", "BenchmarkJudgeLogLookup",
                "RunCreationPreparationService");
        Set<String> mixedConsumers = Set.of("ProjectController", "WebhookController", "RunScheduleController",
                "RunStreamAccess", "RunContextFetcher", "RunScopePageContextResolver", "AuthorizationService");
        Set<String> expectedConsumers = new java.util.HashSet<>(pureProjectConsumers);
        expectedConsumers.addAll(mixedConsumers);
        Set<String> actualConsumers = CLASSES.stream()
                .filter(type -> expectedConsumers.contains(type.getSimpleName()))
                .filter(type -> type.getMethodCallsFromSelf().stream()
                        .anyMatch(call -> call.getTargetOwner().getName().equals(ProjectAccess.class.getName())))
                .map(JavaClass::getSimpleName).collect(Collectors.toSet());
        assertEquals(expectedConsumers, actualConsumers);
        noClasses().that(new DescribedPredicate<JavaClass>("project-only authorization consumers") {
                    @Override public boolean test(JavaClass type) {
                        return pureProjectConsumers.contains(type.getSimpleName());
                    }
                })
                .should().dependOnClassesThat(named("execution authorization", Set.of(
                        AuthorizationService.class.getName(), AuthorizeUseCase.class.getName(),
                        AuthorizationViews.class.getName(), RunAccess.class.getName())))
                .check(CLASSES);
    }

    @Test
    void globalHttpErrorHandlingMustNotDependOnAssistantExecution() {
        noClasses()
                .that().haveSimpleName("GlobalExceptionHandler")
                .should().dependOnClassesThat()
                .resideInAPackage("ru.hgd.sdlc.application.assistant..")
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
    void analyticsAdaptersUsePortsAndOwnTheirTransportModels() {
        noClasses().that().resideInAPackage("ru.hgd.sdlc.adapters.rest.analytics..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "ru.hgd.sdlc.adapters.rest.project..",
                        "ru.hgd.sdlc.application.analytics",
                        "ru.hgd.sdlc.application.project.service..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("ru.hgd.sdlc.application.analytics.result..")
                .should().dependOnClassesThat().resideInAnyPackage("com.fasterxml..")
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
