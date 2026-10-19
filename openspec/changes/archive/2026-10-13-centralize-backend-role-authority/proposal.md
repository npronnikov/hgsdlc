# Proposal

## Why

Frontend хранит собственные списки ролей, defaults и матрицу прав, повторяя backend-авторизацию. Это уже привело к расхождению вариантов ролей human_input и требует изменения frontend при изменении серверной модели ролей; оставшиеся дубли в backend затрудняют согласованное исправление правил.

## What Changes

- Сделать backend единственным владельцем идентификаторов ролей, их каталогов, defaults, отображаемых названий и правил доступа. Frontend получает роли как непрозрачные строки и использует серверные permissions для действий и навигации.
- Добавить общий серверный каталог ролей для управления пользователями и настройки flow, а в login/me — проекцию разрешений текущего пользователя. Удалить frontend enum/списки ролей, проверки конкретных role ids, role-to-capability таблицы и ролевые defaults.
- Переиспользовать существующие backend guards для вычисления permissions; предоставить выбранному human_input gate серверные права чтения кода, submit и rework. Сохранить существующий `/review.permissions` для human_approval.
- Перевести flow editor на серверные варианты/defaults и read-only validation endpoint, переиспользующий существующие parser/validator. Сохранить сырой YAML, неизвестные значения и legacy-поля до ответа валидации, исключая молчаливую потерю данных при round-trip.
- Устранить оставшиеся дубли backend: batch-проекцию display names, преобразование legacy/global/team ролей, разбор snapshot/поиск node и повторные gate role checks. Убрать отдельный ненастроенный mapper из HumanApprovalContract; согласовать approval-role schemas с TeamRole.
- Сохранить текущие роли и политику доступа, snapshot/receipt форматы, UUID ownership, фазовые ограничения и уже выполненный рефакторинг рабочей ветки. Новая модель ролей, новый permission engine и изменение истории run не требуются.

## Capabilities

### New Capabilities

- `backend-role-authority`: серверный каталог ролей, permissions пользователя и frontend без знания конкретных ролей, включая навигацию, формы и недоступность действий при отсутствии серверных сведений.

### Modified Capabilities

- `human-approval-role-review`: flow editor получает assignment options/defaults от backend и показывает серверные ошибки без локального whitelist ролей или потери YAML-полей.
- `team-role-review-access`: actor-specific permissions выбранного human_input gate и использование серверных разрешений во всех gate/pipeline представлениях.

## Impact

- Backend: auth REST projections; AuthorizationService и существующие guards; UserManagementService/SeedUserInitializer; runtime query/REST projections; GateDecisionPolicyService, GitReviewService, HumanApprovalContract; review result assemblers; JSON schema resolution.
- Frontend: AuthContext, shared RBAC/guards, routes/navigation, run routes, users forms/statistics, flow serializer/editor, gate/pipeline hooks и их tests.
- API: аддитивные role-catalog и read-only flow-validation endpoints, permissions в login/me и actor-specific input-gate projection. Имеющиеся поля ролей и review API сохраняются; persisted receipts не обогащаются текущими permissions.
- Новые зависимости и DB-миграции не планируются. Backend и frontend поставляются согласованно; новый frontend при отсутствии новых полей запрещает соответствующие действия и предлагает повторную загрузку, без fallback на локальные роли.
