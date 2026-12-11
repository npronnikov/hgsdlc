package ru.hgd.sdlc.bootstrap;

import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.stereotype.Controller;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.rest.runtime.WorkerDrainController;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterSecretCleanupJob;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchWorker;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCallbackResolver;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;

import java.util.Set;

final class ApplicationRoleComponentFilter implements TypeFilter, EnvironmentAware {
    private static final String PUBLIC_REST_PACKAGE = "ru.hgd.sdlc.adapters.rest.";
    private static final Set<String> STANDALONE_COMPONENTS = Set.of(
            E2eStubCodingAgentSeed.class.getName(), StaticFrontendController.class.getName());
    private static final Set<String> PUBLIC_INITIALIZERS = Set.of(
            InitialAdminBootstrap.class.getName(),
            SeedUserInitializer.class.getName(),
            CatalogSettingsSeedInitializer.class.getName());
    private static final Set<String> RUNTIME_BACKGROUND_COMPONENTS = Set.of(
            AcpCapacityScheduler.class.getName(),
            AcpProcessSweeper.class.getName(),
            BenchmarkEvidenceService.class.getName(),
            OwnedBenchmarkDispatcher.class.getName(),
            OwnedBenchmarkEvidenceService.class.getName(),
            OwnedBenchmarkGateDispatch.class.getName(),
            OwnedBenchmarkJudge.class.getName(),
            ExternalAdapterSecretCleanupJob.class.getName(),
            ExternalGateDispatchWorker.class.getName(),
            OwnedExternalGateCallbackResolver.class.getName(),
            OwnedExternalGateWork.class.getName(),
            OwnedExternalGateWorker.class.getName(),
            PublicationPrPollService.class.getName(),
            RunScheduleDispatchJob.class.getName(),
            RunWorkspaceCleanupJob.class.getName(),
            RuntimeExecutorSizing.class.getName(),
            RuntimeRecoveryInitializer.class.getName(),
            RuntimeSchedulingConfig.class.getName(),
            ServerMetricSamplerJob.class.getName());

    // These jobs read or mutate Runs globally. Owned dispatch replaces ACP promotion, and the
    // other jobs need their own owner/leader scopes before they can run in a managed worker.
    private static final Set<String> GLOBAL_RUN_JOBS = Set.of(
            AcpCapacityScheduler.class.getName(),
            ExternalGateDispatchWorker.class.getName(),
            ExternalGatePollingWorker.class.getName(),
            RunScheduleDispatchJob.class.getName(),
            RunWorkspaceCleanupJob.class.getName());

    private ApplicationRole role;
    private boolean ownedRuntime;
    private boolean workerSchema;

    @Override
    public void setEnvironment(Environment environment) {
        role = ApplicationRole.read(environment);
        ownedRuntime = WorkerExecutionMode.from(environment).managed();
        workerSchema = WorkerExecutionMode.from(environment).schemaV2();
    }

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
        String name = reader.getClassMetadata().getClassName();
        if (!workerSchema && name.equals(WorkerDrainController.class.getName())) {
            return true;
        }
        if (workerSchema && name.equals(RunScheduleDispatchJob.class.getName())) {
            return role == ApplicationRole.API;
        }
        if (role == ApplicationRole.STANDALONE) {
            return ownedRuntime && (GLOBAL_RUN_JOBS.contains(name) || name.equals(RuntimeRecoveryInitializer.class.getName()));
        }
        if (STANDALONE_COMPONENTS.contains(name)) {
            return true;
        }
        if (role == ApplicationRole.API) {
            return RUNTIME_BACKGROUND_COMPONENTS.contains(name) || name.equals(RunCodeViewService.class.getName());
        }
        return GLOBAL_RUN_JOBS.contains(name) || PUBLIC_INITIALIZERS.contains(name)
                || (name.startsWith(PUBLIC_REST_PACKAGE)
                        && reader.getAnnotationMetadata().isAnnotated(Controller.class.getName()));
    }
}
