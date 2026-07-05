# Suite E — Rule publication pipeline: spike notes

Все находки сверены вживую на стенде (`backend :8080`, свежий `npm run build && npm run preview` :4173),
через прямые curl-запросы с admin bearer-токеном и через Playwright (chromium) с настоящим логином.

## 0. Важное расхождение с брифом

Бриф предполагал: (1) эндпоинты публикации под `/api/publication/...` и (2) наблюдаемое поле —
`lifecycle_status` (draft → published/active). Оба предположения неверны:

- Реальный базовый путь контроллера — **`/api/publications`** (мн. число), не `/api/publication`.
  См. `PublicationController` (`@RequestMapping("/api/publications")`).
- `lifecycle_status` на `RuleVersion` — это **отдельное измерение** со значениями
  `ACTIVE | DEPRECATED | RETIRED` (см. `RuleLifecycleStatus.java`), не связанное с процессом
  публикации. Оно не меняется при draft→published.
  Правильные наблюдаемые поля для publication pipeline — **`status`** (`draft` → `published`,
  см. `RuleStatus.java`: `DRAFT, PUBLISHED`) и **`publication_status`**
  (`draft → pending_approval → approved/publishing → published`, либо `failed`/`rejected`;
  см. `PublicationStatus` enum и `RuleService.save` / `PublicationService`).

Итог: ground-truth ассерт в тесте должен смотреть на `data.status` (или `data.publication_status`),
**не** на `data.lifecycle_status`.

## 1. Создание draft rule — `POST /api/rules/{ruleId}/save`

Контроллер: `RuleController.save`, `@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")`,
`@Idempotent(scope = "rules.save")` → нужен заголовок `Idempotency-Key` (UUID).

Обязательные поля тела (см. `RuleService.save`, бросает `ValidationException` если отсутствуют):
- `rule_markdown` — непустая строка, **обязан** начинаться с YAML frontmatter-блока
  `---\n...\n---\n<body>` (см. `MarkdownFrontmatterParser.parse` — бросает `ValidationException`
  если нет открывающего/закрывающего `---`). Для coding_agent=claude обязательных frontmatter-полей
  нет (`RuleTemplateService.buildRequiredFrontmatter()` — пустой список для QWEN/GIGACODE/CLAUDE),
  так что валиден **`---\n{}\n---\nBody text.`**
- `resource_version` — обязателен (Long), `0` для нового `rule_id`
- `title` — непустая строка
- `description` — непустая строка
- `platform_code` — один из `FRONT | BACK | DATA` (case-insensitive, апкейсится)
- `rule_id` (в теле) — обязан совпадать с `{ruleId}` в пути; формат `^[a-z0-9][a-z0-9-_]*$`
- `coding_agent` — один из `qwen|gigacode|claude|codex` (дефисы/подчёркивания эквивалентны)
- `scope` — обязателен: `team` или `organization` (см. §3 — критично для дальнейшего пути публикации!)

Минимальное валидное тело для нового draft-правила:
```json
{
  "title": "E2E Spike Rule",
  "description": "Spike rule for publication pipeline test",
  "rule_id": "e2e-rule-<ts>",
  "coding_agent": "claude",
  "team_code": null,
  "platform_code": "BACK",
  "tags": [],
  "rule_kind": "coding-style",
  "scope": "team",
  "lifecycle_status": "active",
  "forked_from": null,
  "forked_by": null,
  "source_ref": null,
  "source_path": null,
  "rule_markdown": "---\n{}\n---\nSpike rule body.",
  "publish": false,
  "release": false,
  "base_version": null,
  "resource_version": 0
}
```
Заголовки: `Authorization: Bearer <token>`, `Content-Type: application/json`, `Idempotency-Key: <uuid>`.

Ответ (`RuleResponse`) после создания черновика (без publish):
`status: "draft"`, `publication_status: "draft"`, `lifecycle_status: "active"`, `version: "0.1"`.

## 2. Submit на публикацию — это `publish: true` в теле `save`, НЕ отдельный вызов

Подтверждено вживую: отдельного "submit"-эндпоинта нет. Повторный `POST .../save` с тем же телом,
но `"publish": true` (и корректным `resource_version` от предыдущего save — Hibernate `@Version`
инкрементируется на 1 при каждом save черновика), переводит правило в pipeline публикации.

**КРИТИЧНО — ветвление по `scope`, определяющее весь дальнейший путь** (см. `RuleService.save`,
поле `isPrivilegedTeamPublish`, строки ~235-347):

- **`scope: "organization"`** + `publish: true` → `publication_status: "pending_approval"`,
  создаётся `PublicationRequest` (видно через `GET /api/publications/requests`). Дальше нужен
  ручной `approve` (см. §3). Но **завершение** approve-пайплайна требует настоящих SCM-креды
  (см. §3.2 — критичное ограничение стенда).
- **`scope: "team"`** + `publish: true` + автор является ADMIN/FLOW_CONFIGURATOR (т.е.
  "privileged user", а сохранять правила вообще может *только* ADMIN/FLOW_CONFIGURATOR —
  `RuleController` требует `hasAnyRole('ADMIN','FLOW_CONFIGURATOR')` на `/save`) →
  `isPrivilegedTeamPublish = true` → **прямая публикация без approve**
  (`RuleService.save` вызывает `publicationService.directPublishRule(...)` синхронно в теле
  запроса). `PublicationPipeline.publishRule` для team-scope коротит на
  `isTeamScope(scope) == true` → `db_finalize` шаг **без реального git/PR** (`sourceRef: "db"`,
  `awaitingMerge: false`) → сразу `status: "published"`, `publication_status: "published"`.

  Важно: поскольку `/api/rules/{id}/save` разрешён только ADMIN/FLOW_CONFIGURATOR, а оба этих
  global_role — "privileged" по `RuleService.isPrivilegedUser`, **любой пользователь, способный
  вообще создать rule, для team-scope всегда получает прямую публикацию** — ручной approve для
  team-scope rule в принципе недостижим через API (протестировано: TEAM_MEMBER не может вызвать
  `/save` вовсе — 500/AccessDenied, см. §3.3).

Тело второго вызова — идентично §1, но `"publish": true`, `"resource_version": <актуальный из
предыдущего save-ответа>`. Пример наблюдавшегося ответа (team-scope, admin):
```json
{
  "scope": "team",
  "status": "published",
  "publication_status": "published",
  "lifecycle_status": "active",
  "source_ref": "db",
  "source_path": "rules/<rule_id>/0.1",
  "published_at": "2026-07-05T08:28:48.804655Z"
}
```

## 3. Approve — `POST /api/publications/rules/{ruleId}/versions/{version}/approve`

Путь подтверждён: **`/api/publications/rules/...`** (не `/api/publication/...`, как в брифе).
Тело запроса не нужно (эндпоинт без `@RequestBody`). Доступ: `authorizationService
.requirePublicationAccess(user)` (platform operator = ADMIN/FLOW_CONFIGURATOR).

### 3.1 Self-approval запрещён

`PublicationService.approveRequest` бросает `ValidationException("Self-approval is not allowed")`,
если `approver.username` (case-insensitive) == `request.author`. Подтверждено вживую: admin
создаёт organization-scope draft с `publish:true` (author=admin) → `admin` пытается approve →
`400 {"error":{"code":"validation_error","message":"Self-approval is not allowed"}}`.

**Значит нужен второй пользователь-аппрувер**, отличный от автора черновика. Создан через
`POST /api/admin/users` (как в `e2e/fixtures/users.js::createUser`) с `global_role:
"FLOW_CONFIGURATOR"` (роль `ADMIN` для нового пользователя намеренно не создавалась в рамках
спайка — избыточная привилегия не нужна; `FLOW_CONFIGURATOR` уже проходит
`requirePublicationAccess`/`requireApprover`).

### 3.2 КРИТИЧНОЕ ограничение: organization-scope approve не может реально завершиться на этом стенде

Approve для organization-scope rule успешно проходит проверку self-approval и `PENDING_APPROVAL
→ APPROVED` (approval_count 0→1), но затем **сразу** запускает `PublicationPipeline.publishRule`
синхронно (не async job-поллинг), который для non-team scope **всегда** требует настоящий git
remote + SCM API:
- `loadCatalogGitSettings()` бросает `ValidationException`, если пусты `scm_api_base_url` или
  `scm_api_token` (см. `PublicationPipeline.loadCatalogGitSettings`).
- Реальные runtime settings стенда: `catalog_repo_url: "https://github.com/npronnikov/catalog.git"`,
  `scm_provider: "github"`, `scm_api_base_url: "https://api.github.com"`, **`scm_api_token: ""`**
  (пусто).
- Наблюдавшийся результат approve на organization-scope: `400
  {"error":{"code":"validation_error","message":"Publish failed: scm_api_token is required for
  PR mode"}}`.
- `ScmApiClient.createPullRequest` — жёсткий HTTP-вызов к реальному GitHub/Gitea API, нет
  no-op/local-режима. Даже backend unit-тест `PublicationServiceTest` мокает
  `CatalogGitClient`/`ScmApiClient` целиком — подтверждение, что это структурное ограничение
  пайплайна, а не недонастройка именно этого стенда.

  §3.2.1 **уточнение после повторной проверки живьём (важно, отменяет более раннюю гипотезу)**:
  `PublicationService.approveRulePublication` целиком `@Transactional`, а вызов
  `publicationPipeline.publishRule(...)` происходит СИНХРОННО внутри той же транзакции
  (`runPublishJob`). Когда `publishRule` бросает `ValidationException` из-за отсутствия
  `scm_api_token`, вся транзакция откатывается — **включая** более ранние изменения в этом же
  методе: `approveRequest` (перевод `PublicationRequest` `PENDING_APPROVAL → APPROVED`,
  инкремент `approval_count`) и запись `PublicationApproval`. Проверено вживую двойным запросом
  после неудачного approve:
  - `GET /api/publications/requests?status=pending_approval` — наш request **всё ещё в списке**,
    `status: "pending_approval"`, `approval_count: 0` (не `1`!).
  - `GET /api/rules/{id}` — `publication_status: "pending_approval"` (не `"failed"`!),
    `last_publish_error: null`.

  Т.е. неудачный approve на organization-scope — это **полный no-op** для БД (не переводит
  request в APPROVED и не переводит rule в FAILED), несмотря на то что HTTP-ответ самого
  approve-вызова содержит `400` с сообщением об ошибке `scm_api_token`. Такое поведение,
  вероятно, не является намеренным (обычно ожидался бы `FAILED`-статус для retry-сценария —
  см. `retryRulePublication`, который прямо требует `status IN (FAILED, APPROVED)`), но это
  реальное наблюдаемое поведение на данной кодовой базе, не связанное с окружением стенда —
  и вне скоупа этой задачи (см. отдельный флажок ниже).

**Вывод**: полный happy-path "draft(organization) → submit → approve → published" **не
достижим на этом стенде** без реального GitHub/Gitea токена и repo. Ручной approve **можно**
вызвать и пронаблюдать реальный self-approval guard (400 на попытке автора аппрувить своё же
правило) — но при попытке НЕ-автора approve на organization-scope без SCM-креды весь approve
транзакционно откатывается: `PublicationRequest` остаётся `pending_approval`/`approval_count=0`,
rule остаётся `publication_status: "pending_approval"` — визуально неотличимо от "approve вообще
не вызывался", хотя HTTP-ответ самого вызова — `400`.

### 3.3 TEAM_MEMBER не может даже создать rule (сопутствующий баг, вне скоупа задачи)

Попытка `POST /api/rules/{id}/save` от пользователя с `team_role: TEAM_MEMBER` (не
ADMIN/FLOW_CONFIGURATOR) возвращает **HTTP 500** `{"error":{"code":"internal_error","message":
"Internal server error"}}`, а не ожидаемый 403. В логах backend:
`org.springframework.security.authorization.AuthorizationDeniedException: Access Denied` —
необработанное `@PreAuthorize`-исключение утекает в generic 500-handler
(`GlobalExceptionHandler`). Зафиксировано как отдельный баг (не покрывается этим тест-сьютом).

## 4. Итоговая тестируемая (реально live-проходимая) цепочка для E1

Поскольку organization-scope approve не завершается без внешних креды, а team-scope approve
структурно недостижим (все, кто может сохранить rule — privileged → авто-прямая публикация),
**E1 тестирует team-scope прямую публикацию** — это по-прежнему реальный, полный,
live-наблюдаемый переход `draft → published` через настоящий publication pipeline (тот же
`RuleService.save` → `PublicationService.directPublishRule` → `PublicationPipeline.publishRule`
код, что и для approve-пути; отличие только в том, что триггер — не отдельный approve-клик, а
`publish:true` в save от privileged-пользователя, из-за scope=team короткого пути без SCM):

1. `POST /api/rules/{ruleId}/save` (`scope: "team"`, `publish: false`, `resource_version: 0`)
   → `status: "draft"`, `publication_status: "draft"`.
2. `POST /api/rules/{ruleId}/save` (то же тело, `publish: true`, `resource_version: 0` — тот же
   черновик обновляется на месте, т.к. `useExistingDraft` = true когда `!release`)
   → `status: "published"`, `publication_status: "published"` — **ground truth** для ассерта.
3. Браузерная проверка: `GET /#/rules`, карточка правила имеет класс
   `.resource-card.rule-card.status-published` и текст `.minimal-card-status` = `"Published"`.

Дополнительно (E1b, документирует реальный approve-контракт, не для основного ассерта):
organization-scope draft → `publish:true` → `pending_approval` (создан `PublicationRequest`,
видим через `GET /api/publications/requests?status=pending_approval`) → approve вторым
пользователем (не self) → approval засчитан (`approval_count: 1`), но financalize публикации
падает на `scm_api_token` — ожидаемо и задокументировано, не считается провалом теста.

## 5. Второй пользователь-аппрувер (для organization-scope self-approval demo)

Создан через `POST /api/admin/users`:
```json
{
  "username": "e2e-approver",
  "display_name": "E2E Approver",
  "password": "e2e-approver-pass",
  "roles": null,
  "global_role": "FLOW_CONFIGURATOR",
  "team_role": null,
  "team_id": null
}
```
Идемпотентно (как `createUser` в `users.js`): при 409 (username занят) — reuse.

## 6. UI-селекторы (`/#/rules`, `frontend/src/pages/Rules.jsx`)

- Список карточек: `.resource-card.rule-card`
- Класс статуса на карточке: `status-{status}` в нижнем регистре, напр. `status-published`,
  `status-draft` (см. `Rules.jsx:310`: `` `resource-card rule-card status-${(rule.status ||
  'unknown').toLowerCase()}` ``).
- Текст статуса: `.minimal-card-status` → `formatStatusLabel(rule.status)`, напр. `"Published"`,
  `"Draft"` (title-case, подчёркивания → пробелы — см. `components/StatusTag.jsx
  ::formatStatusLabel`).
- Поиск по rule_id в списке: инпут с `placeholder` содержащим "earch" (Ant Design `Input.Search`);
  фильтрация идёт через `GET /api/rules/query?search=...&lifecycleStatus=active` (список по
  умолчанию всегда фильтрует `lifecycleStatus=active` — если тестовое правило имеет
  `lifecycle_status != active`, оно не появится в `/#/rules` без явного фильтра!).
- Карточка кликабельна → переход на `/#/rules/{ruleId}` (RuleEditor).

## 7. Прочее / идемпотентность

- `rule_id` тестового прогона должен быть уникальным на запуск (`e2e-rule-<Date.now()>`), т.к.
  повторный save с `resource_version: 0` для уже существующего ruleId с существующим draft даст
  `409 ConflictException("resource_version mismatch for draft")`.
- `Idempotency-Key` заголовок обязателен на каждый `save`-вызов (иначе сработает Idempotent-кэш
  на дублирующийся ключ по умолчанию — используем `randomUUID()` на каждый вызов, как в
  `suite-b-setup.js`).
- Все ответы `/api/...` обёрнуты в `{ status, data, meta }` — читаем `.data`.
