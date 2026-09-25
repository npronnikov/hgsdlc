# Tasks: запуск чата через общий ACP launcher

## Phase 1: регрессионные проверки интеграции

- [x] T001 — Добавить целевые тесты создания сессии через общий launcher: передача выбранного агента, workspace и явного таймаута; один `initialize`; последующий `session/new`; сохранение session ID и моделей (`backend/src/test/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStoreLaunchTest.java`).
- [x] T002 — Адаптировать проверки failed launch/initialize и failed `session/new` к разделению владения ресурсами; проверить очистку процесса и workspace, отсутствие публикации сессии и увеличения счётчика (`backend/src/test/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStoreFailedSpawnCleanupTest.java`). Тестовые процессы должны иметь ограниченное время жизни и teardown даже при провале assertion.

## Phase 2: переход на общий launcher

- [x] T003 — Внедрить `AcpProcessLauncher`, заменить прямой `ProcessBuilder` и создание connection вызовом `start` с UUID контекста и текущим handshake timeout; сохранить skills, выбор агента и `newSession` (`backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java`).
- [x] T004 — Согласовать failed-spawn cleanup: launcher очищает ошибку до возврата `start`; store очищает ошибку после возврата, останавливая дерево до закрытия connection и удаления workspace. Сохранить код ошибки и учёт capacity (`AssistantAcpSessionStore.java`).
- [x] T005 — Обновить вызовы конструктора store во всех backend-тестах; сохранить проверки reuse, busy limits, idle eviction, shutdown и порядка остановки дерева (`backend/src/test/java/`, поиск `AssistantAcpSessionStore`).

## Phase 3: проверка платформы и окружения

- [x] T006 — Добавить или расширить ограниченный по времени тест реального launcher с локальным ACP fixture на Windows: установленный Git Bash выбирается при более раннем Microsoft Bash Launcher в PATH, fixture отвечает на handshake; fixture и все дочерние процессы завершаются в teardown (`AcpProcessLauncherTest.java`, `ProcessShellsTest.java` и при необходимости отдельный Windows integration test в тех же пакетах).
- [x] T007 — Проверить стандартное окружение Codex: workspace-local home, наследование тестового `auth.json` из заданного home, отсутствие изменения источника и копирования `config.toml`. Использовать только фиктивные данные авторизации (`backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncherTest.java`).

## Verification

- [x] T008 — Запустить целевые тесты из `backend`: `./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.assistant.*" --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncherTest" --tests "ru.hgd.sdlc.adapters.plugin.shared.ProcessShellsTest"`; на Windows использовать `./gradlew.bat`. Если T006 добавляет отдельный класс, включить его в команду. Зафиксировать выполнение реального Windows fixture, не засчитывая пропущенный платформенный тест как успешную проверку Windows.
- [x] T009 — Запустить полный backend suite и сборку из `backend`: `./gradlew build` (на Windows `./gradlew.bat build`, включает `test`). Зафиксировать результаты и любые ограничения проверки; убедиться, что diff соответствует scope proposal.

Результаты проверок: целевой набор — 36 успешных тестов и 1 POSIX-only пропуск; полный backend suite — 76 ошибок вне целевого набора. Обычный build также блокируется существующим Windows-несовместимым frontend-скриптом; backend suite выполнен с `-PskipFrontend=true`. Подробности и ограничения — в `verification.md`; отметка T009 означает выполнение и документирование проверки, а не зелёный полный build.
