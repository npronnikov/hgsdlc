# Human Guided SDLC

Human Guided SDLC (HG SDLC) управляет выполнением задач coding agent по версионируемым Flow. Платформа готовит изолированный Workspace, подключает правила, Skills, Subagents и MCP servers, останавливает процесс на Human Gates и сохраняет код, артефакты и аудит Run.

## Оглавление

- [С чего начать](#с-чего-начать)
- [Поддерживаемые coding agents](#поддерживаемые-coding-agents)
- [Доступ после установки](#доступ-после-установки)
- [Документация](#документация)
- [Разработчикам](#разработчикам)

## С чего начать

Выберите текущий способ запуска:

- [Локально из исходников](docs/user-guide/getting-started/local-installation.md) — API и воркер в одном процессе `standalone`, Vite на хосте, PostgreSQL локально или в Docker. Это основной путь для знакомства и разработки.
- [Через пользовательский CLI](docs/user-guide/getting-started/cli-installation.md) — установка опубликованной JAR-сборки без клонирования исходников.
- [Production Docker Compose](docs/user-guide/getting-started/docker-installation.md) — готовый deployment на одной Linux VM с PostgreSQL, backend и frontend.
- [Раздельный стенд](docs/user-guide/getting-started/docker-installation.md#раздельный-запуск-двух-api-и-двух-worker) с двумя API и двумя воркерами в Docker Compose или [Kubernetes](deploy/k8s/README.md).

> [!IMPORTANT]
> Текущий backend Docker image устанавливает только Qwen CLI. Claude, GigaCode, Codex и OpenCode поддерживаются runtime при локальной установке соответствующего CLI/ACP adapter, но готовых контейнерных образов для них в репозитории нет.

После установки и запуска:

1. [подключите coding agent](docs/user-guide/getting-started/coding-agents.md);
2. [добавьте SCM provider и тестовый репозиторий](docs/user-guide/team-setup/scm-providers.md);
3. [подключите ветку тестового каталога для выбранного agent](docs/user-guide/tutorials/test-catalog.md);
4. [выполните первый Flow](docs/user-guide/tutorials/run-sample-flow.md).

## Поддерживаемые coding agents

| Agent | Runtime ID | Локальный ACP runtime | Текущий Docker image |
|---|---|---|---|
| Qwen | `qwen` | Да | Да |
| Claude | `claude` | Да | Нет |
| GigaCode | `gigacode` | Да | Нет |
| Codex | `codex` | Да | Нет |
| OpenCode | `opencode` | Да | Нет |

Flow, Skills, Subagents и ветка тестового каталога должны соответствовать выбранному Runtime ID.

## Доступ после установки

- Локальный профиль `local`: development-пользователь `admin / admin`.
- Production: первый `ADMIN` создаётся однократно через [bootstrap-процедуру](docs/user-guide/getting-started/docker-installation.md#первый-запуск).

`admin / admin` предназначен только для локальной разработки и не создаётся в production.

## Документация

- [Продуктовый справочник (HTML)](docs/index.html) · [Сборка и GitVerse Pages](docs/product/product-ru/publishing.md)
- [Полное руководство пользователя](docs/user-guide/README.md)
- [Установка и первый запуск](docs/user-guide/getting-started/README.md)
- [Учебные сценарии](docs/user-guide/tutorials/README.md)
- [Бенчмарки: сравнение Flow на завершённых Run](docs/user-guide/benchmarks/benchmark-runs.md)
- [Создание Flow, Skill и Subagent](docs/user-guide/flow-authoring/README.md)
- [Пользователи, команды и области видимости](docs/user-guide/team-setup/README.md)
- [Справочник системы](docs/user-guide/reference/README.md)
- [Эксплуатация](docs/user-guide/operations/README.md)
- [Устранение проблем](docs/user-guide/getting-started/troubleshooting.md)

## Разработчикам

- [Developer onboarding](docs/onboarding/developer-onboarding.md)
- [Индекс технических спецификаций](docs/spec/README.md)
- [Release notes 2.4.0 — бенчмарки, группы Flow и внешние гейты](docs/releases/release-notes-2.4.0.md)
- [Обновление 2.3.2 → 2.4.0](docs/releases/upgrade-2.3.2-to-2.4.0.md)
- [Обновление 2.3.1 → 2.4.0](docs/releases/upgrade-2.3.1-to-2.4.0.md)
- [Release notes 2.3.2 — контрольные точки попыток, продолжение Debug, MCP проектов](docs/releases/release-notes-2.3.2.md)
- [Обновление 2.3.1 → 2.3.2](docs/releases/upgrade-2.3.1-to-2.3.2.md)
- [Release notes 2.3.1 — исправления ошибок](docs/releases/release-notes-2.3.1.md)
- [Обновление 2.3.0 → 2.3.1](docs/releases/upgrade-2.3.0-to-2.3.1.md)
- [Release notes 2.3.0](docs/releases/release-notes-2.3.0.md)
- [Обновление 2.2 → 2.3](docs/releases/upgrade-2.2.0-to-2.3.0.md)
- [Release notes 2.2](docs/releases/release-notes-2.2.0.md)
- [Release notes 2.1](docs/releases/release-notes-2.1.0.md)
- [Contributing](CONTRIBUTING.md)

Основные команды:

```bash
cd backend && ./gradlew test
cd frontend && npm test
cd frontend && npm run typecheck
```

Лицензия: [Apache License 2.0](LICENSE).
