# План реализации

## Краткое резюме
Нужно внедрить управляемый PO-flow: доступ к запуску только для явно разрешенных флоу, прозрачный статус деплоя после прогона и механизм promotion в прод по кнопке. План разбит на 9 шагов от БД и домена до API, UI и тестов, чтобы изменения шли от фундамента к поверхности без длительных «некомпилируемых» фаз. Основной риск: смешение понятий `publish` и `deploy`, поэтому они разделяются в модели и интерфейсах.

## Архитектурные решения
- **Решение 1**: PO-доступ описывается как политика флоу-версии (PO policy), а не как глобальная роль.  
  Почему: текущий `skip_gates` для `PRODUCT_OWNER` слишком широкий и не выполняет требование «помечать конкретный флоу».
- **Решение 2**: promotion оформляется как отдельная сущность/процесс (`run_promotion_requests`), а не как «просто сразу создать новый run».  
  Почему: нужна аудитируемость, повторяемость, идемпотентность и понятный статус кнопки «хочу в прод».
- **Решение 3**: `publish_status` и `deployment_status` независимы.  
  Почему: publish (commit/push/pr) уже есть в runtime, а deploy выполняется внешним CI/CD и живет своей жизнью.
- **Решение 4**: для назначения PO policy у `TECH_APPROVER` делается отдельный API endpoint, без расширения прав на полный редактор flow.  
  Почему: не повышаем роль до полного `flow save`, минимизируем риск случайной правки графа.

---

## Шаги реализации

### Шаг 1 — Схема БД и доменные enum/поля (сложность: high)
**Цель**: заложить хранение PO policy, promotion и deploy-статусов в схему и доменные сущности.

**Файлы**:
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — подключить новый changeset.
- `backend/src/main/resources/db/changelog/052-po-promotion.sql` — добавить поля PO policy в `flows`, поля деплоя/канала запуска в `runs`, новую таблицу `run_promotion_requests`.
- `backend/src/main/java/ru/hgd/sdlc/flow/domain/FlowVersion.java` — добавить поля PO policy.
- `backend/src/main/java/ru/hgd/sdlc/runtime/domain/RunEntity.java` — добавить `launch_channel`, `source_run_id`, `deployment_status`, `deployment_url`, `deployment_updated_at`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/domain/*` — добавить enum-ы: `RunLaunchChannel`, `DeploymentStatus`, `PromotionStrategy`, `RunPromotionStatus`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/domain/RunPromotionRequestEntity.java` — новая сущность.

**Детали реализации**:
```java
// FlowVersion
@Column(name = "po_enabled", nullable = false)
private boolean poEnabled;

@Column(name = "po_promotion_strategy", length = 64)
private String poPromotionStrategy;

// RunEntity
@Enumerated(EnumType.STRING)
@Column(name = "deployment_status", length = 32)
private DeploymentStatus deploymentStatus;
```

**Зависит от**: нет зависимостей.

**Критерии приемки шага**:
- Liquibase применяет миграцию без ошибок.
- Приложение стартует, Hibernate-маппинг корректен.
- `./gradlew compileJava` проходит.

**Проверка**:
- `cd backend && ./gradlew compileJava`

---

### Шаг 2 — Репозитории и базовые DTO для promotion/deploy (сложность: medium)
**Цель**: подготовить слой доступа к данным и транспортные структуры для новых сценариев.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/infrastructure/RunRepository.java` — методы выборки по `source_run_id`, `launch_channel`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/infrastructure/RunPromotionRequestRepository.java` — новый репозиторий.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/dto/*` — DTO для promotion статуса и deploy callback результата.

**Детали реализации**:
```java
public interface RunPromotionRequestRepository extends JpaRepository<RunPromotionRequestEntity, UUID> {
    Optional<RunPromotionRequestEntity> findFirstBySourceRunIdOrderByCreatedAtDesc(UUID sourceRunId);
}
```

**Зависит от**: шаг 1.

**Критерии приемки шага**:
- Репозитории собираются.
- Чтение/сохранение promotion сущности работает в unit-тесте репозитория.

**Проверка**:
- `cd backend && ./gradlew compileJava compileTestJava`

---

### Шаг 3 — PO policy в flow API и валидация (сложность: high)
**Цель**: дать администратору/тех.апруверу механизм помечать флоу как доступный PO и задавать стратегию promotion.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/flow/api/FlowResponse.java` — вернуть PO policy.
- `backend/src/main/java/ru/hgd/sdlc/flow/api/FlowSummaryResponse.java` — вернуть PO policy флаги.
- `backend/src/main/java/ru/hgd/sdlc/flow/api/FlowController.java` — endpoint обновления PO policy (ограниченный).
- `backend/src/main/java/ru/hgd/sdlc/flow/application/FlowService.java` — валидация и сохранение PO policy.
- `backend/src/main/java/ru/hgd/sdlc/auth/domain/Role.java` — использовать текущие роли `ADMIN` + `TECH_APPROVER` в policy-endpoint guard.

**Детали реализации**:
```java
@PostMapping("/{flowId}/versions/{version}/po-policy")
@PreAuthorize("hasAnyRole('ADMIN','TECH_APPROVER')")
public FlowResponse updatePoPolicy(...) { ... }

if (poEnabled && promotionStrategy == RUN_PROMOTION_FLOW && isBlank(promotionFlowCanonicalName)) {
    throw new ValidationException("promotion_flow_canonical_name is required");
}
```

**Зависит от**: шаги 1-2.

**Критерии приемки шага**:
- Тех.апрувер может менять только PO policy, но не весь flow YAML.
- Некорректные комбинации policy отклоняются валидатором.
- PO policy видна в `/api/flows` и `/api/flows/{flowId}`.

**Проверка**:
- `cd backend && ./gradlew test --tests *Flow*`

---

### Шаг 4 — Контроль запуска run по PO policy (сложность: high)
**Цель**: убрать глобальную «магическую» логику `PRODUCT_OWNER -> skip_gates` и привязать поведение к policy выбранного флоу.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/command/CreateRunCommand.java` — добавить `launchChannel`, `sourceRunId`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java` — принять/вернуть новые поля.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java` — policy check и вычисление `skipGates` из flow policy + launch channel.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunStepService.java` — сохранить поведение skip/open gate, но вызывать его на основе нового `skipGates`.

**Детали реализации**:
```java
boolean poLaunch = launchChannel == RunLaunchChannel.PO;
if (poLaunch && !flowVersion.isPoEnabled()) {
    throw new ForbiddenException("Flow is not enabled for product owner");
}
boolean skipGates = poLaunch; // или по policy-режиму, если добавим granular
```

**Зависит от**: шаги 1-3.

**Критерии приемки шага**:
- PO не может запустить флоу без `po_enabled=true`.
- Админ/другие роли продолжают запускать run как раньше.
- `skip_gates` больше не определяется только по единственной роли пользователя.

**Проверка**:
- `cd backend && ./gradlew test --tests *RunLifecycleService*`

---

### Шаг 5 — Promotion API и orchestration (сложность: high)
**Цель**: реализовать кнопку «понравилось, хочу в прод» как серверный сценарий с выбором стратегии.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java` — `POST /api/runs/{runId}/promote`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunPromotionService.java` — новый сервис orchestration.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RuntimeCommandService.java` — фасадный метод promote.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java` — audit event-ы promotion.

**Детали реализации**:
```java
switch (flowPolicy.promotionStrategy()) {
    case RERUN_SAME_FLOW_WITH_GATES -> createRun(... launchChannel=PROMOTION, skipGates=false ...);
    case RUN_PROMOTION_FLOW -> createRun(... flowCanonical=policy.promotionFlowCanonicalName ...);
}
```

**Зависит от**: шаги 1-4.

**Критерии приемки шага**:
- Promotion доступен только для завершенного исходного run (например, `completed`).
- Повторный клик с тем же idempotency key не создает дубликаты.
- В `run_promotion_requests` сохраняются `source_run_id`, стратегия, `target_run_id`, статусы.

**Проверка**:
- `cd backend && ./gradlew test --tests *Promotion*`

---

### Шаг 6 — Интеграция deploy-статуса (сложность: medium)
**Цель**: показывать PO реальный статус деплоя из внешнего CI/CD.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java` — endpoint callback, например `POST /api/runs/{runId}/deployment/callback`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunDeploymentStatusService.java` — валидация и обновление статуса.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java` — audit `deployment_status_updated`.
- `backend/src/main/resources/application.yml` — секрет/токен интеграции callback.

**Детали реализации**:
```java
if (!Objects.equals(request.token(), settingsService.getDeploymentWebhookToken())) {
    throw new ForbiddenException("Invalid deployment callback token");
}
run.setDeploymentStatus(DeploymentStatus.valueOf(request.status().toUpperCase()));
```

**Зависит от**: шаг 1.

**Критерии приемки шага**:
- Callback защищен токеном.
- Статус меняется независимо от `publish_status`.
- Повторные callback-обновления корректно перетирают статус и пишут аудит.

**Проверка**:
- `cd backend && ./gradlew test --tests *Deployment*`

---

### Шаг 7 — Frontend: Admin/Approver настройка PO policy (сложность: medium)
**Цель**: дать интерфейс, где можно пометить флоу «доступен PO» и задать стратегию promotion.

**Файлы**:
- `frontend/src/components/flow/FlowMetaPanel.jsx` — блок PO policy.
- `frontend/src/hooks/useFlowEditor.js` — загрузка/сохранение полей policy.
- `frontend/src/pages/FlowEditor.jsx` — кнопка/модал сохранения PO policy.
- `frontend/src/auth/AuthContext.jsx` и/или роутинг guard — проверка ролей для возможности правки policy.

**Детали реализации**:
```jsx
<Switch checked={flowMeta.po_enabled} onChange={(v) => setFlowMeta({ ...flowMeta, po_enabled: v })} />
<Select options={[{value:'rerun_same_flow_with_gates'}, {value:'run_promotion_flow'}]} />
```

**Зависит от**: шаг 3.

**Критерии приемки шага**:
- Админ/тех.апрувер может управлять policy.
- Пользователи без нужных ролей видят policy read-only или не видят блок вовсе.
- Сохранение policy не ломает существующее сохранение flow.

**Проверка**:
- `cd frontend && npm run build`

---

### Шаг 8 — Frontend: PO pipeline (deploy status + кнопка promote) (сложность: high)
**Цель**: на PO-экране показывать deploy status и дать кнопкой запускать promotion.

**Файлы**:
- `frontend/src/pages/ProductPipelineMvp.jsx` — фильтр флоу по `po_enabled`, статус деплоя, action promote.
- `frontend/src/pages/RunConsole.jsx` — отображение `deployment_status` и статус promotion.
- `frontend/src/components/StatusTag.jsx` — визуал для новых статусов (`deployment_*`, `promotion_*`).
- `frontend/src/api/request.js` — типовые вызовы новых endpoint.

**Детали реализации**:
```jsx
const canPromote = run?.status === 'completed' && run?.launch_channel === 'po';
<Button disabled={!canPromote} onClick={promoteToProd}>Понравилось, хочу в прод</Button>
<StatusTag value={run?.deployment_status || 'unknown'} />
```

**Зависит от**: шаги 4-6.

**Критерии приемки шага**:
- В PO launch доступны только флоу с `po_enabled`.
- После завершения run PO видит deploy status.
- Кнопка promote создает promotion request и отражает progress/result.

**Проверка**:
- `cd frontend && npm run build`
- Ручной e2e smoke: launch PO run -> complete -> promote -> callback deploy.

---

### Шаг 9 — Тесты, документация интеграции и выпуск (сложность: medium)
**Цель**: закрыть регрессионные риски и описать внешний контракт для CI.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/runtime/*` — интеграционные тесты create-run policy, promotion, deploy callback.
- `frontend/src/pages/*` (тесты при наличии текущей инфраструктуры) — smoke-тесты UI.
- `docs/analytics/api/openapi.yaml` — новые endpoint/поля response.
- `docs/latest_plans.md` или отдельный `docs/po-promotion.md` — сценарии эксплуатации и ограничения.

**Детали реализации**:
```java
// Integration: PO cannot launch non-enabled flow
assertThatThrownBy(() -> createRunAsPo(nonEnabledFlow)).hasMessageContaining("not enabled");
```

**Зависит от**: шаги 1-8.

**Критерии приемки шага**:
- backend тесты по новой логике проходят.
- OpenAPI отражает новые контракты.
- Документация по CI callback и promotion стратегии актуальна.

**Проверка**:
- `cd backend && ./gradlew test`
- `cd frontend && npm run build`

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Перепутать `publish_status` и `deployment_status` | med | high | Явно разделить поля/enum/лейблы в API и UI, добавить тесты на независимые переходы |
| Сломать текущий запуск run из-за изменения `CreateRunCommand` | med | high | Вводить новые поля backward-compatible, default значения и контрактные тесты `/api/runs` |
| Неправильно ограничить права `TECH_APPROVER` | med | high | Отдельный endpoint для PO policy + `@PreAuthorize`, без расширения прав на полный flow save |
| Дубли promotion при двойном клике | high | med | Idempotency-Key для promote endpoint + уникальные ограничения в `run_promotion_requests` |
| Callback от CI будет небезопасен | med | high | Подписанный токен/secret, аудит всех вызовов, rate limit/валидация источника |
| Регрессии в PO UI сценарии | med | med | E2E smoke-чеклист + ручная проверка role-based отображения |

## Критические точки

- **Критическая точка 1**: шаг 4 (изменение логики `skip_gates`) — может затронуть все текущие runtime-сценарии.
- **Критическая точка 2**: шаг 5 (promotion orchestration) — нужен строгий контроль идемпотентности и статусов.
- **Критическая точка 3**: шаг 6 (deploy callback) — интеграция с внешним CI/CD требует безопасности и четкого контракта.

## Итоговые критерии готовности

- [ ] `cd backend && ./gradlew test` — все backend тесты проходят
- [ ] `cd frontend && npm run build` — frontend собирается
- [ ] PO может запускать только флоу с включенной PO policy
- [ ] Для PO-run отображается отдельный `deployment_status` после callback от CI/CD
- [ ] На завершенном PO-run доступна кнопка promotion в прод
- [ ] Promotion запускает стратегию, заданную админом/тех.апрувером
- [ ] Аудит содержит цепочку: PO launch -> run completion -> promotion request -> promoted run -> deploy status updates
