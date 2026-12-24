---
name: design-system-authoring
description: Создание и развитие дизайн-системы
---
# Создание и обновление дизайн-системы

Изучи проект по Skill `project-design-context`. Сохрани совместимые токены и компоненты, объясни необходимые несовместимые изменения. Создай или обнови следующие файлы в директории, заданной Flow:

- `DESIGN.md` — визуальные правила, семантические роли, типографика, сетка, адаптивность, компоненты и состояния.
- `tokens.css` — семантические CSS custom properties.
- `components.html` — витрина реальных компонентов, включая уместные normal, focus, disabled, error, loading и empty состояния.
- `manifest.json` — версия, происхождение, файлы и семантические токены. Используй [пример](references/design-system-manifest.example.json).
- Локальные ресурсы в `assets/` и короткий `quality-report.md` с результатами проверки.

Витрина использует токены системы, локальные ресурсы и устойчивые `data-design-id`. Соблюдай контракт `visual-design-review`, проверяй доступность и адаптивность. После Rework продолжай работу с файлами системы в репозитории и сохраняй согласованные решения. Связанные правила, CSS и витрина должны оставаться согласованными.

## Источники методик

- [docs/design-systems.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/docs/design-systems.md)
- [design-systems/skills/design-token/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/design-systems/skills/design-token/SKILL.md)
- [design-systems/skills/component-spec/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/design-systems/skills/component-spec/SKILL.md)
- [designer-toolkit/skills/design-token-audit/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/designer-toolkit/skills/design-token-audit/SKILL.md)
- [design/skills/design-system/SKILL.md](https://github.com/anthropics/knowledge-work-plugins/blob/cda82fc853026cda5cfac488ea6d931cf5c89859/design/skills/design-system/SKILL.md)

Лицензии и происхождение методик перечислены в [references/third-party-notices.md](references/third-party-notices.md).
