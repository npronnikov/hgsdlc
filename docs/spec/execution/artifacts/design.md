---
version: "1.0"
last_updated: 2026-12-18
---

# Дизайн: Артефакты

## Обзор

Метаданные артефактов хранятся через `ArtifactVersionRepository` в единой таблице `artifact_versions`. Разрешение путей выполняет `ArtifactPathResolver`, который выбирает между стратегиями glob через БД и через ФС. Валидация артефактов (обязательные выходные данные, ожидаемые мутации) выполняется в `NodeExecutionSupportService.validateNodeOutputs()` после завершения выполнения агента.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `ArtifactPathResolver` | Разрешает `artifact_ref` в конкретный путь в файловой системе |
| `ExecutionArtifactVersionRepository` | Порт (интерфейс) для запросов метаданных артефактов; внедряется в resolver |
| `AiNodeExecutionService` | Выполняет AI-попытку с валидацией через `NodeExecutionSupportService` |
| `RuntimeStepTxService` | `recordArtifact()` — сохраняет метаданные артефакта после выполнения ноды |

---

## Схема БД — `artifact_versions`

| Поле | Тип | Описание |
|------|-----|---------|
| `id` | UUID | PK |
| `run_id` | UUID | FK → runs |
| `node_id` | VARCHAR | ID ноды в flow |
| `artifact_key` | VARCHAR | Ключ в контексте этой ноды |
| `path` | VARCHAR(2048) | Абсолютный путь к файлу в рабочем пространстве |
| `scope` | ENUM | `PROJECT` / `RUN` |
| `kind` | ENUM | `PRODUCED` / `MUTATION` / `HUMAN_INPUT` / `SYSTEM` |
| `checksum` | VARCHAR(128) | SHA-256 содержимого файла |
| `size_bytes` | BIGINT | Размер файла |
| `version_no` | INT | Увеличивается при каждом upsert |
| `created_at` | TIMESTAMP | Время создания записи |

**Ограничение уникальности**: `uq_artifact_versions_run_node_key` → `(run_id, node_id, artifact_key)`  
**Индекс**: `(run_id, artifact_key, created_at)` — быстрый поиск по run + key

**История upsert**: до миграции `022-artifact-upsert.sql` хранилось несколько версий с `supersedes_artifact_version_id`. После `024-artifact-upsert-node-key.sql` уникальный ключ был расширен до `(run_id, node_id, artifact_key)`, чтобы одно имя ключа могло встречаться в разных нодах.

---

## ArtifactPathResolver — Алгоритм разрешения

```java
resolveArtifactRefPath(runId, artifactRef, workspaceRoot):

1. Если artifactRef не содержит glob-символов (литеральный путь):
   → вернуть workspaceRoot + path

2. Если artifactRef содержит glob И указан node_id:
   → разрешение через БД (§ ниже)

3. Если artifactRef содержит glob, node_id не указан:
   → разрешение через ФС (§ ниже)
```

Вызывается из `resolveExecutionContext()` **до** запуска подпроцесса агента.

### Разрешение через БД

```java
// Порт — уровень application (не JPA напрямую, проверяется ArchitectureTest)
ExecutionArtifactVersionRepository.findByRunIdAndNodeIdAndKind(UUID, String, ArtifactKind.PRODUCED)

// Фильтрация результатов с PathMatcher
PathMatcher.matches(globPattern, recordedPath)
// 0 совпадений  → null (отсутствует)
// 1 совпадение  → этот путь
// >1 совпадений → AMBIGUOUS_GLOB_ERROR
```

**Почему порт, а не JPA-репозиторий напрямую**: `ArchitectureTest` принудительно проверяет гексагональные границы — `adapters.rest` не должен зависеть от `adapters.persistence`. `ArtifactPathResolver` находится в `application/` и должен обращаться к persistence только через объявленный интерфейс-порт.

### Разрешение через ФС

```java
Files.walk(workspaceRoot)
  .filter(p -> PathMatcher.matches(globPattern, p))
  // 0 → null, 1 → путь, >1 → AMBIGUOUS_GLOB_ERROR
```

**Риск**: рабочее пространство может содержать файлы от предыдущих циклов доработки. Для артефактов, которые могут пересоздаваться при повторных запусках, всегда указывайте `node_id` для использования разрешения через БД.

---

## Валидация — `NodeExecutionSupportService.validateNodeOutputs()`

После завершения процесса агента:

1. **`produced_artifacts`**: для каждой записи с `required: true` проверить существование файла на диске. Если отсутствует и `flow.fail_on_missing_declared_output = true` → завершить ноду с `NODE_VALIDATION_FAILED`.
2. **`expected_mutations`**: для каждой записи с `required: true` собрать candidate-set до и после выполнения. Literal path даёт один candidate. Glob + `node_id` резолвится через DB-produced artifacts. Glob без `node_id` резолвится через filesystem glob. Успех определяется по `changed_any` semantics на union before/after.
3. При успехе `ArtifactMaterializer` записывает версию каждого подтверждённого выходного файла через audit service. Событие аудита — `artifact_recorded`.

Snapshot `expected_mutations` хранится только в памяти текущей попытки и не сериализуется в run state. Для filesystem glob runtime дополнительно пишет audit payload с метриками candidate-set scan.

---

## Проектные решения

### Решение: Только метаданные в БД; содержимое на диске
**Выбор:** Хранить в БД только `path`, `checksum`, `size_bytes`; содержимое — никогда.  
**Обоснование:** Файлы артефактов могут быть большими (сгенерированный код, документы). Хранение содержимого в колонке БД раздуло бы базу, замедлило запросы и усложнило резервное копирование/восстановление. Файловая система — естественное хранилище файлового содержимого; БД обеспечивает быстрый поиск метаданных.  
**Альтернативы:** Хранить содержимое как BYTEA/BLOB — отклонено из-за роста базы и сложности.

### Решение: Разрешение через БД предпочтительно, когда известен node_id
**Выбор:** Когда `node_id` указан вместе с glob, запрашивать БД, а не файловую систему.  
**Обоснование:** После циклов доработки рабочее пространство может содержать файлы от нескольких проходов с именами, совпадающими с одним glob-паттерном. Записи в БД ограничены `(run_id, node_id)`, поэтому они однозначно указывают на артефакт из правильного прохода запуска.  
**Альтернативы:** Всегда использовать glob по ФС — отклонено, так как это приводит к `AMBIGUOUS_GLOB_ERROR` при доработке.

### Решение: Upsert-семантика (одна строка на ключ)
**Выбор:** `ON CONFLICT (run_id, node_id, artifact_key) DO UPDATE` — одна строка на ключ, `version_no` увеличивается.  
**Обоснование:** Доработанная нода повторно создаёт тот же логический артефакт. Хранение дублирующих строк потребовало бы от вызывающих всегда выбирать последнюю — подвержено ошибкам. Upsert сохраняет одну каноническую запись, а `version_no` обеспечивает журнал аудита.  
**Альтернативы:** Вставлять новую строку, помечать старую как замещённую — использовалось до миграции `022`; отказались из-за сложности запросов.
