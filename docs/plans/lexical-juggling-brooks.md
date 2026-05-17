# План реализации: External Run Launch + API Keys (после рефакторинга)

## Цель
- Дать внешний API для запуска ранa.
- Доступ к внешнему API только по API-ключам (не по user-сессии).
- Для каждого ключа обязательно задавать список разрешённых флоу (множественный выбор).
- Для внешнего запуска обязателен заголовок `Idempotency-Key`.
- Встроить управление ключами в раздел `Settings -> API Keys`.

## Текущий baseline (актуально после рефакторинга)
- Runtime launch уже реализован в `POST /api/runs` через:
  - `RuntimeController`
  - `RuntimeCommandService`
  - `RunLifecycleService`
  - `RunStateTxService`
- Идемпотентность уже есть через `@Idempotent` + `IdempotencyInterceptor` (заголовок `Idempotency-Key`).
- Auth сейчас сессионный (`Bearer`) через `TokenAuthFilter` и таблицу `sessions`.
- В UI раздел `API Keys` уже есть в навигации `Settings`, но пока заглушка.

## Ключевые решения
1. Внешний endpoint отдельный: `POST /api/external/v1/runs/launch`, а не переиспользование `/api/runs` напрямую.
2. API key хранится как hash + prefix; plaintext показывается только один раз при создании.
3. Разрешения ключа по флоу задаются обязательно и множественно: минимум 1 flow.
4. Разрешение хранится по `flow_id` (не по `canonical_name`), чтобы ключ не ломался при выпуске новых версий флоу.
5. Для запуска проверяем:
  - ключ активен и не протух;
  - `flow_id` из запрошенного `flow_canonical_name` входит в allowlist ключа.
6. `Idempotency-Key` обязателен для внешнего launch так же, как для внутреннего create run.

---

## Шаг 1. Схема БД для API-ключей и allowlist флоу
**Сложность:** high

**Файлы:**
- `backend/src/main/resources/db/changelog/053-api-keys.sql` (новый)
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml`

**Что делаем:**
- Таблица `api_keys`:
  - `id UUID PK`
  - `name VARCHAR(...)`
  - `key_prefix VARCHAR(...) UNIQUE`
  - `key_hash VARCHAR(...)`
  - `expires_at TIMESTAMPTZ NOT NULL`
  - `revoked_at TIMESTAMPTZ NULL`
  - `last_used_at TIMESTAMPTZ NULL`
  - `created_at TIMESTAMPTZ NOT NULL`
  - `created_by VARCHAR(...) NOT NULL`
- Таблица связки `api_key_allowed_flows`:
  - `api_key_id UUID FK -> api_keys.id ON DELETE CASCADE`
  - `flow_id VARCHAR(...) NOT NULL`
  - `PRIMARY KEY (api_key_id, flow_id)`

**Критерии приемки:**
- Liquibase проходит.
- Индексы на `key_prefix`, `expires_at`, `revoked_at` добавлены.

---

## Шаг 2. Domain + persistence слой API keys
**Сложность:** high

**Файлы:**
- `backend/src/main/java/ru/hgd/sdlc/domain/auth/ApiKeyEntity.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/domain/auth/ApiKeyAllowedFlowEntity.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/ApiKeyJpaRepository.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/ApiKeyAllowedFlowJpaRepository.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java`

**Что делаем:**
- Добавляем JPA-сущности и репозитории.
- Добавляем query-методы:
  - поиск ключа по `keyPrefix`;
  - список ключей;
  - чтение allowlist флоу по ключу.

**Критерии приемки:**
- `./gradlew compileJava compileTestJava` проходит.

---

## Шаг 3. Application-сервис API keys (create/list/revoke/authenticate)
**Сложность:** high

**Файлы:**
- `backend/src/main/java/ru/hgd/sdlc/application/auth/ApiKeyService.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/application/auth/port/in/ApiKeyCommandUseCase.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/application/auth/port/in/ApiKeyQueryUseCase.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/ApiKeyRepository.java` (новый adapter port)

**Что делаем:**
- `createApiKey(name, expiresAt, flowIds, actor)`:
  - валидация `flowIds` обязательна (`size >= 1`);
  - валидация существования `flow_id` среди доступных флоу каталога;
  - генерация секрета, сохранение только hash/prefix;
  - возврат plaintext только в этом ответе.
- `listApiKeys()`:
  - возвращать метаданные + allowlist флоу, без секрета.
- `revokeApiKey(id)`:
  - проставлять `revoked_at`.
- `authenticateApiKey(rawToken)`:
  - разобрать prefix, загрузить запись, сверить hash, проверить `expires_at/revoked_at`.

**Критерии приемки:**
- Нельзя создать ключ без flow allowlist.
- Нельзя создать ключ с несуществующим flow_id.
- После revoke ключ не аутентифицируется.

---

## Шаг 4. Security: фильтр API key и principal интеграции
**Сложность:** high

**Файлы:**
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/auth/ApiKeyAuthFilter.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java`

**Что делаем:**
- Добавляем `ApiKeyAuthFilter`:
  - читает `Authorization: ApiKey <token>`;
  - аутентифицирует через `ApiKeyService`;
  - кладёт в `SecurityContext` principal интеграции с набором разрешённых `flow_id`.
- Порядок фильтров:
  - `ApiKeyAuthFilter` + `TokenAuthFilter`, чтобы не ломать текущий UI-auth.
- Для external endpoint запретить fallback на user-session: только API key principal.

**Критерии приемки:**
- `Authorization: Bearer ...` не даёт доступ к `/api/external/v1/**`.
- `Authorization: ApiKey ...` даёт доступ только при валидном ключе.

---

## Шаг 5. External runtime endpoint с обязательным Idempotency-Key
**Сложность:** high

**Файлы:**
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/ExternalRuntimeController.java` (новый)
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java` (переиспользование/вынесение mapper-части)
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java` (минимальная доработка для actor id при machine launch)

**Что делаем:**
- `POST /api/external/v1/runs/launch`
- Аннотация `@Idempotent(scope = "runs.external.launch")`.
- Проверка allowlist:
  - из `flow_canonical_name` загружается `FlowVersion`,
  - берётся `flow_id`,
  - `flow_id` должен быть разрешён в ключе.
- Затем вызываем существующий pipeline `createRun(...)` + `dispatchStartRun(...)`.

**Запрос (минимум):**
- `project_id`
- `flow_canonical_name`
- `feature_request`
- optional: `target_branch`, `publish_mode`, `work_branch`, `pr_commit_strategy`, `debug_mode`

**Критерии приемки:**
- Без `Idempotency-Key` -> `400`.
- С ключом, но flow вне allowlist -> `403`.
- С валидным ключом и разрешённым flow -> `201`.

---

## Шаг 6. Admin API в Settings для управления ключами
**Сложность:** medium

**Файлы:**
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java`

**Что делаем:**
- Добавляем endpoints:
  - `GET /api/settings/api-keys`
  - `POST /api/settings/api-keys`
  - `POST /api/settings/api-keys/{id}/revoke`
- Защита: `@PreAuthorize("hasRole('ADMIN')")`.
- В create request обязательно:
  - `name`
  - `expires_at`
  - `allowed_flow_ids` (array, min 1, unique)
- В create response вернуть:
  - `api_key` (plaintext, one-time)
  - метаданные ключа.

**Критерии приемки:**
- API-ключ нельзя создать без `allowed_flow_ids`.
- Список ключей не содержит секрет.

---

## Шаг 7. UI Settings -> API Keys (реализация заглушки)
**Сложность:** high

**Файлы:**
- `frontend/src/pages/Settings.jsx`
- `frontend/src/api/request.js` (опционально helper для Idempotency-Key)

**Что делаем:**
- Вместо заглушки отрисовать полноценный раздел:
  - таблица ключей;
  - кнопка `Generate API Key`;
  - revoke action.
- В модалке создания:
  - name,
  - expiresAt/TTL,
  - обязательный multi-select `Allowed Flows`.
- Список flow для выбора грузить из `/api/flows` (использовать `flow_id` как value, label = `title (flow_id)`).
- На create отправлять `Idempotency-Key` header.
- После create показать plaintext токен один раз (modal + copy button).

**Критерии приемки:**
- Кнопка create disabled, пока не выбран хотя бы 1 flow.
- После перезагрузки страницы plaintext токен не виден.

---

## Шаг 8. Очистка/операционка и observability
**Сложность:** medium

**Файлы:**
- `backend/src/main/java/ru/hgd/sdlc/application/auth/ApiKeyCleanupJob.java` (новый)
- (опционально) audit hooks в runtime/auth сервисах

**Что делаем:**
- `@Scheduled` cleanup expired/revoked keys по retention-политике.
- На успешной auth обновлять `last_used_at`.
- Логировать ключевые события: create/revoke/external launch denied by flow ACL.

**Критерии приемки:**
- Просроченные ключи не проходят auth.
- `last_used_at` обновляется при успешном вызове.

---

## Шаг 9. Тесты + документация
**Сложность:** high

**Файлы:**
- `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java` (или новый `ExternalRuntimeControllerTest`)
- `docs/analytics/api/openapi.yaml`
- `docs/architecture/er.md`
- `docs/architecture/sequence.md`
- `docs/architecture/state.md`

**Что покрываем:**
- create/list/revoke ключей;
- обязательность `allowed_flow_ids`;
- обязательность `Idempotency-Key` на external launch;
- запрет запуска неразрешённого flow;
- успешный запуск разрешённого flow.

**Критерии приемки:**
- Backend test suite зелёный.
- OpenAPI и архитектурные диаграммы отражают новую модель (`api_keys`, `api_key_allowed_flows`, `external run launch`).

---

## Контракт ограничений (фиксируем явно)
1. `Idempotency-Key` для `POST /api/external/v1/runs/launch` обязателен.
2. При создании API-ключа `allowed_flow_ids` обязателен и содержит минимум 1 элемент.
3. Ключ может запускать только флоу из своего allowlist.
4. Управление ключами доступно только `ADMIN` и только в `Settings -> API Keys`.

---

## Риски и меры
- Риск: путаница `flow_id` vs `flow_canonical_name`.
  - Мера: хранить ACL по `flow_id`, а на launch делать server-side resolve canonical -> flow_id.
- Риск: утечка секрета ключа.
  - Мера: хранить только hash, показывать plaintext только 1 раз.
- Риск: регресс текущей user-auth.
  - Мера: изолировать external endpoint и не менять поведение внутренних `/api/**` с Bearer-сессиями.

---

## Рекомендуемый порядок коммитов
1. Liquibase + entities/repositories (`api_keys`, `api_key_allowed_flows`).
2. `ApiKeyService` + auth filter + `SecurityConfig`.
3. `ExternalRuntimeController` + ACL flow check + idempotency.
4. Settings API for keys.
5. Frontend `Settings -> API Keys`.
6. Tests + OpenAPI + architecture docs.
