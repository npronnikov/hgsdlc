# Specs Index: add-changed-files-tree-list-toggle

Change name: add-changed-files-tree-list-toggle
Change path: openspec/changes/add-changed-files-tree-list-toggle

## Active Delta Specs

1. Capability: `changed-files-view-toggle`
   Path: `openspec/changes/add-changed-files-tree-list-toggle/specs/changed-files-view-toggle/spec.md`
   Purpose: Переключение вида «дерево/список» в панели изменённых файлов воркбенча кода: переключатель с дефолтом «список» и запоминанием выбора; иерархическое дерево только из изменённых файлов с группировкой по репозиториям и сворачиванием; плоский список с названием файла слева и package (каталогом-происхождением) справа; сохранение существующего поведения (выбор файла, selected/dirty/action-маркеры, артефакт-бейджи, фильтр комментариев) в обоих видах.

## Usage Contract

Для реализации, верификации и архивирования использовать только spec-файлы,
перечисленные в этом документе, как активный набор delta-specs текущего change.
