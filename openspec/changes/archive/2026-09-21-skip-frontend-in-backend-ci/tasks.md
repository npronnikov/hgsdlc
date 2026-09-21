# Tasks

Спецификации пропущены через `skip_specs: true`: меняется только настройка CI. `design.md` намеренно не создаётся по условию инструкций схемы: используется готовый флаг, изменение ограничено одной командой, архитектурных решений и миграции нет.

## 1. Backend build без frontend

- [x] 1.1 В `.gitverse/workflows/ci.yml` добавить `-PskipFrontend=true` в существующую команду `Build (no tests)` job `backend-build`: `./gradlew assemble testClasses -PskipFrontend=true --no-daemon --stacktrace --build-cache`. Проверить diff: флаг применяется только к этому этапу, Gradle-реализация параметра и остальные job не меняются. Выполнить эту команду с `--dry-run`: граф должен содержать `bootJar` и `testClasses`, но не `npmInstall`, `buildFrontend`, `copyFrontendDist` и `test`; контрольный `./gradlew bootJar --dry-run` без флага должен сохранять frontend-задачи. Затем выполнить обновлённую команду сборки, подтвердить успешную упаковку backend и компиляцию тестов; зафиксировать фактические результаты проверок. Проверить `git diff --check`.

## Результаты проверки

Проверено 2026-09-21, Java 21.0.12:

- Изменение CI ограничено добавлением `-PskipFrontend=true` в job `backend-build`.
- Dry-run обновлённой команды содержит `bootJar`, `compileTestJava`, `testClasses`; не содержит `npmInstall`, `buildFrontend`, `copyFrontendDist`, `test`.
- Контрольный dry-run `bootJar` без флага сохраняет все три frontend-задачи.
- `./gradlew assemble testClasses -PskipFrontend=true --no-daemon --stacktrace --build-cache`: `BUILD SUCCESSFUL in 8s`; `bootJar` и `jar` выполнены, компиляция main/test актуальна (`UP-TO-DATE`). Тесты не запускались.
- Полученный Boot JAR содержит главный класс backend и не содержит `BOOT-INF/classes/static/`.
- `git diff --check` прошёл.
