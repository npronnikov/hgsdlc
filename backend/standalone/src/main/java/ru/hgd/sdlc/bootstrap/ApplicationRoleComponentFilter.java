package ru.hgd.sdlc.bootstrap;

import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.stereotype.Controller;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCheckout;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCallbackResolver;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;

import java.util.Set;

final class ApplicationRoleComponentFilter implements TypeFilter, EnvironmentAware {
    private static final String PUBLIC_REST_PACKAGE = "ru.hgd.sdlc.adapters.rest.";
    private static final Set<String> STANDALONE_COMPONENTS = Set.of(
            "ru.hgd.sdlc.bootstrap.E2eStubCodingAgentSeed", StaticFrontendController.class.getName());
    private static final Set<String> PUBLIC_INITIALIZERS = Set.of(
            InitialAdminBootstrap.class.getName(),
            SeedUserInitializer.class.getName(),
            CatalogSettingsSeedInitializer.class.getName());
    private static final Set<String> RUNTIME_BACKGROUND_COMPONENTS = Set.of(
            AssistantAcpAdapter.class.getName(),
            AssistantAcpSessionStore.class.getName(),
            GateAskService.class.getName(),
            GateConversationAcpAdapter.class.getName(),
            "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler",
            OwnedBenchmarkCheckout.class.getName(),
            OwnedBenchmarkDispatcher.class.getName(),
            OwnedBenchmarkEvidenceService.class.getName(),
            OwnedBenchmarkGateDispatch.class.getName(),
            OwnedBenchmarkJudge.class.getName(),
            "ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchWorker",
            OwnedExternalGateCallbackResolver.class.getName(),
            OwnedExternalGateWork.class.getName(),
            OwnedExternalGateWorker.class.getName(),
            OwnedRunStartupRecovery.class.getName(),
            RunScheduleDispatchJob.class.getName(),
            RuntimeExecutorSizing.class.getName(),
            "ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer",
            RuntimeSchedulingConfig.class.getName());

    // These jobs read or mutate Runs globally. Owned dispatch replaces ACP promotion, and the
    // other jobs need their own owner/leader scopes before they can run in a managed worker.
    private static final Set<String> GLOBAL_RUN_JOBS = Set.of(
            "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler",
            "ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchWorker",
            "ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker",
            RunScheduleDispatchJob.class.getName());

    private static final Set<String> API_CATALOG_COMPONENTS = Set.of(
            PublicationPrPollService.class.getName(),
            "ru.hgd.sdlc.application.publication.PublicationPipeline",
            "ru.hgd.sdlc.application.publication.CatalogGitClient",
            "ru.hgd.sdlc.application.publication.CatalogYamlWriter",
            "ru.hgd.sdlc.application.settings.CatalogService",
            "ru.hgd.sdlc.application.settings.CatalogGitCommands",
            "ru.hgd.sdlc.application.settings.CatalogUpsertService",
            "ru.hgd.sdlc.application.settings.CatalogValidationService");

    private ApplicationRole role;
    private boolean ownedRuntime;
    private boolean workerSchema;
    private boolean legacyScheduler;

    @Override
    public void setEnvironment(Environment environment) {
        role = ApplicationRole.read(environment);
        ownedRuntime = WorkerExecutionMode.from(environment).managed();
        workerSchema = WorkerExecutionMode.from(environment).schemaV2();
        legacyScheduler = ru.hgd.sdlc.bootstrap.scheduling.SystemJobs.legacyTimers(environment);
    }

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
        String name = reader.getClassMetadata().getClassName();
        if (name.equals(OwnedAcpAttemptStart.class.getName())) {
            return role == ApplicationRole.API || !ownedRuntime;
        }
        if (!legacyScheduler && name.equals(RunScheduleDispatchJob.class.getName())) return true;
        if (workerSchema && name.equals(RunScheduleDispatchJob.class.getName())) {
            return role == ApplicationRole.API;
        }
        if (role == ApplicationRole.STANDALONE) {
            return ownedRuntime && (GLOBAL_RUN_JOBS.contains(name) || name.equals("ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer"));
        }
        if (STANDALONE_COMPONENTS.contains(name)) {
            return true;
        }
        if (role == ApplicationRole.API) {
            return RUNTIME_BACKGROUND_COMPONENTS.contains(name)
                    || (workerSchema && name.equals(DebugContinuationService.class.getName()));
        }
        return GLOBAL_RUN_JOBS.contains(name) || PUBLIC_INITIALIZERS.contains(name) || API_CATALOG_COMPONENTS.contains(name)
                || (name.startsWith(PUBLIC_REST_PACKAGE)
                        && reader.getAnnotationMetadata().isAnnotated(Controller.class.getName()));
    }
}
