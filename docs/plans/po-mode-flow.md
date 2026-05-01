# PO-режим flow: маркер доступности + кнопка "хочу в продакшн"

## Контекст

Сейчас у Product Owner уже есть упрощённый шелл (`ProductPipelineMvp.jsx`) и автоматический `skipGates=true`, но:

1. **Любой PO может запустить любой flow.** Нет способа админу/тех-апруверу сказать «этот flow подходит PO». Нужен явный маркер.
2. **PO-прогоны коммитят кто куда.** Задумка: все PO-runы льются в одну фиксированную ветку (CI вне системы её собирает в "staging").
3. **После завершения нет способа "продвинуть в прод".** PO посмотрел результат — и тупик. Нужна кнопка "хочу в продакшн", которая стартует либо тот же flow со всеми гейтами, либо отдельный admin-указанный "production" flow.
4. **PO не видит, что именно сейчас "в проде"** — нет статуса деплоя на завершённом run-е.

Цель: дать админу настроить flow как «PO-friendly», PO — гонять его упрощённо в staging-ветку, и одной кнопкой триггерить полноценный production-прогон с полными гейтами.

## Ключевые проектные решения

### 1. Маркер "PO-runnable" на FlowVersion

Добавить на [FlowVersion.java](backend/src/main/java/ru/hgd/sdlc/flow/domain/FlowVersion.java) три новых поля:

| Поле | Тип | Назначение |
|------|-----|-----------|
| `poRunnable` | `boolean`, default `false` | Флаг «можно запускать от PO». Ставит ADMIN/FLOW_CONFIGURATOR (то же кольцо прав, что и обычное редактирование flow). |
| `poTargetBranch` | `String`, nullable | Фиксированная ветка, в которую коммитят PO-runы этого flow (например `po-staging`). При запуске PO `targetBranch`/`workBranch` форсится в это значение. Обязательно для `poRunnable=true`. |
| `poPromotionFlowCanonical` | `String`, nullable | Canonical-name flow, который запускается по кнопке "хочу в прод". Если null → кнопка скрыта (PO не может ничего продвинуть, пока admin не настроил явно). |

Миграция: `052-flow-po-mode.sql` (Liquibase, см. `db.changelog-master.yaml`).

Поскольку маркирование делает FLOW_CONFIGURATOR, расширяем существующий `FlowSaveRequest` ([flow/api](backend/src/main/java/ru/hgd/sdlc/flow/api)) и `FlowService.save` ([FlowService.java](backend/src/main/java/ru/hgd/sdlc/flow/application/FlowService.java)) тремя полями — без отдельного эндпоинта. Валидация в `FlowService`: если `poRunnable=true`, то `poTargetBranch` обязателен; `poPromotionFlowCanonical` (если задан) должен резолвиться в существующий FlowVersion.

### 2. Авторизация запуска

Сейчас `POST /api/runs` ([RuntimeController.java:70](backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java#L70)) только `authenticated()`. Добавить в [RunLifecycleService.createRun](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java#L118) проверку:

- Если у юзера эффективная роль — только `PRODUCT_OWNER` → `flow.poRunnable` обязан быть `true`, иначе `ForbiddenException`.
- Дополнительно: если PO — принудительно перезаписать `targetBranch` на `flow.poTargetBranch` (если задан) и убедиться что `skipGates` остаётся true (как сейчас в `resolveSkipGates`).

ADMIN/FLOW_CONFIGURATOR/TECH_APPROVER могут запускать любой flow как раньше.

### 3. Каталог flow для PO

`GET /api/flows/query` ([FlowController.java:47](backend/src/main/java/ru/hgd/sdlc/flow/api/FlowController.java#L47)) — добавить параметр `poRunnableOnly` и автоматически включать его, если запрос делает PO-only юзер. Альтернатива (проще): на стороне `ProductPipelineMvp.jsx` явно фильтровать по `poRunnable=true`. Выбираю второе — меньше связности.

### 4. Кнопка "хочу в продакшн" + promotion run

Backend:
- Новый эндпоинт `POST /api/runs/{id}/promote` в [RuntimeController.java](backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java).
- Сервис-метод (новый класс `RunPromotionService`): берёт исходный Run, проверяет:
  - `run.status == COMPLETED`,
  - flow исходного run-а имеет `poRunnable = true` И `poPromotionFlowCanonical != null` (если null — 404/422, кнопка не должна была быть видна),
  - юзер — создатель run-а, ADMIN или FLOW_CONFIGURATOR.
- Резолвит target-flow по `flow.poPromotionFlowCanonical` (latest version с `lifecycleStatus=ACTIVE`).
- Создаёт новый `CreateRunCommand` через [RunLifecycleService.createRun](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java#L118):
  - `featureRequest` копируется из исходного run-а,
  - `targetBranch` = главная ветка проекта (по умолчанию `main`, либо из настроек проекта),
  - `skipGates = false` принудительно (нужен новый явный параметр `forceFullGates` в `CreateRunCommand`, чтобы перебить дефолт `resolveSkipGates` для PO).
  - `publishMode` берётся из flow или дефолт PR.
- В `RunEntity` добавить поля `promotedFromRunId` (FK на runs, nullable) и `promotedToRunId` (обратная ссылка, ставится в исходный run при создании promotion run-а).

Frontend:
- В [RunConsole.jsx:145](frontend/src/pages/RunConsole.jsx#L145) и/или в `ProductPipelineMvp.jsx` около `publishHeadline` — кнопка "Хочу в продакшн" видна **только когда**:
  - `run.status == COMPLETED`,
  - `run.flowPoRunnable == true` И `run.flowPoPromotionFlowCanonical != null`,
  - `!run.promotedToRunId` (ещё не продвигали),
  - роль юзера — PRODUCT_OWNER, ADMIN или FLOW_CONFIGURATOR.
- По клику: `POST /api/runs/{id}/promote` → редирект на новый run.

### 5. Статус деплоя на исходном run-е

PO видит на завершённом PO-run-е поле "Promotion status":

| State | Что показано |
|-------|-------------|
| flow без `poPromotionFlowCanonical` | Сообщение «Продвижение в прод не настроено администратором», без кнопки |
| Promotion ещё не запущен | Кнопка "Хочу в продакшн" |
| Promotion run создан и идёт | "Продвигается в прод → [#run-id]" со статусом дочернего run-а |
| Promotion run завершён успешно | "В продакшне ✓" + ссылка на PR/коммит дочернего run-а |
| Promotion run упал | "Продвижение упало → [#run-id]" + кнопка "повторить" |

Реализация: добавить в `RunRepository` поиск по `promotedFromRunId` (или хранить обратную ссылку `promotedToRunId` на исходном Run-е после создания promotion run-а — проще для UI). API `GET /api/runs/{id}` дополняет ответ полями `promotionRunId`, `promotionRunStatus`, `promotionPrUrl`. Никаких новых событий/поллингов не нужно — UI и так перезапрашивает run.

### 6. Что НЕ делаем в этой итерации

- Не вводим в YAML-схеме нод поля типа `po_required`/`skip_in_simplified`. Текущий механизм `allowed_roles` + `skipGates` достаточен: гейт пропускается если в `allowed_roles` нет PRODUCT_OWNER. Если админу нужно, чтобы гейт обязательно прошёл и в PO-режиме — он добавляет PRODUCT_OWNER в `allowed_roles`.
- Не делаем отдельный «PO-форк» flow через `forked_from`. Если админ хочет два разных потока (упрощённый и полный) — он создаёт два flow и связывает через `poPromotionFlowCanonical`.
- Не дёргаем CI наружу: ветка `poTargetBranch` — это просто условие «лить туда»; CI деплоит её сам.

## Файлы к изменению

**Backend:**
- [backend/src/main/java/ru/hgd/sdlc/flow/domain/FlowVersion.java](backend/src/main/java/ru/hgd/sdlc/flow/domain/FlowVersion.java) — 3 поля.
- [backend/src/main/java/ru/hgd/sdlc/flow/api/FlowController.java](backend/src/main/java/ru/hgd/sdlc/flow/api/FlowController.java) — расширить `FlowSaveRequest` тремя полями (PO-config едет внутри обычного save).
- [backend/src/main/java/ru/hgd/sdlc/flow/application/FlowService.java](backend/src/main/java/ru/hgd/sdlc/flow/application/FlowService.java) — валидация PO-конфига при `save`.
- [backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java) — авторизация PO + force `targetBranch` + явный `skipGatesOverride`.
- [backend/src/main/java/ru/hgd/sdlc/runtime/application/command/CreateRunCommand.java](backend/src/main/java/ru/hgd/sdlc/runtime/application/command/CreateRunCommand.java) — поле `promotedFromRunId`, `forceFullGates`.
- [backend/src/main/java/ru/hgd/sdlc/runtime/domain/RunEntity.java](backend/src/main/java/ru/hgd/sdlc/runtime/domain/RunEntity.java) — `promotedFromRunId`, `promotedToRunId`.
- Новый: `runtime/application/service/RunPromotionService.java`.
- [backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java](backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java) — `POST /runs/{id}/promote`, расширение GET-ответа.
- Liquibase: `backend/src/main/resources/db/changelog/052-flow-po-mode.sql` + регистрация в `db.changelog-master.yaml`.

**Frontend:**
- [frontend/src/pages/FlowEditor.jsx](frontend/src/pages/FlowEditor.jsx) или новая мини-форма — секция "PO mode" (флаг + 2 поля), доступна только ADMIN/TECH_APPROVER.
- [frontend/src/pages/ProductPipelineMvp.jsx](frontend/src/pages/ProductPipelineMvp.jsx) — фильтр `poRunnable`, кнопка "Хочу в продакшн" на завершённом run-е, отображение promotion status.
- [frontend/src/pages/RunConsole.jsx](frontend/src/pages/RunConsole.jsx) — та же кнопка для ADMIN-вью.
- [frontend/src/pages/Flows.jsx](frontend/src/pages/Flows.jsx) — колонка-индикатор «PO-runnable».

**Тесты:**
- `FlowControllerTest` / `FlowServiceTest` — сохранение PO-config, валидация (poRunnable без poTargetBranch → 400; неизвестный poPromotionFlowCanonical → 400).
- `RunLifecycleServiceTest` — PO не может запустить flow без `poRunnable` (403); PO с флагом получает форс на `poTargetBranch`.
- Новый `RunPromotionServiceTest` — promotion успешно создаёт run на promotion-flow с `forceFullGates=true` и `targetBranch=main`; promotion на flow без `poPromotionFlowCanonical` → 422; повторный promote → 409.

## Verification

1. **Сценарий «админ настраивает без promotion»**: FLOW_CONFIGURATOR открывает flow, ставит `poRunnable=true`, `poTargetBranch="po-staging"`, `poPromotionFlowCanonical=null`. Сохраняет. На завершённом PO-run-е кнопки "Хочу в продакшн" нет, виден текст «Продвижение не настроено».
2. **Сценарий «админ настраивает с promotion»**: FLOW_CONFIGURATOR создаёт второй flow `feature-prod`, в исходном указывает `poPromotionFlowCanonical="feature-prod"`. Кнопка появляется.
3. **Сценарий «PO запускает»**: вход как PO-only → каталог в `/product-pipeline` показывает только `poRunnable` flow. Запуск → run создан с `targetBranch=po-staging`, `skipGates=true`. Не-PO-гейты автоматически проскочены, гейты с `allowed_roles=[PRODUCT_OWNER]` ждут PO.
4. **Сценарий «PO продвигает в прод»**: после `COMPLETED` PO жмёт "Хочу в продакшн" → создаётся новый run на flow `feature-prod` с `skipGates=false`, `targetBranch=main`. На исходном run-е поле `promotedToRunId` указывает на новый. UI показывает "Продвигается в прод".
4. **Авторизация**: попытка запустить не-`poRunnable` flow от PO → 403. Попытка PO открыть `/run-launch` (запрещён в шелле) — уже работает.
5. **Тесты**: `./gradlew test` зелёные.
