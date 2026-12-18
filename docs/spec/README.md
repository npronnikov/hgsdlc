---
version: "1.0"
last_updated: 2026-12-12
---

# Индекс спецификаций

Здесь собраны технические спецификации и описание реализации платформы Human Guided SDLC. Контракты возможностей, которые ведутся через OpenSpec, опубликованы в [OpenSpec Specs](../../openspec/specs/). Для изменений также смотрите [предложения и их архив](../../openspec/changes/).

---

## Формат спецификаций

Техническое описание возможности может включать два файла.

| Файл | Содержимое |
|------|-----------|
| `spec.md` | **Наблюдаемое поведение** — состояния, переходы, требования в формате WHEN/THEN, API-контракты, ограничения. Без имён классов и деталей реализации. |
| `design.md` | **Реализация** — имена классов, сигнатуры методов, схема БД, алгоритмы, обоснование проектных решений. |

Оба файла содержат YAML-заголовок:
```yaml
---
version: "1.0"
status: implemented   # draft | implemented | deprecated
last_updated: YYYY-MM-DD
---
```

---

## Карта возможностей

[Архитектура Control Plane и Execution Plane](architecture/control-plane-execution-plane.md) — состав backend и доменные границы.

### Домен выполнения (Execution)

| Возможность | spec.md | design.md | Описание |
|------------|---------|-----------|---------|
| [Run Lifecycle](execution/run_lifecycle/spec.md) | [spec](execution/run_lifecycle/spec.md) | [design](execution/run_lifecycle/design.md) | Worker Execution v2: слепок ресурсов Run, назначение владельца, очередь, состояния Run, маршрутизация workspace, Stop и восстановление. |
| [ACP Runtime](execution/acp_runtime.md) | [Поведение ACP](execution/acp_runtime.md) | [Роли backend](execution/run_lifecycle/design.md#роли-backend) | Пул процессов на воркер, сессии, завершение AI-нод и takeover. |
| [Gate Decision](execution/gate_decision/spec.md) | [spec](execution/gate_decision/spec.md) | [design](execution/gate_decision/design.md) | Гейты согласования и ввода данных: открытие, одобрение, доработка, отправка. Откат рабочего пространства при отклонении. |
| [Artifacts](execution/artifacts/spec.md) | [spec](execution/artifacts/spec.md) | [design](execution/artifacts/design.md) | Запись артефактов, их область видимости (project/run) и разрешение artifact_ref, включая glob-паттерны. |
| [Node Validation](execution/node_validation/spec.md) | [spec](execution/node_validation/spec.md) | [design](execution/node_validation/design.md) | Валидация `produced_artifacts` и `expected_mutations`, включая различие normal / rework keep / rework discard / retry. |
| [Node Checkpoint](execution/node_checkpoint/spec.md) | [spec](execution/node_checkpoint/spec.md) | [design](execution/node_checkpoint/design.md) | Скрытые git-коммиты перед каждой AI-нодой; diff для гейта; откат при отклонении доработки. |
| [Run Schedule](execution/run_schedule/spec.md) | [spec](execution/run_schedule/spec.md) | [design](execution/run_schedule/design.md) | Автоматический запуск по cron-расписанию со стратегиями перекрытия (SKIP / QUEUE_ONE / START_ANYWAY). |
| [Runtime Variables](execution/runtime_variables/spec.md) | [spec](execution/runtime_variables/spec.md) | [design](execution/runtime_variables/design.md) | Шаблонные переменные в инструкциях AI/command-нод: `run.*`, `step[nodeId].*`, `env.*`. |
| [External Gate](execution/external_gate/spec.md) | [spec](execution/external_gate/spec.md) | [design](execution/external_gate/design.md) | Jenkins/GitLab как внешние проверки: запуск, polling/callback, rework и привязка адаптера к Run. |
| [Параметры вызова Jenkins](execution/external_gate_request_parameters/spec.md) | [spec](execution/external_gate_request_parameters/spec.md) | [design](execution/external_gate_request_parameters/design.md) | Дополнительные body/header/query-параметры с текстом и плейсхолдерами существующих run/env. |
| [Workspace Initialization](execution/workspace_initialization/spec.md) | [spec](execution/workspace_initialization/spec.md) | [design](execution/workspace_initialization/design.md) | Подготовка рабочего пространства проекта; материализация правил и навыков перед каждой AI-нодой. |
| [Run Code Editor](execution/run_code_editor/spec.md) | [spec](execution/run_code_editor/spec.md) | [design](execution/run_code_editor/design.md) | Дерево, diff и редактирование текстовых файлов на воркере-владельце с проверкой версии файла. |

### Домен интеграции (Integration)

| Возможность | spec.md | design.md | Описание |
|------------|---------|-----------|---------|
| [Webhooks](webhooks/spec.md) | [spec](webhooks/spec.md) | [design](webhooks/design.md) | Исходящие HTTP-уведомления о событиях запусков по настройкам проекта. |
| [API Keys](api_keys/spec.md) | [spec](api_keys/spec.md) | [design](api_keys/design.md) | Долгосрочные машинные токены для внешнего доступа (CI/скрипты). Верификация bcrypt, привязка к проекту. |

---

## Граф зависимостей

```
Run Lifecycle
  ├── Gate Decision       ← запуск приостанавливается/возобновляется на гейтах
  │     └── Node Checkpoint  ← отклонение доработки запускает откат
  ├── Artifacts           ← выходные данные нод записываются и разрешаются
  ├── Node Validation     ← контракты нод проверяются после каждой попытки
  ├── Runtime Variables   ← инструкции шаблонизируются с резюме шагов
  │     └── Параметры Jenkins ← существующие run/env без расширения контекста
  ├── External Gate       ← внешняя проверка и устойчивый dispatch
  │     └── Параметры Jenkins ← расширение исходящего trigger-запроса
  ├── Workspace Init      ← рабочее пространство подготавливается перед первой нодой
  │     └── Run Code Editor  ← фиксирует base SHA при bootstrap; читает дерево/diff прогона
  └── Run Schedule        ← автоматически создаёт запуски по cron

Webhooks                  ← срабатывает на события Run Lifecycle
API Keys                  ← аутентифицирует внешних вызывателей, создающих запуски
```

---

## Не задокументировано

Следующие возможности существуют в кодовой базе, но спецификации для них ещё не написаны:

| Область | Примечания |
|---------|-----------|
| Каталог Flow / Rule / Skill | CRUD, версионирование, lifecycle_status, pipeline публикации |
| Pipeline публикации | Git push и создание PR для артефактов каталога |
| Auth / Sessions | Аутентификация через токен сессии, роли, seed-пользователь |
| Projects | CRUD проектов и настройки |
| External Run API | Поверхность `/api/external/v1/runs/launch` |
| Сборка промпта | Как итоговый промпт агента формируется из шаблона, правил, навыков и контекста |

---

## Как добавить новую спецификацию

1. Добавить ссылку на существующий контракт из `openspec/specs/`. Для возможности без такого контракта описать наблюдаемое поведение в `docs/spec/<domain>/<capability>/spec.md`.
2. Описать детали реализации в `docs/spec/<domain>/<capability>/design.md`.
3. Добавить строку в таблицу **Карты возможностей** в этом файле.
4. Обновить **Граф зависимостей**, если новая возможность зависит от существующих или влияет на них.
5. Удалить возможность из раздела **Не задокументировано**, если применимо.
