# План реализации

## Краткое резюме
Нужен упрощенный и линейный workflow для автора артефакта: работать в `team`-черновике, быстро гонять benchmark против базы, дорабатывать черновик и затем промотировать его в `organization`-черновик с последующим publication request и PR.  
План состоит из 7 шагов: сначала фиксируем корректный benchmark по версии черновика, затем упрощаем UX вердикта, добавляем цикл итераций из редактора, после этого вводим явный promote-оператор и связываем его с текущим publication pipeline.  
Главный риск: сейчас benchmark чаще резолвит `published` по `skill_id/rule_id`, поэтому “тестирую именно текущий draft” может работать не так, как ожидает пользователь.

## Архитектурные решения
- **Решение 1**: основной сценарий запускать из `SkillEditor`/`RuleEditor`, а не через общий экран benchmark.
Почему: пользовательский сценарий начинается из черновика; меньше ручных полей, меньше ошибок выбора версии.
- **Решение 2**: в benchmark хранить и использовать version-pinned ссылку (`artifact_version_id` + canonical).
Почему: исключаем ситуацию “сравнили не тот draft/не ту публикацию”.
- **Решение 3**: `Promote to organization` делать отдельной серверной операцией (clone draft), а не “ручным переименованием id”.
Почему: валидация scope/id уже строгая, id поля в редакторе после создания блокируются; нужен безопасный атомарный путь.
- **Решение 4**: не ломать существующий publication pipeline, а только подать в него правильный org-draft.
Почему: approve/reject/retry + PR + poll merge уже реализованы и работают.

---

## Шаги реализации

### Шаг 1 — Зафиксировать benchmark на нужной версии draft (сложность: high)
**Цель**: гарантировать, что benchmark сравнивает именно выбранный черновик, а не “последний published по id”.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java` — сохранять `artifactVersionId/artifactBVersionId` при старте, резолвить через них.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/api/BenchmarkController.java` — расширить request/response для version-aware запуска.
- `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java` — тесты на приоритет draft version и на fallback.

**Детали реализации**:
```java
// Идея: резолвер возвращает не только canonical, но и versionId.
record ResolvedArtifact(UUID versionId, String canonicalName, String codingAgent) {}

ResolvedArtifact a = resolveArtifact(typeA, artifactRefA, requestedVersionA);
ResolvedArtifact b = resolveArtifact(typeB, artifactRefB, requestedVersionB);

benchmarkRun.setArtifactVersionId(a.versionId());
benchmarkRun.setArtifactBVersionId(b.versionId());
```

**Зависит от**: нет зависимостей

**Проверка**:
- `./gradlew test --tests ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest`
- Ручная проверка: при существовании и `published`, и `draft` для одного id run A использует выбранный draft version.

---

### Шаг 2 — Упростить вердикт benchmark (сложность: low)
**Цель**: убрать лишний барьер “заполни все manual score”, оставить быстрый цикл решения.

**Файлы**:
- `frontend/src/pages/BenchmarkRun.jsx` — сделать `decisionScores` опциональными (валидировать только при включенном advanced режиме).

**Детали реализации**:
```javascript
const submitVerdict = async (verdict) => {
  // manual scorecard optional for MVP
  await apiRequest(`/benchmark/runs/${runId}/verdict`, { ... });
};
```

**Зависит от**: нет зависимостей

**Проверка**:
- Ручная: можно отправить `SKILL_USEFUL` без заполнения всех score-полей.
- Проверить, что existing completed runs со score продолжают отображаться.

---

### Шаг 3 — Добавить быстрый запуск benchmark из редактора draft (сложность: medium)
**Цель**: сценарий “редактирую черновик → сразу бенчу” без перехода в общий конструктор кейсов.

**Файлы**:
- `frontend/src/pages/SkillEditor.jsx` — кнопка `Benchmark draft`.
- `frontend/src/pages/RuleEditor.jsx` — кнопка `Benchmark draft`.
- `frontend/src/pages/Benchmark.jsx` (опционально) — поддержка предзаполнения/редиректа по query.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/api/BenchmarkController.java` (опционально) — endpoint fast-start.

**Детали реализации**:
```javascript
// Editor side flow:
// 1) save draft
// 2) create benchmark case with artifact A = current canonical draft version
// 3) artifact B = latest org published (same base id) or control
// 4) start run and navigate /benchmark/:runId
```

**Зависит от**: шаг 1

**Проверка**:
- Из `SkillEditor` и `RuleEditor` benchmark запускается в 1-2 клика.
- В `BenchmarkRun` видно корректные artifact A/B и version ids.

---

### Шаг 4 — Реализовать “Save draft + rerun benchmark” цикл (сложность: medium)
**Цель**: повторяемая итерация без ручной пересборки кейса.

**Файлы**:
- `frontend/src/pages/BenchmarkRun.jsx` — кнопка `Rerun with current draft`.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java` — helper для повторного старта по case с обновленным A.

**Детали реализации**:
```java
// Повторный запуск: case сохраняется, A обновляется до текущего draft version
BenchmarkRunEntity rerun = benchmarkService.startRun(caseId, null, null, codingAgent, actor);
```

**Зависит от**: шаги 1, 3

**Проверка**:
- После правки черновика можно быстро запустить новый run.
- История runs в case сохраняется и читается последовательно.

---

### Шаг 5 — Добавить server-side promote: team draft -> organization draft (сложность: high)
**Цель**: формализовать промоушн, который сейчас нельзя надежно сделать через обычный edit-id flow.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/skill/application/SkillService.java` — `promoteToOrganizationDraft(...)`.
- `backend/src/main/java/ru/hgd/sdlc/rule/application/RuleService.java` — `promoteToOrganizationDraft(...)`.
- `backend/src/main/java/ru/hgd/sdlc/skill/api/SkillController.java` — POST endpoint promote.
- `backend/src/main/java/ru/hgd/sdlc/rule/api/RuleController.java` — POST endpoint promote.

**Детали реализации**:
```java
// Проверка source scope=team, target scope=organization, target id без team- prefix
// Копируем контент и метаданные в org draft, ставим forked_from=sourceCanonical
// publication_status = DRAFT
```

**Зависит от**: шаг 3

**Проверка**:
- Team draft промотируется в org draft без нарушения валидаций scope/id.
- `forked_from` заполнен, контент идентичен источнику.

---

### Шаг 6 — Включить promote + request publication в UI (сложность: medium)
**Цель**: пользовательский путь до PR целиком из UI.

**Файлы**:
- `frontend/src/pages/SkillEditor.jsx` — кнопка `Promote to organization`.
- `frontend/src/pages/RuleEditor.jsx` — кнопка `Promote to organization`.
- `frontend/src/pages/Requests.jsx` — показать ссылку на benchmark run/report в строке request (если есть).

**Детали реализации**:
```javascript
// Team draft:
// Promote -> opens/loads org draft
// Then Request publication (existing flow)
```

**Зависит от**: шаг 5

**Проверка**:
- После promote пользователь может сразу `Request publication`.
- В `Requests` появляется заявка `pending_approval`.

---

### Шаг 7 — Подтвердить end-to-end публикацию через PR (сложность: medium)
**Цель**: убедиться, что для org scope сохраняется текущий pipeline approve -> publish job -> PR -> merged -> published.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/publication/application/PublicationService.java` — использовать как есть, добавить только linkage поля (если нужно).
- `backend/src/main/java/ru/hgd/sdlc/publication/application/PublicationPrPollService.java` — проверить обновление статусов после merge.
- `frontend/src/pages/Requests.jsx` — мониторинг статусов и PR ссылки.

**Детали реализации**:
```java
// approve -> runPublish*Job -> create PR
// poller -> merged => PUBLISHED
```

**Зависит от**: шаг 6

**Проверка**:
- Approver может approve/reject/retry.
- Для organization scope формируется PR и после merge request становится `published`.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Benchmark всё ещё сравнивает published вместо draft | med | high | Version pinning в шаге 1 + тесты на mixed published/draft |
| Поломка существующего publication flow | low | high | Не менять pipeline-логику, только подать корректный org draft |
| Непрозрачный promote (какой target id?) | med | med | Явный wizard: suggested target id (без `team-`) + валидация на backend |
| Пользовательский UX перегружен | med | med | Вынести advanced scorecard в опциональный режим, быстрый verdict по умолчанию |

## Критические точки

- Шаг 1: без version pinning весь workflow “debug draft through benchmark” недостоверен.
- Шаг 5: promote должен быть атомарным и не ломать ограничения `scope`/`id`.
- Шаг 7: проверка org-scope публикации через PR обязательна, иначе цепочка не завершена.

## Итоговые критерии готовности

- [ ] Benchmark из редактора сравнивает текущий draft, а не случайную latest-версию.
- [ ] Вердикт можно отправить без обязательного полного scorecard.
- [ ] Доступен цикл: `Save draft -> Benchmark -> Edit -> Rerun`.
- [ ] Доступен promote: `team draft -> organization draft`.
- [ ] `Request publication` для org draft создаёт request и даёт PR после approve.
- [ ] В `Requests` видно pipeline/PR состояние и итоговый `published`.
