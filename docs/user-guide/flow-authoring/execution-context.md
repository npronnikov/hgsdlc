# Execution context

`execution_context` описывает данные, доступные ноде на старте. Контракт делает зависимости явными и позволяет runtime проверить их до исполнения.

## Artifact reference

```yaml
execution_context:
  - type: artifact_ref
    path: requirements.md
    scope: run
    required: true
    node_id: collect_requirements
    transfer_mode: by_ref
```

- `path` — путь артефакта.
- `scope` — `run` или `project`.
- `required` — должна ли нода упасть при отсутствии данных.
- `node_id` — нода-производитель, когда источник нужно зафиксировать.
- `transfer_mode` — `by_ref` либо `by_value`.

`by_value` поддерживается только AI-нодами. В остальных случаях используйте `by_ref`.

## Один элемент — один ресурс

`artifact_ref.path` — скаляр. Для нескольких файлов создайте несколько элементов или единый manifest/index artifact:

```yaml
execution_context:
  - type: artifact_ref
    path: reports/index.json
    scope: run
    required: true
    node_id: analyze
    transfer_mode: by_ref
```

## Scope

- `run` — данные принадлежат конкретному запуску и изолированы от других Run.
- `project` — долговременные данные проекта, доступные в последующих запусках согласно правам.

Human Input имеет более строгий контракт: только `artifact_ref`, scope `run`, `transfer_mode: by_ref`, обязательные `path`, `modifiable` и `node_id`.

## Рекомендации

- Помечайте `required: true` только то, без чего шаг действительно не может работать.
- Ссылайтесь на конкретную ноду-производителя при повторяющихся именах артефактов.
- Не дублируйте содержимое большого файла в prompt.
- Проверяйте, что dependency находится раньше потребителя на каждом достижимом маршруте.

[Назад: runtime variables](runtime-variables.md) · [Далее: артефакты](artifacts.md) · [К разделу](README.md)
