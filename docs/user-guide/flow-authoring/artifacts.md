# Артефакты и ожидаемые изменения

Артефакты — именованные результаты шагов. Expected mutations — проверяемые изменения файлов проекта или Run.

## Produced artifacts

```yaml
produced_artifacts:
  - path: reports/test-report.md
    scope: run
    required: true
    modifiable: false
```

- `path` — путь относительно соответствующей области.
- `scope` — `run` или `project`.
- `required` — обязательность результата.
- `modifiable` — разрешено ли человеку изменить артефакт в gate.

Если на уровне Flow включен `fail_on_missing_declared_output: true`, отсутствие обязательного результата завершает шаг ошибкой.

## Expected mutations

```yaml
expected_mutations:
  - path: src/**
    scope: project
    required: true
    modifiable: true
```

Используйте expected mutations, когда важен сам факт изменения файлов. При `fail_on_missing_expected_mutation: true` runtime проверит обязательные записи после ноды.

`node_id` позволяет связать проверку с конкретным производителем:

```yaml
expected_mutations:
  - path: requirements.md
    scope: run
    required: true
    node_id: collect_requirements
```

## Что выбрать

- `produced_artifacts` — для отчета, решения, manifest или иного результата, который потребляет следующая нода.
- `expected_mutations` — для контроля изменений репозитория или уже существующего артефакта.
- `response_schema` — для небольшого структурированного ответа шага.

Один результат может одновременно быть артефактом и ожидаемым изменением, но не дублируйте декларации без необходимости.

## Практика

- Делайте пути стабильными и предсказуемыми.
- Для набора файлов создавайте manifest.
- Не объявляйте временные файлы обязательным публичным контрактом.
- В approval gate показывайте только артефакты, необходимые проверяющему.

[Назад: execution context](execution-context.md) · [Далее: skills](skills.md) · [К разделу](README.md)
