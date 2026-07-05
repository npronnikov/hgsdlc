# Run-console / gate UX: 3 изменения — дизайн

Дата: 2026-07-05
Статус: одобрен к реализации

## Цель

Три связанных изменения UX экрана run-console (`/run-console?runId=…`) и гейтов:
1. В `human_input`-гейте показывать в первую очередь то, что нода ждёт от пользователя — вкладки **Editable / Changes**.
2. **Code-вкладка read-only везде, кроме `human_takeover`**; по умолчанию показывает дерево файлов; поправить текст takeover.
3. Убрать дублирующую карточку **Node instruction** из встроенного гейта (она уже есть в информационной панели ноды); в standalone-интерфейсе `/gate-approval` (и `/gate-input`) — показывать.

## Часть A — human_input: вкладки Editable / Changes

В `human_input`-гейте центральная панель (`CodeChangesWorkbench`, рендерится из `GatePanel.jsx`) получает переключатель списков **[Editable | Changes]**:
- **Editable** (по умолчанию) — только файлы, которые нода ждёт от пользователя: декларированные editable-артефакты (`human_input_artifacts` по последней успешной попытке; уже присутствуют в payload гейта).
- **Changes** — весь текущий дифф workspace (текущее поведение единственного списка).

Только для `human_input`. В `human_approval` — как сейчас (один список Changes, без переключателя).

## Часть B — Code-вкладка: read-only кроме human_takeover + дефолт tree

- `RunCodeEditor` (Code-вкладка) редактируем (Save/Revert) **только** когда `run.status === 'human_takeover'`. Во всех остальных статусах — **read-only** (сейчас редактируемо, пока run активен).
- **Дефолт Code-вкладки — дерево файлов**, а не список changes.
- Текст takeover (`GateTakeoverPanel`) поправить: редактировать можно и в **коде**, не только в ветке.
- **Не затрагивается:** редактирование артефактов в `human_input`-гейте (submit-input) — это отдельный путь (Часть A). Read-only-правило Части B касается только Code-вкладки (`RunCodeEditor`).

## Часть C — Node instruction: убрать из ворот, показать в info-панели и standalone

На экране run-console node instruction сейчас **дублируется**: верхняя карточка «Node instruction» в `GatePanel` (Gate-вкладка) И нижняя вкладка «Node Instruction» в информационной панели ноды (`NodeDetailPanel`).

- Убрать карточку **«Node instruction»** из встроенного `GatePanel` (run-console Gate-вкладка).
- Оставить отображение в информационной панели ноды (`NodeDetailPanel` уже это умеет).
- **Авто-выбор активной ноды:** при смене `run.current_node_id` авто-выделять её (`selectedNodeId`), чтобы info-панель показывала instruction активной ноды. Ручной выбор другой ноды сохраняется (авто-выбор только следует за сменой активной ноды, не перетирает ручной выбор без смены активной).
- В **standalone `/gate-approval` и `/gate-input`** (`GateApproval.jsx` / `GateInput.jsx`, где информационной панели ноды нет) — node instruction **показывать** (добавить/убедиться, что видна).

## Разбивка и границы

Три части независимы (общий экран, разные компоненты), реализуются по отдельности:
- A → `GatePanel.jsx` + `CodeChangesWorkbench.jsx` (переключатель списков, только human_input).
- B → `RunCodeEditor.jsx` (editable-условие + дефолт tree) + `GateTakeoverPanel.jsx` (текст).
- C → `GatePanel.jsx` (убрать карточку) + `RunDetailView.jsx` (авто-выбор активной ноды) + `GateApproval.jsx`/`GateInput.jsx` (показ instruction).

## Тестирование

Компонент-тесты (Vitest, `*.test.jsx`):
- A: в human_input есть переключатель Editable/Changes; Editable по умолчанию и показывает только декларированные editable-артефакты; Changes показывает полный список. В human_approval переключателя нет.
- B: Code-вкладка read-only при не-`human_takeover` статусах; редактируема (Save/Revert) при `human_takeover`; дефолтный вид — дерево. Текст takeover содержит упоминание редактирования кода.
- C: `GatePanel` не рендерит карточку «Node instruction»; при смене `current_node_id` авто-выбирается активная нода; `GateApproval`/`GateInput` показывают node instruction.

## Осознанно вне скоупа (YAGNI)

- Изменение submit-input семантики human_input (Часть A — только про списки/вкладки, не про правила отправки).
- Backend-изменения: editable-набор уже в payload гейта; статусы run (`human_takeover`) и `current_node_id` уже доступны фронту.
- Объединение standalone-страниц гейта с общим воркбенчем (остаются как есть, только показ instruction).

## Открытые риски

- Определение «последней успешной попытки» для Editable-набора: опереться на уже присутствующие в payload `human_input_artifacts` (они формируются по актуальной попытке); проверить на этапе реализации, что это именно нужный набор.
- Авто-выбор активной ноды не должен ломать ручной выбор пользователя и не должен вызывать лишние ре-рендеры тяжёлых `LiveGraph`/`NodeDetailPanel` (они мемоизированы) — следовать существующим стабильным колбэкам.
