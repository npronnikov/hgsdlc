# План трансформации Benchmark в Benchmark Lab

## Краткое резюме
Трансформация состоит из 10 шагов: сначала фиксируем модель данных и API (mode + version pin + rerun), затем добавляем новый workspace `Benchmark Lab` и переносим UX-паттерны из `Flow Debugger` (панели, быстрые итерации).  
Ключевой риск — потерять воспроизводимость сравнений, если не зафиксировать версии артефактов в момент запуска.  
Важно: flow для benchmark остаётся жёстко собранным в коде (`ai_node -> approval_node -> end_node`) и не редактируется.

## Архитектурные решения
- **Решение 1: Сохранить hardcoded benchmark flow без изменений**.  
  Файл [`backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java`](backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java) (метод `buildFlow`) остаётся источником истины по структуре flow; в Lab меняются только входные параметры (instruction, artifact refs/versions, coding agent), но не topology.
- **Решение 2: Version pin — через `artifact_version_id(_b)` в run + default pin в case**.  
  В `benchmark_runs` поля уже есть, но сейчас не заполняются; в `benchmark_cases` добавляем default pins для повторяемых запусков Lab.
- **Решение 3: Lab mode как явный режим case/run**.  
  Добавляем `mode` (`STANDARD` / `LAB`) для фильтрации, аналитики и контроля UX/ограничений.
- **Решение 4: Быстрый rerun отдельным endpoint**.  
  `POST /benchmark/runs/{runId}/rerun` уменьшает клиентскую сложность и обеспечивает повторение запуска с теми же pinned параметрами + override.
- **Решение 5: Панели как в FlowDebugger**.  
  Реализуем `Views/Hide` для `Files`, `Diff`, `Comments`, `Scorecard`, `Report`, чтобы работать с большими сравнениями фокусно.

---

## Шаги реализации

### Шаг 1 — Миграции БД для Lab mode и version pin в case (сложность: medium)
**Цель**: добавить в схему данные, необходимые для режима Lab и воспроизводимых запусков.

**Файлы**:
- `backend/src/main/resources/db/changelog/051-benchmark-lab-mode.sql` — новый changeset:
  - `benchmark_cases.mode` (`VARCHAR(16)`, default `STANDARD`, not null)
  - `benchmark_cases.artifact_version_id` (`UUID`)
  - `benchmark_cases.artifact_b_version_id` (`UUID`)
  - `benchmark_runs.mode` (`VARCHAR(16)`, default `STANDARD`, not null)
  - `benchmark_runs.source_run_id` (`UUID`, nullable) для provenance rerun
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — регистрация нового changeset.

**Детали реализации**:
```sql
ALTER TABLE benchmark_cases ADD COLUMN mode VARCHAR(16) NOT NULL DEFAULT 'STANDARD';
ALTER TABLE benchmark_cases ADD COLUMN artifact_version_id UUID;
ALTER TABLE benchmark_cases ADD COLUMN artifact_b_version_id UUID;
ALTER TABLE benchmark_runs  ADD COLUMN mode VARCHAR(16) NOT NULL DEFAULT 'STANDARD';
ALTER TABLE benchmark_runs  ADD COLUMN source_run_id UUID;
```

**Зависит от**: нет зависимостей.

**Проверка**:
- `./gradlew test --tests ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest`
- Запуск приложения поднимает Liquibase без ошибок.

---

### Шаг 2 — Домен и DTO: mode + version pin в case/run (сложность: medium)
**Цель**: синхронизировать JPA/DTO слой с новой схемой.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/benchmark/domain/BenchmarkCaseEntity.java` — добавить `mode`, `artifactVersionId`, `artifactBVersionId`.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/domain/BenchmarkRunEntity.java` — добавить `mode`, `sourceRunId`.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/domain/BenchmarkMode.java` — новый enum.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/api/BenchmarkController.java` — расширить `CreateCaseRequest`, `StartRunRequest`, `CaseResponse`, `RunResponse`.

**Детали реализации**:
```java
public enum BenchmarkMode { STANDARD, LAB }

public record StartRunRequest(
  UUID caseId,
  String instructionOverride,
  UUID projectIdOverride,
  String codingAgent,
  UUID artifactVersionIdOverride,
  UUID artifactVersionIdBOverride,
  String mode
) {}
```

**Зависит от**: шаг 1.

**Проверка**:
- `./gradlew compileJava`
- Smoke: `GET /api/benchmark/cases`, `GET /api/benchmark/runs/{id}` возвращают новые поля.

---

### Шаг 3 — Сервис запуска: эффективные версии и mode, без изменения flow topology (сложность: high)
**Цель**: гарантировать, что запуск benchmark использует pinned версии и пишет их в run.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java`
  - `startRun(...)` — добавить version overrides и mode.
  - вычисление effective version:
    - override > case default > latest by reference.
  - `resolveArtifactCanonicalName(...)` уже поддерживает `artifactVersionId`, использовать это.
  - при сохранении `BenchmarkRunEntity` заполнять `artifactVersionId`, `artifactBVersionId`, `mode`.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/infrastructure/BenchmarkRunRepository.java` — при необходимости методики выборки по mode/status.

**Детали реализации**:
```java
UUID effectiveA = firstNonNull(request.artifactVersionIdOverride(), benchCase.getArtifactVersionId());
UUID effectiveB = firstNonNull(request.artifactVersionIdBOverride(), benchCase.getArtifactBVersionId());
String canonicalA = resolveArtifactCanonicalName(typeA, artifactRefA, effectiveA);
String canonicalB = resolveArtifactCanonicalName(typeB, artifactRefB, effectiveB);
// buildFlow(...) НЕ меняем (инвариант)
```

**Зависит от**: шаг 2.

**Проверка**:
- Юнит-тесты на:
  - запуск с pinned version ids;
  - fallback на latest при отсутствии pin;
  - в run сохранены `artifact_version_id(_b)`.
- Ручная проверка: два запуска с одинаковыми version ids дают одинаковые canonical refs.

---

### Шаг 4 — Endpoint быстрого rerun из run (сложность: medium)
**Цель**: дать «перезапуск с правками» без возврата на список кейсов.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/benchmark/api/BenchmarkController.java` — `POST /benchmark/runs/{runId}/rerun`.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java` — `rerun(...)`, использующий `startRun(...)` с source run как базой.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/domain/BenchmarkRunEntity.java` — использовать `sourceRunId`.

**Детали реализации**:
```java
public BenchmarkRunEntity rerun(UUID sourceRunId, RerunRequest req, String actor) {
  BenchmarkRunEntity src = getBenchmarkRun(sourceRunId);
  // instruction/project/agent/version overrides
  BenchmarkRunEntity next = startRun(src.getCaseId(), req.instructionOverride(), req.projectIdOverride(),
      req.codingAgent(), req.artifactVersionIdOverride(), req.artifactVersionIdBOverride(), actor, req.mode());
  next.setSourceRunId(sourceRunId);
  return runRepository.save(next);
}
```

**Зависит от**: шаг 3.

**Проверка**:
- `./gradlew test --tests ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest`
- API smoke: rerun создаёт новый `benchmark_run.id`, но сохраняет происхождение `source_run_id`.

---

### Шаг 5 — Frontend data layer для выбора версий A/B (сложность: medium)
**Цель**: добавить в Benchmark UI корректный выбор версий (published/draft) для A/B.

**Файлы**:
- `frontend/src/pages/Benchmark.jsx` — загрузка версий по выбранному `skill_id/rule_id`, поля `version A/B` в modals.
- `frontend/src/api/request.js` — без изменений контракта, но добавить helpers в странице/утилите.
- (опционально) `frontend/src/utils/benchmarkArtifactVersions.js` — нормализация списков версий.

**Детали реализации**:
```js
// type === 'SKILL' ? /skills/{id}/versions : /rules/{id}/versions
const versionsA = await apiRequest(`/skills/${artifactId}/versions`);
// label: v{version} · {status}, value: resource/version/id payload
```

**Зависит от**: шаг 3 (чтобы backend принимал overrides).

**Проверка**:
- В `New Case` и `Start Run` можно выбрать A/B версию.
- `POST /benchmark/runs` уходит с `artifact_version_id_override(_b)` и создаёт run с pinned IDs.

---

### Шаг 6 — Расширение Benchmark Case: mode=LAB + default version pin (сложность: medium)
**Цель**: сделать case конфигурируемым для Lab-сценария.

**Файлы**:
- `frontend/src/pages/Benchmark.jsx` — форма кейса:
  - `mode` (`STANDARD`/`LAB`)
  - default `artifact_version_id` / `_b`
  - отображение mode и pinned версий в таблице.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/api/BenchmarkController.java` — сохранять новые поля при create/update (если update добавляется).
- `backend/src/main/java/ru/hgd/sdlc/benchmark/application/BenchmarkService.java` — валидации mode+version.

**Детали реализации**:
```js
// create case payload
{
  artifact_type, artifact_id, artifact_version_id,
  artifact_type_b, artifact_id_b, artifact_version_id_b,
  mode: 'LAB'
}
```

**Зависит от**: шаг 2, шаг 5.

**Проверка**:
- Новый кейс `mode=LAB` создаётся и читается обратно.
- При старте run без override используются дефолтные pin из case.

---

### Шаг 7 — Новая страница Benchmark Lab (сложность: high)
**Цель**: единое рабочее пространство «редактируй A/B -> сохрани draft -> запусти сравнение».

**Файлы**:
- `frontend/src/pages/BenchmarkLab.jsx` — новая страница.
- `frontend/src/App.jsx` — маршрут `benchmark/lab` (например, `benchmark/lab/:caseId`).
- `frontend/src/components/AppShell.jsx` — route meta + хлебные крошки для Lab.

**Детали реализации**:
```jsx
// Header actions
<Button onClick={saveDraftA}>Save A Draft</Button>
<Button onClick={saveDraftB}>Save B Draft</Button>
<Button type="primary" onClick={runComparison}>Run Comparison</Button>
<Button onClick={rerunWithOverrides}>Rerun</Button>
```

Ключевой сценарий:
- открыть case (mode=LAB);
- загрузить выбранные A/B версии;
- редактировать source + preview;
- сохранить draft через существующие `/skills/{id}/save` или `/rules/{id}/save`;
- запустить сравнение с pinned version IDs.

**Зависит от**: шаг 4, шаг 6.

**Проверка**:
- Из кейса можно открыть Lab, сохранить draft A/B и сразу стартовать benchmark run.
- Новый run появляется в списке и содержит version pins.

---

### Шаг 8 — Панели в стиле Debug View (Views/Hide) для Lab и BenchmarkRun (сложность: medium)
**Цель**: управляемая видимость блоков для фокусной работы на больших diff.

**Файлы**:
- `frontend/src/pages/BenchmarkLab.jsx` — `visiblePanels`, `Views` dropdown.
- `frontend/src/pages/BenchmarkRun.jsx` — аналогичные панели.
- `frontend/src/styles.css` — стили панелей/кнопок hide (переиспользование паттерна из `FlowDebugger`).

**Детали реализации**:
```js
const PANELS = ['files', 'diff', 'comments', 'scorecard', 'report'];
const [visiblePanels, setVisiblePanels] = useState(PANELS);
```

**Зависит от**: шаг 7.

**Проверка**:
- Пользователь может скрывать/показывать панели.
- Layout не ломается при скрытии любой комбинации панелей.

---

### Шаг 9 — Быстрый rerun с изменёнными instruction/project/coding_agent в UI (сложность: medium)
**Цель**: итерации как в debug (`Run Draft`) без возврата в список.

**Файлы**:
- `frontend/src/pages/BenchmarkRun.jsx` — кнопка `Rerun` + modal overrides.
- `frontend/src/pages/BenchmarkLab.jsx` — inline rerun form.
- `backend/src/main/java/ru/hgd/sdlc/benchmark/api/BenchmarkController.java` — использовать endpoint шага 4.

**Детали реализации**:
```js
await apiRequest(`/benchmark/runs/${runId}/rerun`, {
  method: 'POST',
  body: JSON.stringify({ instruction_override, project_id_override, coding_agent, artifact_version_id_override })
});
```

**Зависит от**: шаг 4, шаг 8.

**Проверка**:
- На странице run можно сделать rerun с override и перейти в новый run.
- В истории кейса видно цепочку source_run -> rerun.

---

### Шаг 10 — Тесты, регрессия и rollout (сложность: high)
**Цель**: закрепить стабильность и воспроизводимость.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java` — добавить кейсы:
  - startRun с pinned versions;
  - rerun наследует/override параметры;
  - mode сохраняется корректно.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java` — миграции benchmark-lab.
- `frontend/src/pages/Benchmark*.jsx` — smoke checklist (ручные сценарии).

**Детали реализации**:
```java
assertEquals(versionIdA, run.getArtifactVersionId());
assertEquals(BenchmarkMode.LAB, run.getMode());
assertEquals(sourceRunId, rerun.getSourceRunId());
```

**Зависит от**: шаги 1–9.

**Проверка**:
- `./gradlew compileJava`
- `./gradlew test --tests ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest`
- Ручной e2e:
  1) создать LAB case с version pins,
  2) сохранить draft артефакта в Lab,
  3) запустить compare,
  4) сделать rerun с override,
  5) убедиться, что flow topology benchmark не изменилась.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Несоответствие `artifact_id` и `artifact_version_id` | med | high | Явная валидация в `BenchmarkService`: version должен принадлежать выбранному artifact type/id |
| Потеря воспроизводимости run при fallback на latest | med | high | Всегда записывать effective version id в `benchmark_runs`, даже если выбрана latest |
| Ломка UX из-за сложного layout панелей | med | med | Внедрять панели поэтапно: сначала Lab, затем BenchmarkRun; покрыть ручным matrix тестом |
| Конкурентные правки draft skill/rule из Lab | low | med | Использовать `resource_version` и idempotency, показывать конфликт пользователю |
| Регрессия benchmark flow | low | high | Зафиксировать инвариант в тестах: `buildFlow` topology неизменна (`ai_node -> approval_node -> end_node`) |

## Критические точки
- Шаг 3: корректное вычисление effective version IDs и их запись в run — центральный инвариант всей трансформации.
- Шаг 4: rerun endpoint (источник для быстрых итераций) должен быть идемпотентным и совместимым с текущим lifecycle.
- Шаг 7: интеграция редакторов skill/rule в Lab без дублирования бизнес-логики сохранения.

## Итоговые критерии готовности

- [ ] В `Benchmark Case` можно выбрать `mode=LAB`.
- [ ] Для `A/B` можно выбрать конкретные версии (`published/draft`) при создании кейса и запуске.
- [ ] В `benchmark_runs` всегда сохраняются фактические `artifact_version_id` и `artifact_b_version_id`.
- [ ] В Benchmark Lab можно открыть A/B artifact, сохранить draft и сразу запустить сравнение.
- [ ] Есть быстрый rerun с override (`instruction/project/coding_agent`) без возврата на список.
- [ ] Реализованы переключаемые панели (`Files`, `Diff`, `Comments`, `Scorecard`, `Report`) по паттерну Debug View.
- [ ] Benchmark flow остаётся жёстко собранным в коде и не редактируется пользователем.
- [ ] `./gradlew test --tests ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest` проходит.
- [ ] Нет регрессий в текущем `BenchmarkRun` (сравнение файлов, line comments, verdict, report export).
