# Карта возможностей

Эта страница — быстрый указатель на функции системы и место их настройки.

| Область | Возможности | Где работать |
|---|---|---|
| Каталог | Flow, Skills, Subagents, версии, scope, публикация | Catalog |
| Проект | Один или несколько Git-репозиториев, правила, publication templates | Projects → Settings |
| Запуск | Flow, model, branch, publish mode, env, debug | Run Launch / Product Pipeline |
| Оркестрация | AI/command/human/terminal ноды, static/dynamic routing, cycles | Flow editor |
| Контекст | Артефакты run/project, by-ref/by-value, ожидаемые изменения | Flow YAML |
| Агент | Qwen, Claude, GigaCode, Codex, OpenCode; model и ACP command | Settings → Runtime |
| Расширения | Skills, Subagents, MCP servers, Project Rules | Catalog / Settings / Project |
| Human-in-loop | Input, approval, rework, diff, chat, takeover | Gate inbox / Run |
| Публикация кода | Branch, direct push, Pull Request | Run launch / Project |
| Автоматизация | External launch API, исходящие webhooks проекта, schedules | API; Projects → Settings → Webhooks; Schedules |
| Наблюдаемость | Run tree, node log, audit, artifacts, changes/diff | Run details |
| Аналитика | Команды, участники, Run, автономность проектов | Analytics |
| Оценка | Benchmark suites, cells, judge, override, export — 🧪 **экспериментальный функционал** | Benchmark (доступен только по прямой ссылке) |
| Эксплуатация | Health, process state, metrics, workspace cleanup | Settings / Server state |
| Доступ | ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TEAM_MEMBER | Users / Teams |

## Основные пользовательские маршруты

- Новый пользователь: [установка](../getting-started/README.md) → [тестовый каталог](../tutorials/test-catalog.md) → [первый Run](../tutorials/run-sample-flow.md).
- Автор процесса: [структура Flow](../flow-authoring/flow-structure.md) → [routing](../flow-authoring/routing.md) → [валидация](../flow-authoring/validation-and-debug.md) → [публикация](../flow-authoring/publishing.md).
- Администратор: [роли](../team-setup/roles-and-permissions.md) → [SCM](../team-setup/scm-providers.md) → [runtime](runtime-settings.md) → [backup](../operations/backup-and-restore.md).
- Оператор Run: [жизненный цикл](run-lifecycle.md) → [ошибки](errors.md).

[К справочнику](README.md)
