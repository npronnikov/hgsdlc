# Design: improve-markdown-table-view

## Overview

Presentation-слой: базовые правила оформления Markdown-таблиц и текстовых
блоков переносятся в общий скоуп `.markdown-preview` (frontend/src/styles/styles.css),
а широкие таблицы получают dedicated scroll-контейнер через компонент-обёртку в
`MarkdownPreview.tsx`. Данные, API и логика рендеринга Markdown не меняются.

Живые Markdown-поверхности (проверено по коду):

```
shared/ui/MarkdownPreview.tsx (react-markdown + remark-gfm)
├── AssistantMessageList → .markdown-preview.assistant-message-markdown  (рамки/скролл уже есть)
├── runtime/code/ui/FilePreview → .markdown-preview                      (нет рамок, нет скролла)
└── catalog/editor/ui/{Skill,Subagent}ContentEditor → .editor-pane-body.markdown-preview
       (нет рамок, нет скролла; контейнер имеет только overflow-y: auto)

Отдельный ReactMarkdown без класса .markdown-preview:
└── app/shell/versionModal.tsx → .app-version-markdown  (вне скоупа изменения)
```

## Decisions

### Decision: Горизонтальный скролл таблиц через обёртку-скролл (вариант B)

**Выбор:** В `MarkdownPreview.tsx` добавить переопределение `components.table`:
таблица оборачивается в `<div className="markdown-table-scroll">` со стилями
`overflow-x: auto; max-width: 100%`. Сама таблица остаётся `display: table`
с `border-collapse: collapse`.

**Обоснование:** сохраняет табличный layout и `width: 100%`, даёт скролл без
распирания панели; правка остаётся в presentation-слое (ограничение
change-request выполнено). Это же решение автоматически покрывает все
поверхности, использующие `MarkdownPreview`.

**Альтернативы:**
- A. `display: block; overflow-x: auto` на самой `table` (текущий приём чата
  ассистента) — теряет табличный layout, `width: 100%` перестаёт работать,
  широкая таблица «сжимается» до содержимого;
- C. Только перенос текста в ячейках — калечит колонки широких таблиц,
  читаемость хуже.

### Decision: Базовые правила — в скоупе `.markdown-preview`

**Выбор:** В `styles.css` добавить в блок `.markdown-preview`:

```css
.markdown-preview table { border-collapse: collapse; width: max-content; max-width: 100%; }
.markdown-preview th,
.markdown-preview td { border: 1px solid var(--border); padding: 4px 8px; text-align: left; }
.markdown-preview { overflow-wrap: anywhere; }
.markdown-table-scroll { overflow-x: auto; max-width: 100%; }
```

(точные значения — на усмотрение реализации, стиль — как у существующих
правил `.assistant-message-markdown th/td` и `var(--border)`.)

**Обоснование:** `.markdown-preview` — общий класс всех затронутых поверхностей;
правила перестают зависеть от экрана, что и требует delta-spec
(Consistent Markdown appearance).

**Альтернатива:** копировать правила в каждый экран — воспроизводит текущую
разрозненность, отклонено.

### Decision: Свести дубли в `.assistant-message-markdown` без визуального сдвига

**Выбор:** Из скоупа `.assistant-message-markdown` (styles.css ~6685–6697)
убрать `display: block; overflow-x: auto` с `table` и дубли рамок `th/td` —
их заменяют базовые правила + обёртка `.markdown-table-scroll`. `padding`
ячеек оставить прежним (4px 8px), чтобы чат визуально не изменился.
`overflow-wrap: anywhere` уже задан в этом скоупе — базовое правило делает его
избыточным, но локальное правило не удаляем (минимизация регрессионной
поверхности).

**Обоснование:** чат ассистента — единственная живая поверхность с корректным
видом; он служит эталоном, его вид менять нельзя (Scenario в delta-spec).

**Альтернатива:** оставить дубли как есть — при расхождении значений правила
будут конфликтовать, отклонено.

### Decision: Текстовые блоки — перенос в тексте, скролл в коде

**Выбор:**
- обычный текст Markdown: `overflow-wrap: anywhere` (базовое правило выше);
- fenced code: существующий `pre.human-gate-markdown-code` уже имеет
  `overflow: auto` и рамку (нескоупованный селектор, styles.css ~8887);
  дополнительно убедиться, что у него есть `max-width: 100%`, а у flex/grid
  родителей Markdown-панелей — `min-width: 0`, чтобы широкий блок не вылезал
  наружу;
- просмотр JSON (`.code-block`, `white-space: pre-wrap`) не меняем — он
  переносит строки, это другое, уже зафиксированное поведение вне скоупа.

**Обоснование:** разрешает противоречие «по образцу JSON»: для JSON образец —
рамка + собственный скролл-контейнер; для таблиц и кода горизонтальный скролл
читаемее переноса, для текста — наоборот.

**Альтернатива:** унифицировать всё под перенос (как JSON) — калечит таблицы и
код, отклонено.

## Architecture

Поток рендеринга после изменения:

```
MarkdownPreview(markdown, className)
└── div.markdown-preview <className>
    └── ReactMarkdown (remark-gfm)
        ├── code → pre.human-gate-markdown-code (overflow: auto)   [без изменений]
        └── table → div.markdown-table-scroll (overflow-x: auto)   [НОВОЕ]
                     └── table (border-collapse, th/td с рамками)  [базовые стили]
```

## Data Model

Не затрагивается. Изменения только в CSS и в разметке компонента
презентационного слоя.

## Implementation Notes

- `MarkdownPreview.tsx`: типизировать `table` через
  `ComponentPropsWithoutRef<'table'>`; обёртка не должна ломать вложенные
  таблицы (в GFM их нет — приемлемо).
- `FilePreview` и редакторы каталога получают новый вид без правок своих
  компонентов — они уже используют класс `.markdown-preview`; у
  `.editor-pane-body` достаточно существующего `overflow-y: auto`, горизонталь
  берёт на себя `.markdown-table-scroll`.
- Не трогать: `.human-gate-markdown-preview*` и `.human-input-payload
  .code-block` (мёртвый CSS — удаление вне скоупа), `.app-version-markdown`
  (release notes), sticky-`thead`, ограничение высоты Markdown-блоков.
- Тест `codeUi.test.tsx` мокает `MarkdownPreview` — на него правка не влияет;
  при необходимости добавить юнит-тест, что `MarkdownPreview` рендерит
  `.markdown-table-scroll` вокруг `<table>`.

## Risks

| Риск | Митигация |
|---|---|
| Правки в `styles.css` видны на всех экранах с Markdown | базовые правила — только под `.markdown-preview`; локальные override'ы чата не удалять одним махом |
| Визуальный сдвиг чата ассистента при переходе с `display: block` на обёртку | сохранить прежние padding/рамки; проверить, что узкая таблица не получила лишний скроллбар (`width: max-content` + `max-width: 100%`) |
| jsdom не проверяет computed-стили — тесты не поймают CSS-регрессию | завершающиеся проверки (`npm test`, `typecheck`, `lint`, `build`) + текстовая верификация вёрстки на 3 живых поверхностях |
| `width: max-content` на узких таблицах может отличаться от текущего вида чата | при расхождении — оставить авто-ширину (`width: auto`), требование spec это допускает |
