# Design

## Context

Мотивация и scope описаны в [proposal.md](proposal.md). План строится на текущем рабочем дереве feature/multiapproval: ранее удалён CAS-захват слота, объединена сборка review state, заменён ручной JSON naming и исправлено сохранение uncertain reply. Эти изменения не нужно писать повторно.

Наблюдения по коду:

- AuthRestMapper выдаёт login/me с roles/globalRole/teamRole, но без permissions или справочника ролей.
- shared/rbac/roleModel.ts содержит собственные role lists и role-to-capability правила. Их используют routes, AppShell, SettingsPage, projects, analytics и run navigation.
- NodeBasicFields имеет отдельный старый ROLE_OPTIONS для human_input, flowSerializer проверяет whitelist и default TEAM_MEMBER, AuthContext/ReviewRole перечисляют конкретные ids.
- useGateRun и useProductPipelineDerived вычисляют gate eligibility по roles/assignee. Approval уже имеет корректный механизм GateReviewQueryService → /review.permissions.
- FlowController имеет чтение и save, но read-only validation endpoint отсутствует. FlowService.save использует FlowYamlParser и FlowValidator, а затем проверяет publish/references и сохраняет версии.
- GateReviewCommentResultAssembler и GateReviewStateResultAssembler повторяют batch lookup текущих display names. GitReviewService повторяет snapshot parsing/node lookup и input role checks; HumanApprovalContract использует отдельный new ObjectMapper.
- Global/team/legacy projection повторяется в UserManagementService, SeedUserInitializer и User. JSONSchemaValidator компилирует classpath schemas, где approval_role enum продублирован в двух ресурсах.

Существующие specs сохраняют фиксированные текущие роли, точный assignee, UUID ownership, отдельный human_input allowed_roles и отказ для legacy approval. Новый способ доставки ролей не изменяет эти правила. Требование редактора показывать ошибку legacy YAML сохраняется, но источник ошибки переносится на сервер.

## Goals / Non-Goals

**Goals:**

- Один серверный источник идентификаторов/defaults/metadata ролей и один набор правил для permissions и проверки операций.
- Frontend знает действия приложения и структуру ответа API, но не перечисляет role ids и не выводит права из роли.
- Удаление дублей через существующие guards/parser/validator/repositories, с сохранением публичных и persisted контрактов review.

**Non-Goals:**

- Новые роли, множественные командные роли, динамическое управление ролями, новый permission engine, DB-миграции.
- Переделка receipt/finalization, Git-транзакций, загрузки discussion summary или публикации internal finalization payload из первого ревью: они не входили в последний согласованный scope.
- Изменение shared run/team scope, benchmark policy, flow execution, layouts и responsive размеров.
- Повторная реализация уже выполненного рефакторинга или изменение пользовательского FLOW.yaml.

## Decisions

### 1. Каталог ролей — небольшой auth read API

Добавить GET `/api/auth/role-catalog`, доступный каждому активному аутентифицированному пользователю. Он возвращает:

- `roles`: descriptors с непрозрачным `id`, `scope` (global/team), непустым `label`, optional `color` и `category` для существующих user statistics;
- `assignments`: id lists `global_roles`, `team_roles`, `approval_assignees`, `approval_reviewers`, `human_input_roles`;
- `defaults`: `approval_assignee`, `human_input_roles`;
- `constraints`: `reviewers_exclude_assignee`, чтобы визуальное исключение assignee не стало скрытым frontend правилом.

GlobalRole и TeamRole остаются каноническими определениями. Legacy Role используется для совместимости, TECH_APPROVER не предлагается как новая роль. Отображаемые названия для ru/en выбираются backend по Accept-Language; без поддерживаемой локали используется en. Категории owner/member и global categories принадлежат backend; frontend считает/показывает группы по metadata, а не по PRODUCT_OWNER/FLOW_CONFIGURATOR. Optional цвет — только presentation data, не признак права.

AuthProvider загружает каталог один раз на session/locale и предоставляет его потребителям. Смена пользователя/locale инвалидирует текущий запрос и каталог. При ошибке есть loading/error/retry; user-defined YAML и уже показанные исторические role ids сохраняются. Неизвестный исторический id отображается как plain text id без присвоения ему возможностей.

Альтернатива — перенести только TEAM_ROLES в endpoint — оставляет правила в roleModel и не выполняет требование. Новая универсальная registry ролей не нужна.

### 2. Login/me возвращают capabilities, а не новую таблицу ролей на frontend

Добавить `permissions` в AuthUserResponse через обе существующие точки login и me. Формат — map явных boolean возможностей:

`catalog_view`, `catalog_edit`, `publication_view`, `settings_edit`, `mcp_settings_edit`, `users_manage`, `product_launch`, `run_console`, `run_list`, `benchmark`, `project_create`, `project_settings_edit`, `project_team_assign`, `cross_team_view`, `flow_debug`.

Вычисление размещается в application authz рядом с AuthorizationService. Переиспользуются общие policy predicates с существующими require guards; таблица из frontend не копируется в отдельный серверный permission engine. Перечень keys описывает действия приложения, а не role names. UI-проекция не заменяет object-specific authorize checks и не гарантирует доступ к каждому проекту/run.

Frontend использует `hasPermission(user, key)` и, при необходимости, тонкие функции canEditCatalog/canManageUsers. RequireRole/RequireAnyRole, *_ROLES и isAdmin/isProductOwner/isPlatformOperator удаляются из production consumers. AccessDenied использует общую существующую причину отказа; списки «нужных ролей» не вычисляются на клиенте. Run navigation выбирает product/console surface по доступным capabilities; приоритет для действующих корректных account types сохраняется. Cross-team links и flow-debug используют соответствующие capabilities и фактический контекст ответа.

При отсутствии/невалидном permissions соответствующие действия запрещены. Ошибка refresh не переводит UI на role-based fallback; 401 использует существующий logout, 403 сохраняет draft и допускает явный refresh без автоматического повторения mutation. Existing roles поля остаются аддитивно совместимыми.

При временном отказе RequirePermission сохраняет смонтированное содержимое только для того же actor/session, скрывая страницу и её portal surfaces. Один scoped modal holder принадлежит этой границе; подтверждения переиспользуют его через usePermissionModal и проверяют актуальный доступ перед callback. Смена actor/session уничтожает прежнее содержимое. Ответы refreshUser применяются только для последнего запроса текущей session. Идентичность draft редактора и gate не включает изменяемые permissions или gate version; запросы валидации и permissions учитывают собственную revision отдельно.

### 3. Selected gate permissions остаются контекстными

Approval потребители продолжают читать GET `/api/runtime/gates/{gateId}/review` и существующие permissions. Добавить GET `/api/runtime/gates/{gateId}/permissions` для выбранного human_input: `gate_id`, `run_id`, `gate_kind`, `phase`, `gate_version`, `permissions.can_view_code`, `permissions.can_submit`, `permissions.can_rework`.

Endpoint проверяет текущий run access по существующей политике сокрытия недоступного run. Input flags используют те же role/phase checks, что input submit/rework и input diff reads; AWAITING_INPUT и FAILED_VALIDATION остаются живыми input фазами. Закрытый/не-current input не получает write permissions. Для approval этот endpoint не используется: отсутствует вторая конкурирующая approval projection.

useGateRun и pipeline запрашивают права выбранного gate, а не сравнивают user.roles/assignee. Разрешение обсуждать, голосовать и takeover остаётся раздельным. Изменение gate A → B → A, unmount, изменение actor и поздние ответы не должны переносить permissions между контекстами. Общие auth capabilities не заменяют selected-gate flags.

### 4. Flow editor сохраняет данные, backend валидирует assignments

Добавить POST `/api/flows/validate` с `flow_yaml`. Это read-only операция с catalog-view authorization, использующая существующие FlowYamlParser → FlowValidator. Ответ содержит `valid`, `errors` и `normalized_assignments` по node id для успешно разобранных и валидных данных. Content validation errors возвращаются как `valid: false` в успешном validation response; malformed HTTP body остаётся 400. Endpoint не сохраняет версии, не публикует flow, не запускает agents и не пишет audit. Он проверяет YAML/graph semantics; save/publish дополнительно сохраняют текущие metadata/reference/access проверки и повторяют validation перед записью.

Selectors берут choices/defaults из каталога. Отсутствующий assignee показывается через server default, но не добавляется в YAML без изменения пользователем. Generic filtering reviewers применяется только по присланному constraints flag. Role ids сохраняются как строки; закрытые Role/ReviewRole unions и role whitelist удаляются. Raw unknown/invalid assignments и legacy allowed_roles не исчезают при parse/serialize. Structural YAML errors могут определяться локально; допустимость и нормализация ролей определяются сервером.

Валидация выполняется при открытии/импорте и после изменения draft через один existing editor request lifecycle, с привязкой к selected flow/version и revision draft. Устаревший ответ не снимает ошибку нового draft; server normalization применяется только к соответствующей revision. При отказе validation raw draft остаётся доступен и save/publish не трактуют его как успешно проверенный. При открытии legacy YAML показывается серверная node/field/value ошибка.

Альтернатива — убрать whitelist и ждать save — теряет требуемую диагностику при импорте. Отдельный frontend validator ролей снова создаёт два источника правил.

### 5. Backend reuse выполняется до UI migration

- В domain/auth вынести небольшие pure helpers для legacy/global/team conversion/defaults, которые нужны User, seed и UserManagementService. Их существующие требования к одной роли/команде и контекстные сообщения ошибок остаются у callers.
- В existing application/authz guards выделить общие predicates, которые будут использовать и require checks, и permissions projection. Не смешивать read access approval и human_input: approval code view определяется run view, input code view сохраняет allowed_roles.
- Общие parseFlowSnapshot/requireNode/normalizeNodeKind переиспользовать из GateDecisionPolicyService; если зависимости конкретного потребителя создают cycle, перенести эти уже существующие pure операции в один небольшой snapshot reader. Приоритет kind: непустой node_kind → type → gate_kind; поддержка type-only snapshots сохраняется.
- HumanApprovalContract разделить на чистые константы/role helpers и инъецируемые проверки payload, использующие existing JsonPayloads с настроенным ObjectMapper. Не вводить статический Spring context/service locator и не дублировать конфигурацию mapper.
- Batch display-name resolution выделить в один небольшой application helper поверх UserRepository.findAllById. Он возвращает profile names по UUID; assemblers выбирают fallback из username конкретного сохранённого сообщения/решения. Не переносить profile names в receipts и не кешировать их между запросами.
- При загрузке/компиляции approval schemas existing JsonSchemaValidator заполняет объявленную approval_role definition из канонических TeamRole names. В двух classpath ресурсах убрать вручную поддерживаемые enum lists, оставить type/definition marker. Другие schemas не меняются; parser, schema validation и catalog должны принимать одинаковые текущие approval роли.

### 6. Проверяемые границы изменений

Первая группа — backend contracts и reuse; вторая — frontend data consumption; третья — regression/cleanup. Уже исправленный reply retry и immutable state snapshot после flush сохраняются. Не создавать новые strategies, слой generic command bus, копии canonical role lists в test helper или архивы тысяч строк логов в репозитории. Tests проверяют реальные ответы/доступ, а не наличие определённых строк в исходниках.

## Risks / Trade-offs

- [Новый frontend работает со старым backend] → аддитивные API, согласованная поставка; missing capabilities/catalog блокируют соответствующие действия с retry, не выводятся из roles.
- [Capability projection расходится с mutation guard] → общие predicates и matrix tests server-side, плюс REST проверки отказа для другой команды/disabled actor.
- [Глобальная возможность ошибочно разрешает конкретный gate] → separate selected-gate projection; backend повторно проверяет текущие phase/version/access при каждом действии.
- [Асинхронная validation теряет draft или принимает старый результат] → revision/selection identity, round-trip tests с unknown role и legacy fields, явные loading/error states.
- [Удаление snapshot дублей ломает type-only input/approval] → regression tests на precedence kind, обоих gate kinds и поддерживаемых существующих snapshots.
- [Dynamic schema enum отличается от raw resource] → tests реального schema resolution; роль catalog и validator опираются на тот же enum, generic schemas проходят прежний путь.

## Migration Plan

1. Сначала реализовать общие backend helpers и аддитивные role-catalog/user/input-gate/validation contracts. Проверить старые auth/review consumers и persisted receipt fixtures.
2. Перевести frontend consumers на эти contracts, затем удалить role lists/predicates/defaults и обновить UI tests на явные server response fixtures.
3. Прогнать полные suites и browser сценарии user form, flow editor, navigation, input gate и approval history. Подтвердить отсутствие role ids в production decision logic и чистоту targeted diff.
4. Поставлять backend/frontend согласованно. При rollback откатить оба приложения; DB и persisted run data не преобразуются. Старый frontend продолжает читать сохранённые поля auth/review при временной работе с новым backend.
