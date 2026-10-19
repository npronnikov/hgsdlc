# Proposal

## Why

Участник с ролью DEV получает `Actor role is not allowed for this gate` при открытии human approval с `assignee: DEV`, если нода записана через `type: human_approval`. Загрузка changes/diff проверяет только `node_kind`, ошибочно переключается на legacy `allowed_roles` и требует TEAM_MEMBER.

## What Changes

- Распознавать human approval при чтении changes/diff по эффективному типу ноды с поддержкой существующего `type: human_approval` и `node_kind: human_approval`.
- Применять к approval существующее право просмотра run независимо от assignee-роли; сохранять проверки активности аккаунта и нового approval-контракта.
- Уточнить требование чтения кода гейта: доступ к changes/diff не зависит от способа записи типа ноды.
- Добавить регрессионные проверки DEV-assignee, участника с другой ролью, командных границ и неизменного human_input `allowed_roles`.

## Capabilities

### New Capabilities

Нет.

### Modified Capabilities

- `team-role-review-access`: уточнить `Read access and server-derived permissions`, явно охватив changes/diff и оба существующих представления типа approval-ноды.

## Impact

- Backend: `GitReviewService.enforceGateRole`, вызываемый из `collectGateChanges` и `buildGateDiff`.
- Проверки: существующие service-тесты GitReviewService и HTTP/security-тесты `GateReviewControllerTest`; parser-тесты подтверждают реальные snapshots с полем `type`.
- Сохраняются API, формат snapshot, схема БД, точные assignee/reviewer-права и самостоятельный human_input контракт. Исправление не требует менять пользовательские YAML, роли, frontend или перезапускать валидный run с новым approval-контрактом.
- Старые approval run без `role_review_v1` остаются неподдерживаемыми; миграция таких run не входит в изменение.
