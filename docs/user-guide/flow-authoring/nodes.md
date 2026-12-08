# Типы нод

HG SDLC поддерживает шесть типов нод: `ai`, `command`, `external_gate`, `human_input`, `human_approval` и `terminal`.

## AI

Передает инструкцию кодинг-агенту. Обязательны `execution_context` и `routing_type`.

```yaml
- id: implement
  title: Реализовать изменение
  type: ai
  routing_type: static
  execution_context:
    - type: artifact_ref
      path: requirements.md
      scope: run
      required: true
      node_id: collect_requirements
      transfer_mode: by_ref
  skill_refs:
    - java-backend@1.2.0
  subagent_refs:
    - security-reviewer@1.0.0
  mcp_refs:
    - issue-tracker
  on_success:
    transition: review
```

Дополнительно доступны `model`, `response_schema`, артефакты, проверки изменений и retry policy. Не указывайте `on_failure` у AI-ноды: системный failure route ведет в `failure_node_id`.

### Уточнение в ходе AI-попытки

В инспекторе AI-ноды включите **«Разрешить агенту задавать вопросы по задаче»**, при необходимости выберите роль и опубликуйте версию Flow. Эту настройку можно записать в YAML.

```yaml
- id: implement
  title: Реализовать изменение
  type: ai
  instruction: |-
    Реализуй изменение по пользовательскому запросу.

    ${run.feature_request}
  routing_type: static
  execution_context: []
  clarification:
    enabled: true
    assignee: PRODUCT_OWNER
  on_success:
    transition: review
```

Runtime добавляет в промпт протокол уточнения. Агент сам определяет вопросы из пользовательского запроса, контекста и обнаруженных рисков. При необходимости ответа он сохраняет форму и итог `needs_input`. При достаточных данных выполняет задачу и сохраняет итог `done`. Инструкция ноды описывает работу и ожидаемый результат. Для передачи исходного feature request используйте `${run.feature_request}`, как в примере выше.

В режиме `require_all_gates` нода может задавать вопросы до завершения работы. В `require_po_gates_only` доступно уточнение с явным назначением `PRODUCT_OWNER`. В `skip_all_gates` нода работает с обычным промптом. Пропустите `assignee`, чтобы назначить уточнение участникам с ролями `TEAM_MEMBER`, `DEV`, `QA` или `SA`. Явная роль ограничивает назначение этой ролью.

Откройте гейт во «Входящих», заполните форму и нажмите **«Ответить и продолжить»**. Runtime поставит продолжение в очередь и передаст ответ той же ACP-сессии. Агент может задать следующий вопрос в той же попытке. Обычный маршрут Flow применяется после завершения ноды. Формы и авторство доступны в истории попытки. [Контракт уточнения](../../spec/execution/gate_decision/spec.md#req-007-ai-нода-запрашивает-уточнение-в-текущей-попытке).

## Command

Запускает детерминированную команду в рабочем каталоге Run. Обязателен `on_success`.

```yaml
- id: tests
  title: Запустить тесты
  type: command
  instruction: ./gradlew test
  execution_context: []
  on_success:
    transition: approve
```

Executor-нода не должна содержать `on_failure`: необработанная ошибка идет в `failure_node_id`. Конкретный формат `command_engine` и `command_spec` зависит от настроенного runtime. Явно задавайте `success_exit_codes`, если успех отличается от кода `0`, и `idempotent: true` только для безопасно повторяемых команд.

## External Gate

Запускает Jenkins job или GitLab CI pipeline и ждёт её результата. Нода указывает `adapter.type` (`jenkins` или `gitlab`) и три обязательных перехода: `on_success`, `on_rework`, `on_timeout`. Подключение и секреты настраиваются в проекте. [Пошаговая инструкция](../team-setup/external-gates.md) содержит YAML-пример, выбор адаптера и режимы получения результата.

## Human Input

Останавливает Run и запрашивает данные у человека. Нужны `instruction`, непустой `execution_context`, `on_submit` и `on_rework`.

```yaml
- id: clarify
  title: Уточнить требования
  type: human_input
  instruction: Заполните requirements.md и отправьте форму
  execution_context:
    - type: artifact_ref
      path: requirements.md
      scope: run
      required: true
      modifiable: true
      node_id: prepare_questions
      transfer_mode: by_ref
  produced_artifacts:
    - path: requirements.md
      scope: run
      required: true
      modifiable: true
  on_submit:
    transition: implement
  on_rework:
    transition: prepare_questions
```

Для этого типа `artifact_ref` всегда имеет scope `run`, передается `by_ref` и содержит `node_id`. Обязательный produced artifact должен иметь `required: true`.

## Human Approval

Показывает изменения и артефакты для решения человека.

```yaml
- id: approve
  title: Проверить результат
  type: human_approval
  instruction: Проверьте diff и результаты тестов
  execution_context: []
  review_artifacts:
    - test-report.md
  allowed_actions:
    - approve
    - rework
  on_approve:
    transition: done
  on_rework:
    transition: implement
```

В интерфейсе gate также доступны diff, чат с агентом и takeover, если они разрешены конфигурацией Run.

Чтобы запросить решения нескольких ролей, добавьте `assignee` и `reviewers`. Порядок действий и ограничения описаны в [руководстве по множественному ревью](multiple-approval-review.md).

## Terminal

Завершает ветку графа. У terminal-ноды нет handlers.

```yaml
- id: done
  title: Готово
  type: terminal
  execution_context: []
```

[Назад: структура](flow-structure.md) · [Далее: routing](routing.md) · [К разделу](README.md)
