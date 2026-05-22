# Retry, rework и sessions

Повтор одной и той же операции может означать три разных механизма: автоматический retry ошибки, переход графа на доработку или ручный перезапуск failed-ноды.

## Retry policy

```yaml
retry_policy:
  attempts: 2
  on_errors:
    - ACP_TIMEOUT
    - ACP_REQUEST_FAILED
```

`attempts` — число **дополнительных** попыток после первой. Ограничивайте список `on_errors` временными ошибками. Ошибки контракта Flow, отсутствующие Skills и неправильные пути повтор обычно не исправляет.

## Rework

Human Approval и Human Input имеют handler `on_rework`, который возвращает Run к ноде исправления:

```yaml
on_rework:
  transition: implement
```

Rework — часть бизнес-графа, а не аварийный retry. Комментарий проверяющего и контекст gate доступны продолжению согласно runtime-контракту.

## Ограничение циклов

Для циклического handler AI/command задавайте предел:

```yaml
on_needs_fix:
  transition: implement
  max_loop_count: 3
```

При превышении возникает `MAX_LOOP_COUNT_EXCEEDED`. Human gate не использует `max_loop_count`; организационный предел следует выразить отдельной нодой или правилом процесса.

## Session policy

- `new_session` — целевая AI-нода начинает новую сессию.
- `resume_previous_session` — runtime пытается продолжить ее прежнюю сессию.

```yaml
on_rework:
  transition: implement
  session_policy: resume_previous_session
  keep_changes: true
```

Resume экономит контекст, но зависит от поддержки агента и сохранности workspace. При `AGENT_SESSION_RESUME_FAILED` используйте retry либо новый запуск согласно диагностике.

## Keep changes

`keep_changes: true` сохраняет текущие изменения при переходе. Используйте это для итеративной доработки. Для независимой повторной попытки выбирайте `false`, чтобы не наследовать потенциально поврежденное состояние.

Ручный Retry failed-ноды откатывает workspace к checkpoint перед попыткой. После автоматической очистки workspace node retry и продолжение Run недоступны — запустите Flow заново.

[Назад: MCP](mcp.md) · [Далее: валидация](validation-and-debug.md) · [К разделу](README.md)
