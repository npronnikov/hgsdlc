---
name: project-design-context
description: Определение дизайн-системы проекта
---
# Дизайн-контекст проекта

Работай в выбранном checkout. Сначала ищи `design-system/manifest.json` или путь из Project Rules. Если система существует, используй её версию, токены и правила. Если есть UI без пакета, изучи реальные значения из theme/config/CSS и компонентов. Для greenfield уточни существенные брендовые и продуктовые предпочтения.

В Flow создания дизайн-системы сохраняй общие правила, токены, компоненты и локальные ресурсы в её существующей директории проекта либо в `design-system/` в корне репозитория. В Flow проектирования фичи читай общую систему и подключай исходные CSS и ресурсы относительными ссылками. Считай общую систему доступной только для чтения. Создавай лишь специфичные для фичи файлы и стили. При отсутствии системы обычному Flow требуется её создание и утверждение через `project-design-system`. Пилот может использовать существующий UI или временные стили макетов без формирования отдельной системы.

При создании общей системы используй [пример manifest](references/design-system-manifest.example.json). В manifest укажи `id`, `name`, `version`, `source` (kind — repository или provisional, repository_alias, base_revision, относительные paths), `files` и `style_tokens`. Перечисли совместимые CSS custom properties, реально объявленные в пакете. Все ссылки относительны manifest. Предложенные значения обозначь как provisional. В отчёте о макетах укажи путь и версию использованной системы или источник временных визуальных решений.

## Источники методик

- [skills/brand-extract/SKILL.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/skills/brand-extract/SKILL.md)
- [docs/design-systems.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/docs/design-systems.md)
- [design-systems/skills/design-token/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/design-systems/skills/design-token/SKILL.md)
- [designer-toolkit/skills/design-token-audit/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/designer-toolkit/skills/design-token-audit/SKILL.md)

Лицензии и происхождение методик перечислены в [references/third-party-notices.md](references/third-party-notices.md).
