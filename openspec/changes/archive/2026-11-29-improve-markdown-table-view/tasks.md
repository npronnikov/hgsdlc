# Tasks: improve-markdown-table-view

## Phase 1: Обёртка-скролл для таблиц в MarkdownPreview

- [x] T001 — В `MarkdownPreview` добавить переопределение `components.table`, оборачивающее `<table>` в `<div className="markdown-table-scroll">` (`frontend/src/shared/ui/MarkdownPreview.tsx`)
- [x] T002 — Добавить юнит-тест, что рендер таблицы даёт обёртку `.markdown-table-scroll` вокруг `<table>` (`frontend/src/shared/ui/MarkdownPreview.test.tsx`)

## Phase 2: Базовые стили Markdown-таблиц и текста

- [x] T003 — В скоуп `.markdown-preview` добавить базовые правила таблиц: `border-collapse`, границы `th`/`td` (`1px solid var(--border)`), `padding: 4px 8px`, `text-align: left` (`frontend/src/styles/styles.css`)
- [x] T004 — Добавить стили `.markdown-table-scroll`: `overflow-x: auto; max-width: 100%` (`frontend/src/styles/styles.css`)
- [x] T005 — Добавить `overflow-wrap: anywhere` в базовый блок `.markdown-preview` для переноса длинных слов/URL (`frontend/src/styles/styles.css`)

## Phase 3: Унификация без регрессий в чате ассистента

- [x] T006 — Убрать из скоупа `.assistant-message-markdown` дубли: `display: block; overflow-x: auto` у `table` и рамки `th`/`td`, сохранив прежние отступы ячеек (`frontend/src/styles/styles.css`)
- [x] T007 — Убедиться, что у `pre.human-gate-markdown-code` есть `max-width: 100%`, а у flex/grid-родителей Markdown-панелей — `min-width: 0`, чтобы широкие блоки кода не распирали контейнер (`frontend/src/styles/styles.css`)

## Verification

- [x] T008 — Запустить тесты фронтенда: `cd frontend && npm test`
- [x] T009 — Проверить типы: `cd frontend && npm run typecheck`
- [x] T010 — Проверить линтер: `cd frontend && npm run lint`
- [x] T011 — Проверить сборку фронтенда: `cd frontend && npm run build`
