from io import BytesIO
from os import environ
from sys import argv
from zipfile import ZipFile

CLASSES = "BOOT-INF/classes/"
LIBRARIES = "BOOT-INF/lib/"
PACKAGE = "ru/hgd/sdlc/"
EXPECTED_COMMIT = environ.get("HGSDLC_EXPECTED_BUILD_COMMIT")
CHANGELOGS = {
    "db.changelog-master.yaml",
    "db.changelog-worker-execution-v2-runtime.yaml",
    "db.changelog-worker-execution-v2-structure.yaml",
    "db.changelog-worker-execution-v2-cutover.yaml",
    "db.changelog-worker-execution-v2.yaml",
    "143-worker-execution-v2-preserve-history.sql",
    "144-worker-operator-shutdown.sql",
}
WORKER_IMPLEMENTATION = {
    "application/execution/service/RunStepService.class",
    "adapters/plugin/shared/DefaultWorkspaceAdapter.class",
    "adapters/plugin/shared/WorkerRunProcesses.class",
    "adapters/plugin/agent/acp/AcpProcessManager.class",
    "bootstrap/WorkerRuntimeLifecycle.class",
    "bootstrap/worker/WorkerModuleConfiguration.class",
}


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def project_classes(paths):
    return {path for path in paths if path.startswith(PACKAGE) and path.endswith(".class")}


def inspect(path, launcher, title, spa=False):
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
        for resource in ("application.yml", "build-info/application-build.properties",
                         "release-notes/app-release-notes.md"):
            require(paths.count(CLASSES + resource) == 1, f"{path}: {resource}")
        if EXPECTED_COMMIT:
            build_info = archive.read(CLASSES + "build-info/application-build.properties").decode().splitlines()
            require(f"build.commit={EXPECTED_COMMIT}" in build_info, f"{path}: build.commit")
        require(("static/index.html" in own) == spa, f"{path}: SPA")
        if not spa:
            require(not any(name.startswith("static/") for name in own), f"{path}: static/")
        require("worker-execution-test-fixtures" not in own, f"{path}: test fixtures")
        libraries = {}
        core = f"core-{version}.jar"
        for name in paths:
            if not (name.startswith(LIBRARIES) and name.endswith(".jar")):
                continue
            library = name.removeprefix(LIBRARIES)
            require(library not in libraries, f"{path}: duplicate {library}")
            with ZipFile(BytesIO(archive.read(name))) as dependency:
                files = set(dependency.namelist())
                require(not any(entry.startswith("static/") for entry in files),
                        f"{path}: static/ in {library}")
                require("worker-execution-test-fixtures" not in files,
                        f"{path}: test fixtures in {library}")
                if library == core:
                    missing = {f"db/changelog/{entry}" for entry in CHANGELOGS} - files
                    require(not missing, f"{path}: {core} is missing {sorted(missing)}")
                libraries[library] = project_classes(files)
        require(core in libraries, f"{path}: missing {core}")
    return version, project_classes(own), libraries


require(len(argv) in (4, 5), "usage: verify-backend-jars.py API WORKER STANDALONE_BACKEND [STANDALONE]")
api_path, worker_path, standalone_path = argv[1:4]
version, _, standalone_libraries = inspect(standalone_path, "HgdSdlcApplication", "human-guided-sdlc")
core_name = f"core-{version}.jar"
api_name = f"api-{version}.jar"
worker_name = f"worker-{version}.jar"
require({api_name, worker_name} <= standalone_libraries.keys(), f"{standalone_path}: role libraries")
core_classes = standalone_libraries[core_name]
api_classes = standalone_libraries[api_name]
worker_classes = standalone_libraries[worker_name]
require(PACKAGE + "domain/execution/RunEntity.class" in core_classes, "core: RunEntity")
require(PACKAGE + "adapters/rest/runtime/RuntimeController.class" in api_classes, "api: RuntimeController")
require({PACKAGE + name for name in WORKER_IMPLEMENTATION} <= worker_classes, "worker: implementation classes")

for path, launcher, title, own_classes, foreign_classes in (
    (api_path, "ApiApplication", "hgsdlc-api", api_classes, worker_classes),
    (worker_path, "WorkerApplication", "hgsdlc-worker", worker_classes, api_classes),
):
    packaged_version, own, dependencies = inspect(path, launcher, title)
    require(packaged_version == version, f"{path}: version differs from {standalone_path}")
    packaged = own.union(*dependencies.values())
    foreign = packaged & foreign_classes
    require(not foreign, f"{path}: foreign role classes {sorted(foreign)}")
    require(own == own_classes, f"{path}: BOOT-INF/classes differs from its role library")
    require(not ({api_name, worker_name} & dependencies.keys()), f"{path}: nested role library")
    require(dependencies[core_name] == core_classes, f"{path}: core classes differ")
    for library, classes in dependencies.items():
        if library != core_name:
            require(not classes, f"{path}: unexpected application classes in {library}")

if len(argv) == 5:
    full_version, _, full_libraries = inspect(argv[4], "HgdSdlcApplication", "human-guided-sdlc", spa=True)
    require(full_version == version, f"{argv[4]}: version differs from {standalone_path}")
    for name in (core_name, api_name, worker_name):
        require(full_libraries.get(name) == standalone_libraries[name], f"{argv[4]}: {name} differs")
print(f"Verified backend JAR contents for {version}")
