# Flow YAML reference

Краткий справочник актуального контракта. Пошаговые примеры находятся в разделе [Создание Flow](../flow-authoring/README.md).

## Flow

| Поле | Обязательное | Значение |
|---|:---:|---|
| `id` | ✓ | ID Flow |
| `version` | ✓ | Версия редакции |
| `canonical_name` | ✓ | Имя версии в форме `<id>@<version>` |
| `title` | ✓ | Отображаемое имя |
| `description` | — | Описание |
| `status` | — | Статус редакции |
| `start_node_id` | ✓ | Стартовая нода |
| `failure_node_id` | ✓ | Нода необработанной ошибки |
| `nodes` | ✓ | Непустой список нод |
| `fail_on_missing_declared_output` | — | Ошибка при отсутствии required output |
| `fail_on_missing_expected_mutation` | — | Ошибка при отсутствии required mutation |
| `multirepository` | — | Работа с несколькими репозиториями |
| `response_schema` | — | JSON Schema ответа Flow |
| `groups` | — | Список `{id, title}` для сворачиваемых групп графа |
| `env_fields` | — | Список `{key, title, hint?}` для полей окружения в формах запуска |

## Общие поля ноды

`id`, `title`, `type`; опционально `group_id`, `description`, `instruction`, `execution_context`, `response_schema`, `produced_artifacts`, `expected_mutations`. `group_id` должен ссылаться на объявленный `groups.id` и не меняет маршрут выполнения. Узлы группы должны образовывать непрерывную линейную цепочку основных переходов.

## Типы

| `type` | Обязательные специальные поля | Переходы |
|---|---|---|
| `ai` | `execution_context`, `routing_type` | static: `on_success`; dynamic: именованные `on_*` |
| `command` | `on_success` | `on_success`, именованные `on_*`; `on_failure` запрещен |
| `external_gate` | `adapter.type`, `on_success`, `on_rework`, `on_timeout` | Успех, доработка и таймаут |
| `human_input` | `instruction`, непустой `execution_context` | `on_submit`, `on_rework` |
| `human_approval` | `execution_context` | `on_approve`, `on_rework` |
| `terminal` | `execution_context` | отсутствуют |

## AI

Дополнительные поля: `model`, `routing_type` (`static`/`dynamic`), `skill_refs`, `subagent_refs`, `mcp_refs`, `retry_policy`, `clarification`. Для AI не задавайте явный `on_failure`: runtime использует `failure_node_id`.

`clarification` поддерживает обязательный boolean `enabled` и необязательный скаляр `assignee` с командной ролью из серверного каталога. [Пример включения](../flow-authoring/nodes.md#уточнение-в-ходе-ai-попытки).

## Command

Дополнительные поля: `command_engine`, `command_spec`, `success_exit_codes`, `retry_policy`, `idempotent`.

## External Gate

`adapter.type` принимает `jenkins` или `gitlab`. Конкретный адаптер выбирается из активных адаптеров проекта при запуске. Для `on_rework` обязательны `transition`, `max_loop_count >= 1`, `keep_changes` и `session_policy`; цель — AI/command-нода. [Инструкция по Jenkins и GitLab CI](../team-setup/external-gates.md).

## Human Input

Дополнительные поля: `input_artifact`, `output_artifact`, `allowed_roles`, `completion_policy`. Execution context допускает только `artifact_ref` со scope `run`, `by_ref`, `modifiable` и `node_id`.

## Human Approval

Дополнительные поля: `review_artifacts`, `allowed_actions`, scalar `assignee`, массив `reviewers`. Для `assignee` и `reviewers` допустимы только `PRODUCT_OWNER`, `TEAM_MEMBER`, `DEV`, `QA`, `SA`; регистр нормализуется. Отсутствие `assignee` означает `TEAM_MEMBER`. Указанный `reviewers` должен быть непустым, без повторов и роли assignee. Старое `allowed_roles` запрещено, включая `null` и `[]`.

## Context entry

```yaml
- type: artifact_ref
  path: report.md
  scope: run       # run | project
  required: true
  node_id: analyze
  transfer_mode: by_ref  # by_ref | by_value (AI only)
```

## Path requirement

```yaml
- path: reports/result.md
  scope: run
  required: true
  modifiable: false
```

Expected mutation дополнительно поддерживает `node_id`.

## Handler

```yaml
on_route_name:
  transition: target_node
  max_loop_count: 3
  session_policy: new_session # или resume_previous_session
  keep_changes: false
```

`max_loop_count`, `session_policy` и `keep_changes` используются при доработке. Для AI/command `on_rework` обязательны `session_policy` и `keep_changes`; циклический handler требует `max_loop_count`. Для `external_gate.on_rework` обязательны все три поля. Human handlers содержат только `transition`.

## Retry policy AI

```yaml
retry_policy:
  attempts: 2
  on_errors:
    - ACP_TIMEOUT
```

`attempts` — дополнительные попытки, минимум `1`.

## Источник истины

JSON Schemas для каталога и узлов находятся в [backend/modules/catalog/src/main/resources/schemas/](../../../backend/modules/catalog/src/main/resources/schemas/). Схемы итогов попыток `step-summary` находятся в [backend/worker/src/main/resources/schemas/](../../../backend/worker/src/main/resources/schemas/). При расхождении этого документа со схемой и backend validator руководствуйтесь текущей версией приложения.

[Назад: карта возможностей](capability-map.md) · [Далее: runtime settings](runtime-settings.md) · [К справочнику](README.md)
