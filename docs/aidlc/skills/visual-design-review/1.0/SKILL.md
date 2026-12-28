---
name: visual-design-review
description: Проверка UX, доступности и consistency
---
# Визуальное ревью

Проверь полный записанный пакет до открытия гейта.

- Все новые и изменённые HTML/CSS/JSON/Markdown и локальные ресурсы сохранены в указанной Flow директории проекта и являются обычными файлами. Пути href/src/url()/@import относительны и разрешаются внутри того же репозитория, включая ссылки на исходные файлы общей `design-system/`. Ссылки manifest разрешаются относительно самого manifest. При ревью фичи проверь отсутствие изменений общей системы и её копий в папке фичи. Используй статический HTML/CSS без JavaScript, сетевых запросов, CDN, внешних форм, iframe, `base` и редиректов.
- Каждый значимый элемент имеет уникальный внутри HTML устойчивый `data-design-id` по `[A-Za-z0-9_.:-]{1,128}`. Учитывай пределы 128 файлов, 512 000 байт на текст, 1 000 000 на ресурс и 12 000 000 на пакет.
- В manifest общей системы `style_tokens` содержит нижнерегистровые CSS-свойства и существующие custom properties без дубликатов, до 128 записей. Используй семантические токены для цвета, типографики, отступов, границ и теней.
- Сверь макеты с PRD и системой, UI-сценарии, семантику, контраст, focus, ошибки, читаемость, переполнение и desktop/tablet/mobile. Браузерные проверки отражай только если действительно выполнялись.
- При Rework обнови проектные файлы по замечаниям, сохраняя устойчивые ID и согласованные решения. Конфликт с PRD или исчезновение цели требуют уточнения PO.

Запиши `quality-report.md` до запуска reviewer: файлы и FR → view → состояние, результаты структурной проверки всех ID и ссылок, результаты UX/доступности, фактические ограничения. Независимый reviewer возвращает severity, файл/элемент, observed, expected, evidence и proposed_fix. Исправь blocking issues, повтори проверки и обнови отчёт.

## Источники методик

- [prototyping-testing/skills/heuristic-evaluation/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/prototyping-testing/skills/heuristic-evaluation/SKILL.md)
- [visual-critique/skills/critique-visual-hierarchy/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/visual-critique/skills/critique-visual-hierarchy/SKILL.md)
- [visual-critique/skills/critique-brand-consistency/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/visual-critique/skills/critique-brand-consistency/SKILL.md)
- [design-systems/skills/accessibility-audit/SKILL.md](https://github.com/owl-listener/designer-skills/blob/42241ae6e1f74a536a731923b4ea3ec24a3a6a43/design-systems/skills/accessibility-audit/SKILL.md)
- [craft/accessibility-baseline.md](https://github.com/nexu-io/open-design/blob/7f5c0c0d96313388847a0a3aa66a87b7fb6b020d/craft/accessibility-baseline.md)
- [design/skills/design-critique/SKILL.md](https://github.com/anthropics/knowledge-work-plugins/blob/cda82fc853026cda5cfac488ea6d931cf5c89859/design/skills/design-critique/SKILL.md)

Лицензии и происхождение методик перечислены в [references/third-party-notices.md](references/third-party-notices.md).
