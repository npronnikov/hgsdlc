# Tasks: add-changed-files-tree-list-toggle

## Phase 1: Модель — утилиты дерева и package

- [x] T001 — Создать чистую утилиту `buildChangedTree(changes, groupAlias)`: плоские пути `CodeChange` → узлы дерева (каталоги + листья), схлопывание одноузловых цепочек каталогов, обработка алиас-префикса и `repo_path` (`frontend/src/domains/runtime/code/model/changedFilesTree.ts`)
- [x] T002 — Создать утилиту `changedFilePackage(change, groupAlias)`: каталог-происхождение файла внутри репозитория для режима «список» (`frontend/src/domains/runtime/code/model/changedFilesTree.ts`)
- [x] T003 — Модульные тесты утилит: вложенные пути, мульти-репо (алиас-префикс), файл в корне репо (пустой package), схлопывание одноузловых цепочек, каждый файл ровно в одном листе (`frontend/src/domains/runtime/code/model/changedFilesTree.test.ts`)

## Phase 2: persistence и i18n

- [x] T004 — Создать модуль чтения/записи выбранного вида в localStorage (валидация значения, фолбэк `'list'`) по образцу `infoPanelHeight.ts` (`frontend/src/domains/runtime/lib/changedFilesView.ts`)
- [x] T005 — Добавить i18n-ключи названий режимов переключателя и подсказок (`code.viewTree`, `code.viewList`) синхронно в оба локаля (`frontend/src/shared/i18n/locales/ru.json`, `frontend/src/shared/i18n/locales/en.json`)

## Phase 3: Вид «список» с package

- [x] T006 — Доработать строку `ChangedFilesList`: слева basename файла (ellipsis, `title` = полный путь), справа package как второстепенная подпись (приглушённый стиль, усечение); сохранить корневой класс `.code-changed-files`, `button[title=path]`, selected/action/dirty-подсветку и артефакт-бейджи (`frontend/src/domains/runtime/code/ui/ChangedFilesList.tsx`)
- [x] T007 — Стили строки списка с package: flex с `min-width: 0`, `text-overflow: ellipsis`, усечение при ширине панели 180px без переноса и растяжения (`frontend/src/styles/styles.css`)

## Phase 4: Вид «дерево» и переключатель

- [x] T008 — Создать компонент `ChangedFilesTree`: antd `Tree` поверх `buildChangedTree`, всё развёрнуто по умолчанию, каталоги сворачиваемые и не выбираемые, листья — изменённые файлы с глифом статуса, +/- статистикой и бейджами dirty/action/артефакта; выбор листа → `onSelect(change.path)`; группировка по `repositoryGroups` с заголовком группы (`frontend/src/domains/runtime/code/ui/ChangedFilesTree.tsx`)
- [x] T009 — В `CodeChangesWorkbench` добавить состояние `changedView` (init из localStorage, persist при смене) и `Segmented`-переключатель «дерево/список» в шапке панели «Изменения» (рядом с чекбоксом «файлы с комментариями»); рендер `ChangedFilesTree` или `ChangedFilesList` по виду, при `panel === 'tree'` (полное дерево) переключатель не показывать (`frontend/src/domains/runtime/code/ui/CodeChangesWorkbench.tsx`)

## Phase 5: Компонентные тесты

- [x] T010 — Тесты режимов: переключатель меняет презентацию; в списке слева basename и справа package, `title` строки = полный путь; в дереве листья = изменённые файлы, выбор листа открывает тот же diff; маркировки dirty/action/артефакта одинаковы в обоих видах; фильтр «файлы с комментариями» сохраняется при переключении (`frontend/src/domains/runtime/code/ui/codeUi.test.tsx`)
- [x] T011 — Тест дефолта и запоминания: без сохранённого значения — вид «список» и прежние селекторы `.code-changed-files` / `button[title=path]` работают; после выбора «дерево» значение пишется в localStorage и читается при следующем монтировании (`frontend/src/domains/runtime/code/ui/codeUi.test.tsx`)

## Verification

- [x] T012 — Запустить тесты фронтенда: `cd frontend && npm test`
- [x] T013 — Проверить типы и линтер: `cd frontend && npm run typecheck` и `cd frontend && npm run lint`
- [x] T014 — Проверить сборку фронтенда: `cd frontend && npm run build`
