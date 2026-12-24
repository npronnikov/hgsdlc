# Подключение тестового каталога

Перед подключением каталога [выберите coding agent](../getting-started/coding-agents.md) и [настройте SCM provider](../team-setup/scm-providers.md).

Тестовые Flow, Skills и Subagents публикуются отдельно от приложения:

[gitverse.ru/kakvsbere/hgsdlc-catalog](https://gitverse.ru/kakvsbere/hgsdlc-catalog)

## Выберите ветку

Имя ветки совпадает с Runtime ID coding agent:

| Coding agent | Ветка каталога |
|---|---|
| Qwen | `qwen` |
| Claude | `claude` |
| GigaCode | `gigacode` |
| Codex | `codex` |
| OpenCode | `opencode` |

Например, для runtime `codex` используйте repository URL каталога и ref/branch `codex`.

## Подключите каталог

1. Войдите как `ADMIN` или `FLOW_CONFIGURATOR`.
2. Сначала выберите agent в `Settings → Runtime` и сохраните настройки.
3. Откройте `Settings → Catalog`.
4. Укажите URL `https://gitverse.ru/kakvsbere/hgsdlc-catalog`.
5. Укажите branch, совпадающий с Runtime ID.
6. Если репозиторий требует доступ, добавьте credentials через защищённые настройки каталога.
7. Сохраните настройки и запустите catalog repair/import.
8. Проверьте счётчики импортированных Flow, Skills и Subagents.
9. Откройте Catalog и убедитесь, что нужные версии имеют состояние `published` и совместимы с agent.

Обычная команда `pull_remote` добавляет отсутствующие версии, сохраняя текущие черновики, team-каталог и заявки на публикацию. В режиме `full_repair` каталог полностью заменяется содержимым Git, а незавершённые заявки удаляются из платформы. Созданные ими PR остаются в SCM. Если такой PR смержен позднее, выполните обычный импорт.

Импорт выполняет API, поэтому для него не требуется запущенный worker. Уже принятые Run и Benchmark используют сохранённые слепки своих ресурсов.

## Что должно находиться в ветке

```text
flows/<flow-id>/<version>/
  FLOW.yaml
  metadata.yaml
skills/<skill-id>/<version>/
  SKILL.md
  metadata.yaml
subagents/<subagent-id>/<version>/
  <provider-specific-definition>
  metadata.yaml
```

Ветки содержат семантически одинаковый smoke-сценарий, но agent-specific metadata, инструкции и формат Subagent могут различаться. Codex использует TOML-definition, остальные поддерживаемые агенты — provider-specific Markdown/config формат согласно содержимому ветки.

## Discovery Workflow для Qwen

Каталожные пакеты в `docs/aidlc/` включают четыре Flow версии `1.0`.

| Flow | Назначение |
|---|---|
| `product-design@1.0` | PRD и HTML-макеты в проекте с двумя согласованиями |
| `project-design-system@1.0` | Создание и согласование системы дизайна проекта |
| `product-design-pilot@1.0` | Пробный запуск в отдельной директории проекта |
| `html-design@1.0` | Автономный HTML для тестирования визуального гейта и Rework |

Импортируйте шесть Skills и два Subagents версии `1.0` вместе со всеми `references/`, затем четыре Flow с точными ссылками на зависимости. Используйте обычную публикацию каталога для Qwen. Примеры metadata указывают `scope: team`, `team_code: Demo`; при развёртывании настройте целевую команду. Проверьте контрольные суммы и статус published зависимостей. В общих профилях запуска укажите соответствующий Flow версии `1.0`.

[Настройка общих профилей PO и визуальное ревью](product-design-review.md).

## Что проверяет smoke Flow

- AI-анализ feature request;
- Human Input;
- AI-выполнение со Skill;
- command node;
- review через Subagent;
- dynamic routing в success или rework;
- Human Approval;
- terminal status;
- Artifact, project mutation, diff, logs и audit.

MCP-пример должен быть отдельным: базовый smoke Flow не должен зависеть от дополнительного внешнего сервиса.

## Почему нельзя смешивать ветки

HG SDLC проверяет совместимость `coding_agent` у Flow и связанных компонентов. Подключение, например, ветки `claude` при runtime `qwen` приведёт к отсутствию совместимого Flow или ошибке валидации зависимостей.

[Назад: SCM providers](../team-setup/scm-providers.md) · [Далее: проверка готовности](../getting-started/first-run.md)
