from argparse import ArgumentParser
from io import BytesIO
from hashlib import sha256
from re import MULTILINE, findall
from os import environ
from zipfile import ZipFile

CLASSES = "BOOT-INF/classes/"
LIBRARIES = "BOOT-INF/lib/"
PACKAGE = "ru/hgd/sdlc/"
EXPECTED_COMMIT = environ.get("HGSDLC_EXPECTED_BUILD_COMMIT")
CHANGELOGS = {
    "db.changelog-master.yaml",
    "db.changelog-before-cluster.yaml",
    "140-worker-execution-v2-cutover.sql",
    "143-worker-execution-v2-preserve-history.sql",
    "144-worker-operator-shutdown.sql",
    "149-catalog-execution-snapshots.sql",
    "150-catalog-operation-lease.sql",
    "151-remove-worker-catalog-owner.sql",
    "152-run-read-revisions.sql",
    "153-scheduler-journal.sql",
    "154-notification-deliveries.sql",
    "155-idempotency-actor-user-id.sql",
    "156-benchmark-report-revision.sql",
}
# The activity journal keeps its own schema in the journal module: db/changelog/audit/** lives in
# user-audit-<version>.jar and nowhere else; every other changelog stays in database-schema-<version>.jar.
AUDIT_CHANGELOGS = {
    "db/changelog/audit/db.changelog-audit.yaml",
    "db/changelog/audit/001-audit-schema.sql",
    "db/changelog/audit/002-user-activity-events.sql",
    "db/changelog/audit/003-user-activity-event-contract.sql",
    "db/changelog/audit/004-user-activity-job-lease.sql",
    "db/changelog/audit/006-move-to-audit-schema.sql",
    "db/changelog/audit/007-user-activity-event-refs.sql",
    "db/changelog/audit/008-user-activity-event-refs-backfill.yaml",
    "db/changelog/audit/009-user-activity-quarantine.sql",
    "db/changelog/audit/010-user-activity-quarantine-payload-bytes.sql",
}
AUDIT_PREFIX = "db/changelog/audit/"
AUTH = PACKAGE + "adapters/http/auth/"
# The two ports through which the shared security chain reaches the activity journal; they live in shared-kernel,
# and every role ships them — the Worker without a listener.
KERNEL_PORTS = {AUTH + name + ".class" for name in ("AuthenticationEvents", "SecurityChainExtension")}
# Journal ports and handlers behind them: classes of the journal module and of no other library.
JOURNAL_HANDLERS = {AUTH + name + ".class" for name in (
    "AccessDeniedJournal", "ProviderLoginJournal", "AuthenticationTrace", "AuthJournal", "AuthEventCoalescer",
    "AuditorScopeFilter", "CredentialIdentifier", "CredentialFingerprint")} | {
    PACKAGE + "adapters/http/useractivity/" + name + ".class"
    for name in ("AccessDeniedRecorder", "AppLogStreamAccessFilter", "ServletRequestContextAdapter")}
EVENT_STREAM_IMPLEMENTATION = {
    "eventstream/RunEventFeed.class",
    "eventstream/BoundedSseHub.class",
    "eventstream/PostgresNotificationReceiver.class",
    "eventstream/EventStreamConfiguration.class",
    "application/assistant/service/AssistantEventBus.class",
}
WORKER_IMPLEMENTATION = {
    "adapters/plugin/shared/DefaultWorkspaceAdapter.class",
    "adapters/internal/worker/WorkerObservabilityController.class",
    "adapters/plugin/shared/WorkerRunProcesses.class",
    "adapters/plugin/agent/acp/AcpProcessManager.class",
    "adapters/plugin/agent/acp/AcpDeferredCleanup.class",
    "bootstrap/WorkerRuntimeLifecycle.class",
    "adapters/plugin/assistant/AssistantAcpAdapter.class",
    "adapters/plugin/assistant/AssistantAcpSessionStore.class",
    "bootstrap/worker/WorkerModuleConfiguration.class",
}
APP_RESOURCES = {
    "application.yml", "application-local.yml", "application-prod.yml",
    "build-info/application-build.properties", "release-notes/app-release-notes.md",
}
TEST_RESOURCES = {
    "application-e2e.yml", "application-test.yml", "worker-execution-test-fixtures",
    "db/changelog/test-legacy-runtime-schema.yaml",
    "db/changelog/test-legacy-schema.yaml",
    "db/changelog/test-worker-execution-v2-schema.yaml",
    "db/changelog/test-worker-model-catalog-schema.sql",
    "db/changelog/test-worker-model-catalog-schema.yaml",
    "db/changelog/test-worker-preserved-history-schema.yaml",
}
TEST_CLASSES = {
    "AcpCapacityScheduler", "E2eApplication", "E2eRunEventsSeed", "E2eStubCodingAgentSeed", "StubAcpRuntimeAdapter",
    "StubCodingAgentModelCatalogAdapter", "LegacyRunStepService", "LegacyRuntimeController",
    "HistoricalWorkspacePreparationConfiguration", "HistoricalBenchmarkConfiguration",
    "TestProfilePasswordEncoderConfig", "RuntimeIntegrationTestConfig", "StandaloneTestEnvironment",
    "WorkspaceApiProcess", "WorkspaceWorkerProcess",
}

WORKER_MONITORING_API_CLASSES = {
    PACKAGE + "application/execution/result/" + name + ".class"
    for name in ("AcpRuntimeStatusSnapshot", "AcpRuntimeStatusSnapshot$Pool",
                 "AcpRuntimeStatusSnapshot$ProcessSnapshot", "DiskSpaceInfo")
}

RETIRED_RUNTIME_TYPES = {
    "ApplicationRoleComponentFilter",
    "ExecutionSettingsConfiguration",
    "OwnedGateAdmissionConfiguration",
    "OwnedRunApiConfiguration",
    "PersistenceAdaptersConfig",
    "RunCreationTransactionConfiguration",
    "RuntimeSchedulingConfig",
    "StandaloneBenchmarkConfiguration",
    "WorkerRuntimeConfiguration",
    "AcpCapacityScheduler",
    "AcpCodingAgentModelCatalogAdapter",
    "AcpProcessSweeper",
    "AiNodeExecutionService$LegacyTransitions",
    "AiNodeExecutor",
    "BenchmarkDispatcher",
    "BenchmarkEvidenceCleanupService",
    "BenchmarkEvidenceService",
    "BenchmarkJudgeService",
    "BenchmarkLocalEvidenceCleanup",
    "BenchmarkReportController",
    "BenchmarkReportLease",
    "BenchmarkReportService",
    "BenchmarkRunController",
    "CalendarWorkerFixture",
    "CleanupWorkspacesCommand",
    "CommandNodeExecutionService",
    "CommandNodeExecutor",
    "ExecutionApproveUseCase",
    "ExecutionCommandUseCase",
    "ExecutionFindUseCase",
    "ExecutionInputUseCase",
    "ExecutionListUseCase",
    "ExecutionQueryUseCase",
    "ExecutionReworkUseCase",
    "ExecutionStartUseCase",
    "ExternalGateDispatchWorker",
    "ExternalGateNodeExecutor",
    "ExternalGatePollingWorker",
    "ExternalGateResolutionService",
    "ExternalGateTxService",
    "GateDecisionService",
    "GateReviewFinalizationService",
    "GateTransitionService",
    "HistoricalBenchmarkConfiguration",
    "HistoricalRunContinuationConfiguration",
    "HistoricalWorkspacePreparationConfiguration",
    "HumanApprovalNodeExecutor",
    "HumanInputNodeExecutor",
    "JobRegistry$Step",
    "LegacyExternalGateCallbackConfiguration",
    "LegacyExternalGateCallbackResolution",
    "LegacyRunCreationWorkspace",
    "LegacyRunPreparation",
    "LegacyRunPreparationAdapter",
    "LegacyRunStepService",
    "LegacyRunWorkspaceCleanup",
    "LegacyRuntimeController",
    "LegacyRuntimeMonitoring",
    "LocalRunWorkerAdapter",
    "LocalRunWorkspaceCleanup",
    "NodeExecutionRouter",
    "NodeExecutorPort",
    "PluginAdaptersConfig",
    "RevisitOrchestrationService",
    "RunCreator",
    "RunCreatorViews",
    "RunGateOrchestrationService",
    "RunGitRepositoryOperations",
    "RunLifecycleService",
    "RunStartRestartProcess",
    "RunStateTxService",
    "RunWorkspaceCleanupService",
    "RuntimeCommandService",
    "RuntimeQueryService",
    "RuntimeRecoveryInitializer",
    "RuntimeRestMapper",
    "ScheduleLeadership",
    "ServerMetricSampleJpaRepository",
    "ServerMetricSampleRepositoryImpl",
    "StandaloneV2RunConfiguration",
    "SystemJobs$Cron",
    "SystemJobs$LegacyTimers",
    "TerminalNodeExecutor",
    "WorkerBenchmarkReportConfiguration",
    "WorkerBenchmarkReportReadsConfiguration$NoLegacyTimers",
    "WorkerBenchmarkReportTimer",
    "WorkerExecutionMode",
    "WorkerRegistryRepositoryImpl$RegistryLock",
    "WorkerRegistryRepositoryImpl$ScheduleCandidate",
    "WorkerScheduleDispatchConfiguration",
    "WorkerScheduleLeadership",
    "WorkerScheduleLeadershipConfiguration",
    "WorkspaceService",
}


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def project_classes(paths):
    return {path for path in paths if path.startswith(PACKAGE) and path.endswith(".class")}


def verify_no_fixtures(path, files):
    fixtures = TEST_RESOURCES & files
    fixtures.update(name for name in project_classes(files)
                    if name.rsplit("/", 1)[-1].removesuffix(".class").split("$", 1)[0] in TEST_CLASSES
                    or name.startswith(PACKAGE + "adapters/plugin/executor/"))
    require(not fixtures, f"{path}: test fixtures {sorted(fixtures)}")
    retired = set()
    for name in project_classes(files):
        class_name = name.rsplit("/", 1)[-1].removesuffix(".class")
        if any(class_name == kind or class_name.startswith(kind + "$") for kind in RETIRED_RUNTIME_TYPES):
            retired.add(name)
    require(not retired, f"{path}: retired execution types {sorted(retired)}")


def inspect(path, launcher, title, spa=False, journal=True):
    with ZipFile(path) as archive:
        manifest = dict(
            line.split(": ", 1)
            for line in archive.read("META-INF/MANIFEST.MF").decode().splitlines()
            if ": " in line
        )
        version = manifest.get("Implementation-Version")
        require(version and manifest.get("Implementation-Title") == title, f"{path}: manifest")
        require(manifest.get("Main-Class") == "org.springframework.boot.loader.launch.JarLauncher",
                f"{path}: Main-Class")
        require(manifest.get("Start-Class") == f"ru.hgd.sdlc.bootstrap.{launcher}",
                f"{path}: Start-Class")
        require(manifest.get("Spring-Boot-Classes") == CLASSES, f"{path}: Spring-Boot-Classes")
        paths = archive.namelist()
        launcher_class = manifest["Main-Class"].replace(".", "/") + ".class"
        start_class = CLASSES + manifest["Start-Class"].replace(".", "/") + ".class"
        for class_path in (launcher_class, start_class):
            require(paths.count(class_path) == 1, f"{path}: expected exactly one {class_path}")
        require(not project_classes(paths), f"{path}: project classes outside BOOT-INF")
        own = {name.removeprefix(CLASSES) for name in paths if name.startswith(CLASSES)}
        for resource in APP_RESOURCES:
            require(paths.count(CLASSES + resource) == 1, f"{path}: {resource}")
        if EXPECTED_COMMIT:
            build_info = archive.read(CLASSES + "build-info/application-build.properties").decode().splitlines()
            require(f"build.commit={EXPECTED_COMMIT}" in build_info, f"{path}: build.commit")
        require(("static/index.html" in own) == spa, f"{path}: SPA")
        if not spa:
            require(not any(name.startswith("static/") for name in own), f"{path}: static/")
        verify_no_fixtures(path, own)
        require(not any(entry.startswith("db/changelog/") and not entry.endswith("/") for entry in own),
                f"{path}: database changelogs in BOOT-INF/classes")
        libraries = {}
        composition = f"runtime-composition-{version}.jar"
        database_schema = f"database-schema-{version}.jar"
        user_activity = f"user-audit-{version}.jar"
        user_activity_api = f"user-audit-api-{version}.jar"
        # Database resources of the two jars that own a changelog: the platform schema and the journal schema.
        schema_resources = {}
        schema_changelogs = set()
        schema_includes = {}
        for name in paths:
            if not (name.startswith(LIBRARIES) and name.endswith(".jar")):
                continue
            library = name.removeprefix(LIBRARIES)
            require(library not in libraries, f"{path}: duplicate {library}")
            with ZipFile(BytesIO(archive.read(name))) as dependency:
                files = set(dependency.namelist())
                for monitoring_class in WORKER_MONITORING_API_CLASSES & files:
                    require(dependency.namelist().count(monitoring_class) == 1,
                            f"{path}: duplicate {monitoring_class} in {library}")
                require(not any(entry.startswith("static/") for entry in files),
                        f"{path}: static/ in {library}")
                verify_no_fixtures(f"{path}/{library}", files)
                require(not APP_RESOURCES & files, f"{path}: duplicate app resources in {library}")
                changelogs = {entry for entry in files if entry.startswith("db/changelog/") and not entry.endswith("/")}
                audit_changelogs = {entry for entry in changelogs if entry.startswith(AUDIT_PREFIX)}
                if library == database_schema:
                    require(not any(entry.endswith(".class") for entry in files), f"{path}: classes in {database_schema}")
                    require(not audit_changelogs, f"{path}: activity journal changelogs in {database_schema}")
                    missing = {f"db/changelog/{entry}" for entry in CHANGELOGS} - files
                    require(not missing, f"{path}: {database_schema} is missing {sorted(missing)}")
                elif library == user_activity:
                    # The journal owns its schema: audit/** lives in this jar only, and no other changelog lives here.
                    require(changelogs == audit_changelogs, f"{path}: database changelogs outside {AUDIT_PREFIX} in "
                                                            f"{library}: {sorted(changelogs - audit_changelogs)}")
                    missing = AUDIT_CHANGELOGS - files
                    require(not missing, f"{path}: {library} is missing {sorted(missing)}")
                    # список миграций журнала полный: новая миграция попадает в JAR только вместе с записью здесь
                    unlisted = audit_changelogs - AUDIT_CHANGELOGS
                    require(not unlisted, f"{path}: {library} carries changelogs missing from AUDIT_CHANGELOGS: "
                                          f"{sorted(unlisted)}")
                else:
                    require(not changelogs, f"{path}: database changelogs in {library}")
                if not journal:
                    # The Worker ships no journal module and no journal changelogs (audit/** lives in
                    # user-audit only, which is absent here).
                    require(library not in (user_activity, user_activity_api),
                            f"{path}: activity journal library present in the Worker: {library}")
                    require(not audit_changelogs, f"{path}: activity journal changelogs in the Worker: {library}")
                if library in (database_schema, user_activity):
                    schema_changelogs |= changelogs
                    for entry in changelogs:
                        if entry.endswith((".yaml", ".yml")):
                            schema_includes[entry] = set(findall(
                                r"^\s*file:\s*(db/changelog/[^\s]+)", dependency.read(entry).decode(), flags=MULTILINE))
                    schema_resources.update({entry: sha256(dependency.read(entry)).hexdigest()
                                             for entry in files if entry.startswith("db/") and not entry.endswith("/")})
                libraries[library] = project_classes(files)
        require(composition in libraries, f"{path}: missing {composition}")
        require(f"core-{version}.jar" not in libraries, f"{path}: transitional core library")
        require(database_schema in libraries and schema_resources, f"{path}: missing {database_schema}")
        if journal:
            require(user_activity in libraries, f"{path}: missing {user_activity}")
            require(user_activity_api in libraries, f"{path}: missing {user_activity_api}")
        else:
            # The Worker gets no journal module: neither journal library, nor journal changelogs or resources.
            require(not ({user_activity, user_activity_api} & libraries.keys()),
                    f"{path}: activity journal libraries present in the Worker: "
                    f"{sorted({user_activity, user_activity_api} & libraries.keys())}")
            require(not any(entry.startswith(AUDIT_PREFIX) for entry in schema_resources),
                    f"{path}: activity journal resources present in the Worker")
        if not journal:
            # Includes of a schema changelog are resolved against the schema jars of this role.
            require(not any(entry.startswith(AUDIT_PREFIX) for entry in schema_includes),
                    f"{path}: activity journal changelog includes in the Worker")
        # Includes of a schema changelog are resolved against both schema jars: a changelog of one may include
        # a changelog of the other.
        for entry, includes in schema_includes.items():
            require(includes <= schema_changelogs,
                    f"{path}: {entry} includes missing changelogs {sorted(includes - schema_changelogs)}")
        for monitoring_class in WORKER_MONITORING_API_CLASSES:
            owners = {library for library, classes in libraries.items() if monitoring_class in classes}
            require(monitoring_class not in own and owners == {f"orchestration-api-{version}.jar"},
                    f"{path}: expected one orchestration-api owner of {monitoring_class}, got {sorted(owners)}")
    return version, project_classes(own), libraries, schema_resources


parser = ArgumentParser(description="Verify role isolation and standalone backend JAR contents.")
parser.add_argument("control_plane", metavar="CONTROL_PLANE")
parser.add_argument("worker", metavar="WORKER")
parser.add_argument("standalone", metavar="STANDALONE_BACKEND")
parser.add_argument("full_standalone", nargs="?", metavar="STANDALONE")
parser.add_argument("--standalone-image", action="store_true",
                    help="require an embedded SPA in the standalone image JAR")
args = parser.parse_args()
if args.standalone_image and args.full_standalone:
    parser.error("--standalone-image requires a single standalone JAR")
standalone_path = args.standalone
version, standalone_classes, standalone_libraries, standalone_schema = inspect(
    standalone_path, "HgdSdlcApplication", "human-guided-sdlc", spa=args.standalone_image)
composition_name = f"runtime-composition-{version}.jar"
database_schema_name = f"database-schema-{version}.jar"
execution_name = f"execution-{version}.jar"
orchestration_name = f"orchestration-{version}.jar"
orchestration_api_name = f"orchestration-api-{version}.jar"
configuration_name = f"configuration-{version}.jar"
runtime_settings_name = f"runtime-settings-{version}.jar"
http_streaming_name = f"http-streaming-{version}.jar"
control_plane_name = f"control-plane-{version}.jar"
worker_name = f"worker-{version}.jar"
event_stream_name = f"event-stream-{version}.jar"
scheduling_name = f"scheduling-{version}.jar"
scheduler_receiver_name = f"scheduler-receiver-{version}.jar"
shared_kernel_name = f"shared-kernel-{version}.jar"
notifications_api_name = f"notifications-api-{version}.jar"
notifications_name = f"notifications-{version}.jar"
analytics_api_name = f"analytics-api-{version}.jar"
analytics_name = f"analytics-{version}.jar"
analytics_metrics_name = f"analytics-metrics-{version}.jar"
analytics_observability_name = f"analytics-observability-{version}.jar"
shared_domain_libraries = {database_schema_name, shared_kernel_name, notifications_api_name, notifications_name, analytics_api_name,
                           analytics_metrics_name, analytics_observability_name, scheduler_receiver_name, orchestration_name, orchestration_api_name, configuration_name, http_streaming_name, runtime_settings_name}
scheduler_dependency = "db-scheduler-17.0.0.jar"
identity_name = f"identity-{version}.jar"
projects_name = f"projects-{version}.jar"
integrations_name = f"integrations-{version}.jar"
catalog_name = f"catalog-{version}.jar"
authoring_name = f"catalog-authoring-{version}.jar"
evaluation_name = f"evaluation-{version}.jar"
evaluation_workflow_name = f"evaluation-workflow-{version}.jar"
evaluation_execution_name = f"evaluation-execution-{version}.jar"
assistant_name = f"assistant-{version}.jar"
user_activity_name = f"user-audit-{version}.jar"
user_activity_api_name = f"user-audit-api-{version}.jar"
shared_domain_libraries |= {identity_name, projects_name, integrations_name, catalog_name, evaluation_name, evaluation_workflow_name, assistant_name,
                            user_activity_name, user_activity_api_name}
require(({control_plane_name, worker_name, event_stream_name, scheduling_name, scheduler_dependency, analytics_name, authoring_name, execution_name, evaluation_execution_name}
         | shared_domain_libraries) <= standalone_libraries.keys(), f"{standalone_path}: role libraries")
composition_classes = standalone_libraries[composition_name]
# The shared technical secret store belongs to runtime composition.
secret_store_repository = PACKAGE + "bootstrap/secret/SecretStoreJpaRepository.class"
domain_persistence_classes = {
    name for name in composition_classes - {secret_store_repository}
    if name.startswith(PACKAGE + "domain/") or name.endswith("JpaRepository.class")
}
require(not domain_persistence_classes,
        f"runtime composition: domain persistence classes {sorted(domain_persistence_classes)}")
control_plane_classes = standalone_libraries[control_plane_name]
worker_classes = standalone_libraries[worker_name]
route_status = PACKAGE + "adapters/internal/worker/WorkerHttpRouteStatus.class"
require(route_status in control_plane_classes and route_status not in composition_classes,
        "api: owner HTTP route status")
orchestration_configurations = {PACKAGE + "bootstrap/" + name for name in (
    "OwnedRunAdmissionConfiguration.class", "OwnedRunRecoveryConfiguration.class", "RunModelCatalogConfiguration.class",
)}
require(orchestration_configurations <= standalone_libraries[orchestration_name]
        and not orchestration_configurations & composition_classes, "orchestration: owner configurations")
evaluation_execution_classes = standalone_libraries[evaluation_execution_name]
require({PACKAGE + "application/benchmark/" + name for name in (
    "OwnedBenchmarkDispatchRepository.class", "OwnedBenchmarkDispatcher.class",
    "OwnedBenchmarkJudgeRepository.class", "OwnedBenchmarkJudge.class",
    "OwnedBenchmarkEvidenceRepository.class", "OwnedBenchmarkEvidenceService.class",
    "OwnedBenchmarkGateDispatch.class",
)} <= evaluation_execution_classes, "evaluation execution: owner services and persistence")
require(not {PACKAGE + "application/benchmark/" + name for name in (
    "WorkerBenchmarkEvidenceCollector.class", "WorkerBenchmarkJudgeOperations.class", "OwnedBenchmarkCheckout.class",
)} & evaluation_execution_classes, "evaluation execution: physical workspace adapters")
execution_classes = standalone_libraries[execution_name]
require({PACKAGE + name for name in (
    "application/execution/service/RunStepService.class",
    "application/execution/service/OwnedRunDispatcher.class",
    "application/execution/RunNodeTransitionTxService.class",
    "application/execution/GateDecisionTxService.class",
)} <= execution_classes, "orchestration execution: use cases")
require(not any(name.startswith(PACKAGE + "adapters/") for name in execution_classes),
        "orchestration execution: physical adapters")
event_stream_classes = standalone_libraries[event_stream_name]
shared_kernel_classes = standalone_libraries[shared_kernel_name]
identity_classes = standalone_libraries[identity_name]
projects_classes = standalone_libraries[projects_name]
integrations_classes = standalone_libraries[integrations_name]
catalog_classes = standalone_libraries[catalog_name]
authoring_classes = standalone_libraries[authoring_name]
require(PACKAGE + "application/benchmark/BenchmarkBasketService.class" in standalone_libraries[evaluation_workflow_name], "evaluation workflow: basket")
require(PACKAGE + "application/benchmark/BenchmarkRunService.class" in standalone_libraries[evaluation_workflow_name], "evaluation workflow: run")
require(PACKAGE + "application/benchmark/BenchmarkDefinitionService.class" in standalone_libraries[evaluation_workflow_name], "evaluation workflow: definition")
require(PACKAGE + "application/benchmark/BenchmarkReportPublication.class" in standalone_libraries[evaluation_name], "evaluation: report publication")
require(PACKAGE + "application/scheduling/SchedulerInvocationExecutor.class" in standalone_libraries[scheduler_receiver_name], "scheduler receiver: executor")
require(PACKAGE + "adapters/persistence/scheduling/JdbcSchedulerInvocationJournal.class" in standalone_libraries[scheduler_receiver_name], "scheduler receiver: journal")
require(PACKAGE + "adapters/internal/scheduler/SchedulerHttpProtocol.class" in standalone_libraries[scheduler_receiver_name], "scheduler receiver: protocol")
require(PACKAGE + "domain/catalog/workflow/FlowVersion.class" in catalog_classes, "catalog: FlowVersion")
require(PACKAGE + "domain/settings/ScmProviderConfig.class" in integrations_classes, "integrations: provider config")
assistant_classes = standalone_libraries[assistant_name]
require(PACKAGE + "application/assistant/service/AssistantChatService.class" in assistant_classes, "assistant: chat state")
require(PACKAGE + "application/assistant/service/AssistantTurnExecution.class" in assistant_classes, "assistant: owner turn")
require(PACKAGE + "domain/project/Project.class" in projects_classes, "projects: Project")
require(PACKAGE + "domain/shared/ValidationException.class" in shared_kernel_classes, "shared-kernel: ValidationException")
require(PACKAGE + "domain/auth/User.class" in identity_classes, "identity: User")
require(PACKAGE + "domain/execution/RunEntity.class" in standalone_libraries[orchestration_name], "orchestration: RunEntity")
require(PACKAGE + "adapters/http/sse/SseStreamHub.class" in standalone_libraries[http_streaming_name], "http streaming: hub")
require(PACKAGE + "application/execution/event/RunChangedEvent.class" in standalone_libraries[orchestration_api_name], "orchestration API: RunChangedEvent")
require(PACKAGE + "application/settings/SettingsService.class" in standalone_libraries[runtime_settings_name], "runtime settings: SettingsService")
require(PACKAGE + "adapters/persistence/settings/SystemSettingPersistenceEntity.class" in standalone_libraries[configuration_name], "configuration: system settings storage")
require(PACKAGE + "domain/webhook/OutboundHookEntity.class" in standalone_libraries[notifications_name], "notifications: OutboundHookEntity")
require(PACKAGE + "application/webhook/port/in/NotificationDispatch.class" in standalone_libraries[notifications_api_name], "notifications API: dispatch")
require(PACKAGE + "application/analytics/TeamAnalyticsService.class" in standalone_libraries[analytics_name], "analytics: team analytics")
require(PACKAGE + "application/serverstate/service/WorkerLiveObservability.class" in standalone_libraries[analytics_observability_name], "analytics observability: live worker state")
require(PACKAGE + "domain/serverstate/ServerMetricSampleEntity.class" in standalone_libraries[analytics_metrics_name], "analytics metrics: sample entity")
require(PACKAGE + "adapters/rest/runtime/RuntimeController.class" in control_plane_classes, "api: RuntimeController")
require(PACKAGE + "application/settings/CatalogService.class" in authoring_classes, "catalog-authoring: catalog import")
require(PACKAGE + "application/publication/PublicationPipeline.class" in authoring_classes, "catalog-authoring: catalog publication")
require(PACKAGE + "application/publication/PublicationPrPollService.class" in authoring_classes, "catalog-authoring: catalog PR polling")
require({PACKAGE + name for name in WORKER_IMPLEMENTATION} <= worker_classes, "worker: implementation classes")
require({PACKAGE + name for name in EVENT_STREAM_IMPLEMENTATION} <= event_stream_classes, "event-stream: implementation classes")

for path, launcher, title, own_classes, foreign_classes in (
    (args.control_plane, "ApiApplication", "hgsdlc-control-plane", control_plane_classes, worker_classes),
    (args.worker, "WorkerApplication", "hgsdlc-worker", worker_classes, control_plane_classes),
):
    is_worker = path == args.worker
    packaged_version, own, dependencies, schema_resources = inspect(path, launcher, title, journal=not is_worker)
    require(packaged_version == version, f"{path}: version differs from {standalone_path}")
    journal_resources = {entry for entry in standalone_schema if entry.startswith(AUDIT_PREFIX)}
    if is_worker:
        # The Worker carries the platform schema only: everything else must match the standalone JAR.
        require(journal_resources, f"{standalone_path}: no activity journal resources found")
        platform_resources = {entry: digest for entry, digest in schema_resources.items()
                         if not entry.startswith(AUDIT_PREFIX)}
        require(platform_resources == {entry: digest for entry, digest in standalone_schema.items()
                                        if not entry.startswith(AUDIT_PREFIX)},
                f"{path}: Worker database schema resources differ from {standalone_path} without the journal")
    else:
        require(schema_resources == standalone_schema, f"{path}: database schema resources differ from {standalone_path}")
    packaged = own.union(*dependencies.values())
    foreign = packaged & foreign_classes
    require(not foreign, f"{path}: foreign role classes {sorted(foreign)}")
    require(not packaged & standalone_classes, f"{path}: standalone classes")
    require(own == own_classes, f"{path}: BOOT-INF/classes differs from its role library")
    require(not ({control_plane_name, worker_name} & dependencies.keys()), f"{path}: nested role library")
    require(dependencies[composition_name] == composition_classes, f"{path}: runtime composition classes differ")
    for library in shared_domain_libraries:
        if is_worker and library in (user_activity_name, user_activity_api_name):
            # The Worker gets no journal module.
            require(library not in dependencies and not packaged & standalone_libraries[library],
                    f"{path}: activity journal library present in Worker: {library}")
            continue
        require(dependencies.get(library) == standalone_libraries[library], f"{path}: {library} differs")
    if path == args.control_plane:
        require(evaluation_execution_name not in dependencies and not packaged & evaluation_execution_classes,
                f"{path}: worker evaluation execution present in API")
        require(execution_name not in dependencies and not packaged & execution_classes,
                f"{path}: worker orchestration execution present in API")
        require(dependencies.get(authoring_name) == authoring_classes, f"{path}: authoring classes differ")
        require(dependencies.get(analytics_name) == standalone_libraries[analytics_name], f"{path}: analytics classes differ")
        require(dependencies.get(event_stream_name) == event_stream_classes, f"{path}: event stream classes differ")
        require(dependencies[scheduling_name] == standalone_libraries[scheduling_name], f"{path}: scheduling classes differ")
        require(scheduler_dependency in dependencies, f"{path}: missing db-scheduler")
        # The journal module owns its ports and handlers: the security chain reaches them only through the
        # two kernel ports.
        require(JOURNAL_HANDLERS <= dependencies.get(user_activity_name, set()), f"{path}: journal ports outside the journal module")
    else:
        require(dependencies.get(evaluation_execution_name) == evaluation_execution_classes, f"{path}: evaluation execution classes differ")
        require(dependencies.get(execution_name) == execution_classes, f"{path}: orchestration execution classes differ")
        require(authoring_name not in dependencies and not packaged & authoring_classes, f"{path}: catalog authoring in worker")
        require(analytics_name not in dependencies, f"{path}: Control Plane analytics present in Worker")
        require(event_stream_name not in dependencies, f"{path}: unexpected event stream library")
        require(not packaged & event_stream_classes, f"{path}: unexpected event stream classes")
        require(scheduling_name not in dependencies and scheduler_dependency not in dependencies,
                f"{path}: control-plane scheduler engine present in worker")
        # The Worker keeps the shared description of the journal cleanup job — its name and timing belong to the
        # scheduler receiver — but carries no part of the journal in any nested library: neither the handlers
        # behind the kernel ports nor the journal ports themselves. The chain reaches the journal only through
        # the two kernel ports, which the Worker ships without a listener.
        require(PACKAGE + "application/scheduling/SchedulerJobName.class" in dependencies.get(scheduler_receiver_name, set()),
                f"{path}: shared description of the journal cleanup job is missing")
        journal_handlers = {entry for entry in packaged
                            if entry.startswith(PACKAGE + "adapters/http/useractivity/") or entry in JOURNAL_HANDLERS}
        require(not journal_handlers, f"{path}: activity journal handlers in the Worker: "
                f"{sorted(journal_handlers)[:5]}")
        require(KERNEL_PORTS <= dependencies.get(shared_kernel_name, set()), f"{path}: kernel ports of the security chain are missing")
    for library, classes in dependencies.items():
        if library not in {composition_name, scheduling_name, event_stream_name, analytics_name, authoring_name, execution_name, evaluation_execution_name} | shared_domain_libraries:
            require(not classes, f"{path}: unexpected application classes in {library}")

if args.full_standalone:
    full_version, _, full_libraries, full_schema = inspect(args.full_standalone, "HgdSdlcApplication", "human-guided-sdlc", spa=True)
    require(full_version == version, f"{args.full_standalone}: version differs from {standalone_path}")
    require(full_schema == standalone_schema, f"{args.full_standalone}: database schema resources differ from {standalone_path}")
    for name in {composition_name, control_plane_name, worker_name, event_stream_name, scheduling_name, scheduler_dependency, analytics_name, authoring_name, execution_name, evaluation_execution_name} | shared_domain_libraries:
        require(full_libraries.get(name) == standalone_libraries[name], f"{args.full_standalone}: {name} differs")
print(f"Verified backend JAR contents for {version}")
