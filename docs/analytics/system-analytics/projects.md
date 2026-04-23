# Функциональность: Projects — управление проектами

## Что это

Project — организационная единица системы. Группирует Run'ы и определяет целевой git-репозиторий, в котором агент будет работать. Каждый Run обязан принадлежать проекту.

## Пользовательские сценарии

### Создание проекта

- Пользователь (ADMIN или FLOW_CONFIGURATOR) открывает `Projects.jsx`
- Заполняет: name, repository URL, default branch
- Создаётся Project со статусом ACTIVE

### Просмотр проектов

- Список проектов с агрегированной статистикой Run
- Для каждого проекта: последние Run, статусы, ссылки на репозитории

### Запуск задачи в проекте

- При создании Run обязательно указывается `project_id`
- Workspace клонируется с `project.repository_url` и checkout на `target_branch`
- После завершения — изменения пушатся обратно в репозиторий проекта

## Структура Project

| Поле | Описание |
|---|---|
| id | UUID |
| name | Название проекта |
| repository_url | URL git-репозитория (SSH или HTTPS) |
| default_branch | Ветка по умолчанию (main, master, и др.) |
| status | ACTIVE / ARCHIVED |

## Бизнес-правила

- Run без project_id не может быть создан — поле `project_id` обязательно
- При клонировании workspace используются credentials из настроек каталога (`catalog.git.*`) — отдельных credentials по проекту нет
- `target_branch` в Run может отличаться от `project.default_branch` — указывается явно при запуске
- `Benchmark.startRun()` может принять `project_id_override` — запустить benchmark в другом проекте

## Связи с другими функциями

- **Runtime** — каждый Run ссылается на Project; workspace клонируется из репозитория проекта
- **Benchmark** — BenchmarkCase хранит `project_id`; при запуске BenchmarkRun используется этот же проект (или override)
- **Auth** — доступ к проектам не ограничен ролями (все авторизованные пользователи видят все проекты)
