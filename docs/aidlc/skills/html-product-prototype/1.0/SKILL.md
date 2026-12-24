---
name: html-product-prototype
description: HTML-макеты в дизайн-системе проекта
---
# HTML-макеты в дизайн-системе проекта

Прочитай согласованный PRD и правила проекта. Определи нужные экраны и состояния. Примени общую дизайн-систему из `project-design-context`, используя её исходные правила и ресурсы. Используй реальные визуальные паттерны, семантические токены, локальные изображения и шрифты. Покажи основные сценарии, ошибки, пустые данные и ограничения прав, если они существенны.

Создай HTML-макеты прямо в папке фичи рядом с согласованным PRD: основной экран `index.html`, дополнительные экраны, специфичные для фичи стили и ресурсы по необходимости и `quality-report.md`. Общие CSS-токены, компоненты и ресурсы используй по относительным ссылкам на существующие файлы системы. Не копируй общую систему в папку фичи и не меняй её. Сохраняй ID требований и `data-design-id`, реалистичные локализованные тексты и рабочие переходы между страницами. Статические состояния моделируют динамическое поведение.

Перед ревью запиши все файлы и отчёт с картой FR → экран → состояние. Проверь пакет по Skill `visual-design-review`, исправь блокирующие ошибки и укажи фактически проверенные viewport. При Rework обновляй тот же пакет в репозитории по замечаниям. Сохраняй внесённые правки и согласованный PRD.

## Источники методик

- [skills/frontend-design/SKILL.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/skills/frontend-design/SKILL.md)
- [design-templates/web-prototype/SKILL.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/design-templates/web-prototype/SKILL.md)
- [craft/state-coverage.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/craft/state-coverage.md)
- [craft/form-validation.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/craft/form-validation.md)
- [interaction-design/skills/form-design/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/interaction-design/skills/form-design/SKILL.md)
- [interaction-design/skills/loading-states/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/interaction-design/skills/loading-states/SKILL.md)
- [ui-design/skills/responsive-design/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/ui-design/skills/responsive-design/SKILL.md)

Лицензии и происхождение методик перечислены в [references/third-party-notices.md](references/third-party-notices.md).
