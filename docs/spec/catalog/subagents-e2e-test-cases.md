# Subagents E2E Test Cases

## Цель

Проверить полный пользовательский путь subagents: создание в каталоге, публикация, привязка к AI-node, запуск flow и фактическая материализация subagent-файлов в workspace одного вызова coding agent.

## Предусловия

1. Backend и frontend запущены на локальном стенде.
2. Есть пользователь с правами на каталог и публикацию.
3. Есть проект с Git-репозиторием и опубликованный flow или возможность создать новый flow.
4. Для runtime можно использовать stub/тестовый coding agent, чтобы проверять workspace без реального внешнего CLI.

## TC-SA-001: Создание draft subagent

**Цель:** убедиться, что subagent можно создать через UI и он сохраняется как draft.

**Шаги:**
1. Открыть `Subagents`.
2. Нажать `Create`.
3. Заполнить:
   - `subagent_id`: `reviewer`
   - `name`: `Reviewer`
   - `coding_agent`: `codex`
   - `team`: текущая команда
   - `platform`: `web`
   - `scope`: `project`
   - `tags`: `review`, `qa`
   - definition content: валидный TOML/текст subagent.
4. Нажать `Save draft`.
5. Вернуться в список `Subagents`.

**Ожидаемый результат:**
- В списке появился `reviewer@1.0`.
- Status/lifecycle соответствует draft-состоянию.
- При повторном открытии редактора все поля и definition content сохранены.

## TC-SA-002: Публикация subagent

**Цель:** проверить publish flow и доступность subagent для выбора во flow.

**Шаги:**
1. Открыть draft из `TC-SA-001`.
2. Нажать publish/request publication.
3. Одобрить публикацию через publication action/API.
4. Обновить список `Subagents`.

**Ожидаемый результат:**
- Subagent переходит в published/active состояние.
- В `/api/subagents/query` subagent возвращается как опубликованный.
- Definition content не потерян.

## TC-SA-003: Привязка published subagent к AI-node

**Цель:** проверить UI flow editor и сериализацию `subagent_refs`.

**Шаги:**
1. Открыть Flow Editor для flow с `coding_agent: codex`.
2. Выбрать AI-node.
3. В поле linked subagents выбрать `reviewer@1.0`.
4. Сохранить flow.
5. Открыть YAML/serialized view flow.

**Ожидаемый результат:**
- В AI-node сохранено:

```yaml
subagent_refs:
  - reviewer@1.0
```

- После перезагрузки страницы выбранный subagent остаётся выбранным.
- Flow validation проходит без ошибок.

## TC-SA-004: Runtime materializes Codex subagent

**Цель:** проверить, что выбранный subagent реально попадает в workspace одного вызова coding agent.

**Шаги:**
1. Запустить flow из `TC-SA-003`.
2. Дождаться выполнения AI-node или остановки на следующем gate.
3. Открыть Run Detail / Debugger.
4. Проверить audit events и workspace.

**Ожидаемый результат:**
- В prompt/debug payload есть `subagent_refs: ["reviewer@1.0"]`.
- Есть audit event `subagents_materialized`.
- В workspace создан файл `.codex/agents/reviewer.toml`.
- Содержимое файла совпадает с definition content опубликованного subagent.
- Runtime не создаёт subagent-файлы для AI-node без `subagent_refs`.

## TC-SA-005: Subagent не должен попадать в не-AI node

**Цель:** проверить защиту flow schema/validator.

**Шаги:**
1. В flow YAML добавить `subagent_refs` в command или human node.
2. Попробовать сохранить/опубликовать flow.

**Ожидаемый результат:**
- Flow validation возвращает ошибку `subagent_refs only allowed for AI nodes`.
- Flow не публикуется в некорректном состоянии.

## TC-SA-006: Provider mismatch

**Цель:** проверить, что subagent нельзя подключить к flow другого coding agent.

**Шаги:**
1. Создать/опубликовать subagent для `codex`.
2. Открыть flow с `coding_agent: claude`.
3. Попробовать выбрать или вручную прописать `subagent_refs: ["reviewer@1.0"]`.
4. Сохранить/запустить flow.

**Ожидаемый результат:**
- UI не предлагает codex-subagent для claude-flow.
- Если ref прописан вручную, backend validation/runtime возвращает provider mismatch.
- Запуск не материализует чужой subagent.

## TC-SA-007: Нельзя использовать draft/deprecated subagent

**Цель:** проверить lifecycle ограничения.

**Шаги:**
1. Создать draft subagent и не публиковать его.
2. Попробовать привязать его к AI-node через UI или вручную в YAML.
3. Повторить для deprecated subagent.

**Ожидаемый результат:**
- UI показывает только published/active subagents.
- Backend validation отклоняет draft/deprecated ref.
- Runtime не стартует с непубликованным subagent.

## TC-SA-008: Missing subagent ref

**Цель:** проверить понятную ошибку при битой ссылке.

**Шаги:**
1. В AI-node вручную прописать `subagent_refs: ["missing-subagent@1.0"]`.
2. Сохранить/запустить flow.

**Ожидаемый результат:**
- Validation/runtime возвращает ошибку `Subagent not found`.
- Ошибка отображается в UI без 500.
- Audit не содержит `subagents_materialized`.

## TC-SA-009: Несколько subagents в одной AI-node

**Цель:** проверить ключевую ценность функции: несколько специализаций в одном вызове coding agent.

**Шаги:**
1. Опубликовать два subagents для `codex`: `reviewer@1.0`, `tester@1.0`.
2. Привязать оба к одной AI-node.
3. Запустить flow.
4. Проверить workspace.

**Ожидаемый результат:**
- В node YAML сохранены оба ref в стабильном порядке.
- В workspace есть:
  - `.codex/agents/reviewer.toml`
  - `.codex/agents/tester.toml`
- Prompt/debug показывает оба ref.
- Запуск выполняется одной AI-node, без создания дополнительных workflow nodes.

## TC-SA-010: Изоляция между node executions

**Цель:** проверить, что subagents не протекают между разными AI-node.

**Шаги:**
1. Создать flow с двумя AI-node:
   - `ai-review` с `reviewer@1.0`
   - `ai-plain` без subagents
2. Запустить flow.
3. Проверить audit/runtime files для обеих node executions.

**Ожидаемый результат:**
- Для `ai-review` есть `subagents_materialized`.
- Для `ai-plain` нет `subagents_materialized`.
- Subagent refs в trace у `ai-plain` отсутствуют или пустые.

## TC-SA-011: Catalog repair/import subagents from repo

**Цель:** проверить импорт subagents из git-каталога.

**Шаги:**
1. Добавить в catalog repo subagent metadata и definition file.
2. Запустить catalog repair/import.
3. Открыть `Subagents`.

**Ожидаемый результат:**
- Repair result содержит увеличенный `scannedSubagents`.
- Subagent создан/обновлён в БД.
- Definition content прочитан из правильного файла:
  - для `codex`: `{id}.toml`
  - для остальных агентов: `{id}.md`

## TC-SA-012: Publication writes subagent files

**Цель:** проверить, что публикация пишет ожидаемую структуру в catalog repo.

**Шаги:**
1. Создать и опубликовать subagent.
2. Дождаться successful publication job.
3. Проверить diff/commit publication repo.

**Ожидаемый результат:**
- В repo создана директория subagent.
- Metadata содержит `definition_file`.
- Для `codex` definition сохранён как `{subagent_id}.toml`.
- Для не-codex definition сохранён как `{subagent_id}.md`.

## TC-SA-013: Run launch summary показывает expected subagents

**Цель:** проверить пользовательскую видимость перед запуском.

**Шаги:**
1. Открыть Run Launch для flow с linked subagents.
2. Проверить summary перед стартом.

**Ожидаемый результат:**
- Summary показывает ожидаемые subagents.
- Для flow без subagents блок не отображается или показывает пустое состояние без шума.

## TC-SA-014: Backward compatibility старых flows

**Цель:** убедиться, что flows без `subagent_refs` не меняют поведение.

**Шаги:**
1. Открыть существующий flow без subagents.
2. Сохранить его без изменений.
3. Запустить flow.
4. Проверить run snapshot/debug.

**Ожидаемый результат:**
- В YAML не появляется пустой `subagent_refs`.
- В `flow_snapshot` нет `subagent_refs: null`.
- Runtime не создаёт `.codex/agents` или аналогичный каталог без необходимости.
- Старые runtime сценарии проходят без изменений.

## TC-SA-015: Retry/rework не теряет subagents

**Цель:** проверить повторные попытки AI-node с subagents.

**Шаги:**
1. Запустить flow с AI-node и `subagent_refs`.
2. Добиться agent failure или validation failure.
3. Нажать retry или request rework discard.
4. Дождаться повторного запуска AI-node.

**Ожидаемый результат:**
- На повторной попытке subagent materialization выполняется заново.
- Workspace rollback не ломается временными agent-файлами.
- Work branch остаётся рабочей веткой run, а не hidden checkpoint.

## Автоматизация

Минимальный набор для smoke automation:
1. Backend integration: create subagent → approve publication → create flow with `subagent_refs` → run → assert `.codex/agents/{id}.toml`.
2. Backend negative: non-AI node with `subagent_refs` fails validation.
3. Backend negative: provider mismatch fails validation/runtime.
4. Frontend build-level smoke: Flow Editor loads subagent options and serializes `subagent_refs`.
5. Regression: старый flow без `subagent_refs` не получает `subagent_refs: null` в snapshot.

## Acceptance Criteria

Функционал считается end-to-end готовым, если:
1. Все позитивные сценарии `TC-SA-001` - `TC-SA-004`, `TC-SA-009`, `TC-SA-010` проходят.
2. Все негативные сценарии `TC-SA-005` - `TC-SA-008` дают управляемую ошибку без 500.
3. Publication/import сценарии `TC-SA-011` - `TC-SA-012` проходят.
4. Backward compatibility `TC-SA-014` подтверждена.
5. Retry/rework `TC-SA-015` проходит на локальном Git окружении проекта.
