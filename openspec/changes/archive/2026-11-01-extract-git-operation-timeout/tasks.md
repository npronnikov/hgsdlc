# Tasks

## 1. Конфигурация Git-таймаута

- [x] 1.1 Добавить `GitOperationProperties` с `runtime.git.timeout-seconds` и значением 900 по умолчанию, объявить `${HGSDLC_GIT_TIMEOUT_SECONDS:900}` в `application.yml`; проверить Binder-тестом значение по умолчанию и переопределение параметра.

## 2. Общий запуск Git-команд

- [x] 2.1 Перевести overload `RunGitCommandRunner` без явного таймаута на `GitOperationProperties`, сохранив overload с per-call таймаутом; проверить unit-тестом с разными AI/Git значениями, что в `ProcessExecutionRequest` попадает Git-таймаут, а явный аргумент сохраняется.

## 3. Прямые источники AI-таймаута в Git-операциях

- [x] 3.1 Заменить AI-таймаут на Git-таймаут в `RunPublishService` и `RunGitReviewCore`, обновить их тестовые фабрики и проверить целевыми тестами публикации и review, что исполнителю процессов передаётся настроенный Git-таймаут.
- [x] 3.2 Заменить AI-таймаут на Git-таймаут в `WorkBranchService`, `CheckpointService` и `GateApproveCommitService`, обновить создание сервисов в тестах и проверить целевые тесты work-branch, checkpoint и gate-операций.
- [x] 3.3 Удалить ставшие неиспользуемыми зависимости от `SettingsService` и проверить поиском `getAiTimeoutSeconds()`, что на Git-путях таких обращений не осталось, а AI- и command-сервисы сохранили прежний источник таймаута.

## 4. Эксплуатационная справка

- [x] 4.1 Обновить рекомендацию по Git-таймауту в `run-publish-codes.md`: указать `runtime.git.timeout-seconds` / `HGSDLC_GIT_TIMEOUT_SECONDS` вместо `aiTimeoutSeconds` и проверить, что справка не предлагает менять AI-настройку для Git-операций.

## 5. Интеграционная проверка

- [x] 5.1 Запустить `cd backend && ./gradlew test` и убедиться, что полный backend test suite проходит; повторно сопоставить оставшиеся использования AI-таймаута только с AI- и command-операциями.
