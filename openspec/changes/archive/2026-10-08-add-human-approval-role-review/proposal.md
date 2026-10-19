# Proposal

## Why

Текущий human approval завершает gate одним решением и хранит inline-запросы на исправление на клиенте до отправки Rework. Нужны добровольное параллельное ревью по командным ролям и комментарии, которые сохраняются сразу, восстанавливаются после перезагрузки и доступны в истории run.

## What Changes

- Добавить командные роли `DEV`, `QA`, `SA` к существующим `PRODUCT_OWNER` и `TEAM_MEMBER`; сохранить одну командную роль и одну команду пользователя.
- Предоставить DEV/QA/SA общие командные возможности TEAM_MEMBER без подмены точной роли при assignee/reviewer-проверках. Сохранить assignee/operator takeover вне REVIEW_IN_PROGRESS и запретить его во время ревью.
- **BREAKING**: заменить `allowed_roles` у `human_approval` на scalar `assignee` и необязательный массив `reviewers`; отсутствие assignee означает `TEAM_MEMBER`. Старое поле явно отвергается, старые approval flow/run/payload не мигрируются.
- Сохранить прямые Approve/Rework; разрешить assignee/operator отправить предварительный Approve либо Rework на один цикл ревью.
- Создать по одному обязательному слоту на reviewer-роль. Первый комментарий или вердикт атомарно занимает слот; владелец и финальный вердикт не переназначаются и не отменяются.
- После завершения всех слотов автоматически применить исход при полном совпадении с предварительным вердиктом; при расхождении вернуть окончательное решение assignee/operator без второго цикла.
- Сохранять inline-комментарии и контекст repository/path/diff side/range/SHA/snippet на backend. Итоговую rework instruction собирать на сервере из общей инструкции и всех комментариев gate.
- Предоставить review state/permissions/comments API, явные версии и идемпотентность; обновить gate UI, inbox, gate modes, cancellation/recovery и benchmark интеграцию.
- Сохранить текущую оркестрацию окончательных Approve/Rework и самостоятельный контракт `human_input`.

## Capabilities

### New Capabilities

- `team-role-review-access`: командные роли, точные assignee/reviewer-права, владение слотом по user id и доступ к истории в пределах команды.
- `human-approval-role-review`: YAML-контракт, фазы gate, единственный цикл, ролевые слоты, агрегация, финальные переходы, API и runtime/UI-интеграция.
- `gate-review-comments`: немедленное сохранение неизменяемых inline-комментариев, исторический контекст и серверная сборка rework instruction.

### Modified Capabilities

Отсутствуют. Требования существующих `flow-editor-version-selection` и `assistant-gate-e2e-verification` сохраняются; новые поля редактора и новые review-фазы добавляются без изменения этих контрактов.

## Impact

- Backend: enum/identity mappings и user management, flow parser/validator/schema, gate execution/decisions/query, review persistence и REST, runtime modes/recovery/cleanup, benchmark и авторизация чтения diff.
- Frontend: admin role options/RBAC, YAML editor/serializer, gate actions/polling/history, code diff selection и comments UI, inbox и локализация RU/EN.
- Data: новые cycles/slots/comments и версии ресурсов; сохраняются исторические snapshots авторов. Комментарии переживают завершение gate/run и cleanup workspace; purge run удаляет принадлежащую ему историю согласованно.
- **BREAKING rollout**: вручную обновить и заново опубликовать flow; завершить или отменить старые активные run до согласованного обновления backend/frontend. Программной миграции и runtime fallback нет.
- Новые зависимости не требуются. Специализации, треды/ответы/resolve, edit/delete комментариев, takeover reviewer-слотов и повторное ревью того же gate вне scope. Single-instance workflow coordination сохраняет текущую границу развёртывания.

## Sources

- [Согласованный дизайн от 06.10.2026](../../../docs/superpowers/specs/2026-10-06-human-approval-role-review-design.html).
- [План реализации от 07.10.2026](../../../docs/superpowers/plans/2026-10-07-human-approval-role-review-implementation.md).

Уточнение пользователя от 07.10.2026: общие права DEV/QA/SA соответствуют TEAM_MEMBER в своей команде; assignee takeover сохраняется вне REVIEW_IN_PROGRESS. Эти решения учтены в specs/design/tasks.
