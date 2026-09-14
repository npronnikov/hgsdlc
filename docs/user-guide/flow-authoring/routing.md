# Static и dynamic routing

Routing определяет, кто выбирает следующий узел: сам граф или результат шага.

## Static routing

Static AI-нода всегда следует по `on_success`. Ее необработанная ошибка направляется в `failure_node_id` Flow.

```yaml
- id: implement
  title: Реализация
  type: ai
  routing_type: static
  execution_context: []
  on_success:
    transition: tests
```

Command-нода также использует явный `on_success`; необработанная ошибка идет в `failure_node_id`:

```yaml
- id: tests
  title: Тесты
  type: command
  instruction: npm test
  on_success:
    transition: review
```

## Dynamic routing

Dynamic AI-нода выбирает именованный handler и возвращает его в step summary. Каждый возможный route должен быть объявлен в YAML.

```yaml
- id: assess
  title: Оценить запрос
  type: ai
  routing_type: dynamic
  execution_context: []
  instruction: |
    Оцени запрос. Верни route `on_small_change` или `on_large_change`
    в структурированном итоге шага.
  on_small_change:
    transition: implement
  on_large_change:
    transition: design
```

Значение route должно в точности совпасть с именем handler, включая префикс `on_`. Route без соответствующего handler считается ошибкой. Не используйте динамическую маршрутизацию, если решение можно надежно выразить кодом возврата команды или явным human gate.

## Handler config

Handler всегда объект с `transition`:

```yaml
on_rework:
  transition: implement
  max_loop_count: 3
  session_policy: resume_previous_session
  keep_changes: true
```

- `max_loop_count` ограничивает циклическую ветку AI/command. Не применяется к human gate.
- `session_policy: new_session` запускает новый диалог агента.
- `session_policy: resume_previous_session` продолжает сессию целевой ноды.
- `keep_changes` управляет сохранением изменений рабочего дерева при переходе.

Для `on_rework` у AI/command обязательны `keep_changes` и `session_policy`. Остальные дополнительные поля допустимы только там, где transition действительно образует цикл; циклу обязательно нужен `max_loop_count`.

## Практические правила

- Именуйте handlers по смыслу результата: `on_approved`, `on_needs_design`, `on_security_risk`; возвращайте это имя целиком в route.
- Объявляйте только достижимые ветки.
- Для каждого цикла задавайте предел и выход.
- Отделяйте бизнес-решение в dynamic route от технической ошибки, которая должна вести в failure-ноду.

[Назад: типы нод](nodes.md) · [Далее: runtime variables](runtime-variables.md) · [К разделу](README.md)
