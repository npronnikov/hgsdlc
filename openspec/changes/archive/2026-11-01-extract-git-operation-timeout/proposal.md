# Proposal

## Why

Таймаут Git-операций запуска сейчас берётся из настройки `aiTimeoutSeconds`, поэтому изменение лимита AI-агента неожиданно меняет допустимую длительность clone, fetch, push и других Git-команд. Нужен независимый параметр конфигурации, которым можно управлять без влияния на AI- и command-операции.

## What Changes

- Добавить в `application.yml` отдельный параметр `runtime.git.timeout-seconds` с возможностью переопределения через переменную окружения и значением по умолчанию 900 секунд.
- Перевести Git-операции запуска, которые сейчас используют `SettingsService.getAiTimeoutSeconds()`, на новый параметр.
- Сохранить существующее использование `aiTimeoutSeconds` для AI-агентов и command-нод, а также явно заданные таймауты отдельных Git-вызовов и независимый HTTP-таймаут SCM API.
- Обновить тесты и эксплуатационную справку, которая рекомендует менять `aiTimeoutSeconds` при Git-таймаутах.

## Capabilities

### New Capabilities

- `git-operation-timeout`: независимая конфигурация таймаута Git-команд запуска и её изоляция от настроек AI и command-операций.

### Modified Capabilities

## Impact

- Конфигурация backend: `backend/src/main/resources/application.yml`.
- Запуск Git-команд: `RunGitCommandRunner`, `RunPublishService`, `RunGitReviewCore`, `WorkBranchService`, `CheckpointService` и `GateApproveCommitService`.
- Соответствующие unit/integration-тесты backend и справка по диагностике публикации.
- REST API, схема БД и пользовательские runtime-настройки не меняются.
