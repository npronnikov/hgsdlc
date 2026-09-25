# Verification: use-shared-acp-launcher-for-assistant

Дата: 2026-09-25. Среда: Windows, Java 21, установлен Git Bash.

## Изменение

`AssistantAcpSessionStore` получает `AcpProcessLauncher` вместо `ObjectMapper`, использует его для запуска и `initialize`, затем самостоятельно вызывает `session/new`. При ошибке после передачи процесса store останавливает дерево и закрывает соединение перед очисткой workspace. Существующие session cache, capacity и нормальный teardown сохранены.

## Проверки

- Исходные lifecycle-тесты прошли до реализации.
- Новый тест реального запуска на исходном коде завершился ошибкой `ACP process terminated before responding`; после перехода на launcher проходит.
- Финальная целевая команда из `backend`: `./gradlew.bat test --offline --tests "ru.hgd.sdlc.adapters.plugin.assistant.*" --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncherTest" --tests "ru.hgd.sdlc.adapters.plugin.shared.ProcessShellsTest" --console=plain` — `BUILD SUCCESSFUL`: 37 тестов, 36 успешных, 1 пропущенный, 0 ошибок.
- Реальная Windows-проба выполнена: отдельная JVM получает System32 первым в PATH, общий launcher выбирает Git Bash, локальный ACP peer отвечает на `initialize` и `session/new`.
- Проверены reuse без повторного handshake, session ID и модели, отдельные пределы ожидания 3 и 240 секунд, ошибки и таймауты двух стадий, отсутствие публикации и увеличения счётчика при сбое, закрытие connection даже при исключении во время остановки дерева.
- Проверено копирование фиктивного `auth.json` в workspace-local Codex home без изменения источника и без копирования `config.toml`.
- POSIX-тест с `trap TERM` отключён только на Windows; отдельный кроссплатформенный тест проверяет timeout, stderr и завершение реального peer.
- Независимое ревью: замечание о PATH на неверном уровне устранено; финальное ревью без замечаний.

## Ограничения

- Тестовый ACP peer локальный, на Bash, с ограниченным временем ожидания и контролем native PID; реальный внешний Codex/Claude и модель не вызываются.
- Дополнительный native Java-процесс в промежуточном fixture воспроизводил оставшийся пустой workspace после ошибки даже после подтверждённого завершения PID. Общая очистка процессов и Windows file locks остаются за рамками этого изменения; production cleanup не переработан.
- Предупреждения login profile в stdout не фильтруются этим изменением.

## Полная сборка

`./gradlew.bat build --offline --console=plain` остановился на `buildFrontend` до выполнения backend-тестов. Существующий npm build-скрипт `NODE_OPTIONS=--max-old-space-size=4096 vite build` несовместим с Windows cmd: `NODE_OPTIONS` распознаётся как имя команды. Frontend-файлы и lockfile не изменены.

Повторная команда с существующим флагом проекта: `./gradlew.bat build -PskipFrontend=true --offline --console=plain`.

- `bootJar`, `jar`, `assemble` выполнены успешно.
- Полный набор: 2156 тестов, 2072 успешных, 76 упавших, 8 пропущенных. Итог Gradle: `BUILD FAILED` на задаче `test`.
- Все 37 тестов целевого набора в полном прогоне также имеют 0 ошибок и 1 ожидаемый POSIX-only пропуск.
- Полный список 76 упавших тестов: [full-suite-failures.md](full-suite-failures.md).
- Сбои находятся в других тестовых классах: Settings, PageSkillResolver, Bench, runtime/workspace и cleanup. Среди подтверждённых платформенных предпосылок — точное ожидание `/tmp/workspace`, LF-frontmatter, запуск `sleep` напрямую, создание symlink и descriptor-relative filesystem traversal. Все 76 ошибок не объявляются доказанно предсуществующими: полный baseline до изменения не запускался.
- Исправление остальных подсистем не включалось в этот change. Критерий зелёного полного backend suite не достигнут; целевой запуск чата проверен успешно.

Логи команд: `backend/build/assistant-acp-targeted.log`, `backend/build/assistant-acp-full-build.log`, `backend/build/assistant-acp-backend-build.log`. Полные JUnit-результаты: `backend/build/test-results/test/`, HTML-отчёт: `backend/build/reports/tests/test/index.html`.
