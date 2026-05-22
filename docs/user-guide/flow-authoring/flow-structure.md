# Структура Flow

Flow — версионируемый YAML-граф. Ноды выполняют работу, а handlers задают переходы между ними.

## Содержание

- [Минимальный пример](#минимальный-пример)
- [Поля верхнего уровня](#поля-верхнего-уровня)
- [Правила графа](#правила-графа)
- [Версионирование](#версионирование)

## Минимальный пример

```yaml
id: hello-flow
version: 1.0.0
canonical_name: hello-flow@1.0.0
title: Первый Flow
description: Выполняет задачу кодинг-агентом и завершает Run
status: draft
start_node_id: implement
failure_node_id: failed
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: true
multirepository: false

nodes:
  - id: implement
    title: Выполнить задачу
    type: ai
    routing_type: static
    execution_context: []
    instruction: |
      Выполни задачу в текущем репозитории.
      <#if (run.feature_request)?? && run.feature_request?has_content>
      Запрос пользователя:
      ${run.feature_request}
      </#if>
    on_success:
      transition: done

  - id: done
    title: Успешное завершение
    type: terminal
    execution_context: []

  - id: failed
    title: Завершение с ошибкой
    type: terminal
    execution_context: []
```

## Поля верхнего уровня

Обязательны `id`, `version`, `canonical_name`, `title`, `start_node_id`, `failure_node_id` и непустой список `nodes`.

- `id` — технический идентификатор Flow.
- `version` — версия конкретной редакции.
- `canonical_name` — имя конкретной версии; редактор нормализует его как `<id>@<version>`.
- `start_node_id` — первая выполняемая нода.
- `failure_node_id` — терминальная нода для необработанной ошибки.
- `status` — состояние редакции, например `draft`.
- `fail_on_missing_declared_output` — считать ошибкой отсутствие обязательного `produced_artifact`.
- `fail_on_missing_expected_mutation` — считать ошибкой отсутствие обязательного изменения.
- `multirepository` — разрешить запуск для нескольких репозиториев.
- `response_schema` — JSON Schema структурированного результата Flow.

Полная таблица: [Flow YAML reference](../reference/flow-yaml.md).

## Правила графа

1. Идентификаторы нод внутри Flow уникальны.
2. `start_node_id`, `failure_node_id` и каждый `transition` указывают на существующую ноду.
3. Failure-нода должна завершать выполнение и не создавать новый цикл.
4. Для AI-ноды со static routing объявляют только `on_success`; необработанная ошибка идет в `failure_node_id`.
5. Циклические переходы ограничивают через `max_loop_count`.
6. Human-ноды имеют явные ветки успешного решения и возврата на доработку.

## Версионирование

Опубликованную версию не редактируют на месте. Создайте новую версию, проверьте ее в Flow Debug, затем отправьте на публикацию. Запущенный Run использует закрепленную версию и не меняется при публикации следующей.

[Далее: типы нод](nodes.md) · [К разделу](README.md)
