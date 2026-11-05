# Proposal

## Why

Исправимые ошибки пользовательского ввода превращаются в `500 Internal server error`, теряют поле/причину между backend и frontend либо ошибочно показываются как успешная операция. Аудит обнаружил проблему во всём API, а не только в сохранении flow и skill; отдельные переводы строк не устранят пропуски проверок, несовместимые форматы деталей и неверную классификацию отказов.

## What Changes

- Ввести аддитивный контракт структурированных нарушений: стабильный код правила, путь поля, безопасное сообщение и параметры ограничения. Сохранить существующий envelope, публичные error codes, `message`, строковый `details.errors` и read-only flow validation contract.
- Проверять фактически сохраняемые и производные значения до записи: ограничения каталога flow/skill/subagent и import/repair, проектов/репозиториев, команд/пользователей, SCM/API keys/MCP/webhooks, запусков/расписаний и idempotency headers. Закрыть `null` внутри коллекций, ошибочные cursor/date/type и отсутствующие ссылки, выявленные аудитом.
- Предотвращать отложенные отказы из-за node IDs, external-gate bindings и путей артефактов, не меняя правила ролей, доступа, версионирования и Git defaults.
- Различать invalid input, conflict и unexpected failure; возвращать штатные HTTP 400/409/405/415/413, не выдавать SQL/stack traces и не называть любое нарушение БД дубликатом имени.
- Унифицировать transport и локализацию frontend для одиночных/множественных ошибок, field errors, blob и streaming HTTP failures. Показывать ошибку возле доступного поля и полную сводку без потери draft и без применения устаревших ответов.
- Не показывать success для неудачного ручного запуска расписания; сохранять безопасную причину отказа в schedule/repair/benchmark indexing reports, включая частично успешные операции.
- Добавить регрессионные проверки по конкретной матрице аудита и проверку совместимости старых и новых клиентов/ответов.

## Capabilities

### New Capabilities

- `api-validation-errors`: единый безопасный и обратно совместимый API-контракт ошибок, нарушения полей и классификация HTTP/persistence failures.
- `resource-input-validation`: проверки входных, нормализованных и производных значений во всех перечисленных ресурсах, включая read-only validation и catalog import.
- `frontend-error-feedback`: единый разбор, ru/en-локализация, field feedback, доступная полная сводка и сохранение draft при отказе.
- `operation-error-reporting`: достоверные результаты schedule trigger, catalog repair и benchmark indexing без ложного успеха и молчаливой потери ошибок.

### Modified Capabilities

Нет. Новые требования дополняют существующие `backend-role-authority`, `flow-editor-version-selection` и `project-repository-form`, сохраняя их роли/defaults, read-only validation, ownership ответов и правила ввода репозиториев.

## Impact

- Backend: `adapters/rest/ApiError`, `GlobalExceptionHandler`, REST mappers, `domain/shared/ValidationException`, application validators/services каталога, auth/team/project/settings/webhook/execution/benchmark и import/report paths.
- Frontend: `shared/api/request.ts`, `shared/lib/errorMessages.ts`, `shared/ui/notifications.ts`, локали, редакторы каталога/flow, формы управления ресурсами, расписания, repair/indexing и rename чата.
- API: аддитивные `violations` и operation diagnostics; исправление ошибочных HTTP statuses и проверок, ранее допускавших невалидный ввод. Валидные запросы, успешные response fields и текущая idempotency/replay semantics сохраняются.
- Тесты: JUnit/MockMvc/H2, существующий opt-in PostgreSQL test pattern, Vitest/Testing Library; UI screenshots при реализации. Новые runtime-зависимости и расширение колонок БД не требуются; для сохранения schedule diagnostics добавляется nullable TEXT column отдельным Liquibase changeset без изменения старых миграций.
- Вне scope: редизайн бизнес-валидации, смена лимитов/схемы версий, очистка исторических данных, перестройка auth/roles, переписывание ACP in-band протокола и глобальная замена всех внутренних исключений без связи с публичными отказами.
