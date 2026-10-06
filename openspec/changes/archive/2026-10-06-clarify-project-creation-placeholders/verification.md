# Проверка реализации

Дата: 2026-10-06.

## Поведение формы

Проверено в Chromium на локальном Vite frontend. Ответы API подменены локальными фикстурами через Playwright; POST-запросы перехвачены, реальные проекты не создавались. Полная интеграция с backend и SCM в этой проверке не запускалась.

Сценарии выполнены в русской и английской локалях:

- Первая и добавленная строки содержат пустые alias, URL и ветку; placeholder показывают назначение alias и ветки и пример `main`.
- После отмены форма создания открывается с одной пустой строкой.
- Редактирование сохраняет `service`, `git@example.com:org/service.git`, `develop`; добавление строки не изменяет существующую строку.
- После закрытия редактирования новая форма создания снова пустая.
- После ввода `git@example.com:org/backend.git` и потери фокуса alias становится `backend`.
- Введённый alias `service` сохраняется после изменения URL.
- Пустой alias вызывает ошибку обязательности; запрос создания не отправляется.
- Пустая ветка отправляется как `main`, введённая `develop` отправляется как `develop`; текст placeholder не попадает в payload.
- Ошибок JavaScript на странице не обнаружено.

Перехваченные данные сохранения: [verification.json](../../../../frontend/artifacts/project-placeholders/verification.json).

## Внешний вид

Проверены viewport 1280×900 и 390×844. Подсказки alias и ветки читаются в обеих локалях. Русская формулировка сокращена до `Алиас (main)` после обнаружения обрезанного `Псевдоним (main)`; текущий текст занимает 81 px при доступных 100 px в поле.

- [Русский, обычное окно](../../../../frontend/artifacts/project-placeholders/ru-desktop.png).
- [Русский, узкое окно](../../../../frontend/artifacts/project-placeholders/ru-narrow.png).
- [English, обычное окно](../../../../frontend/artifacts/project-placeholders/en-desktop.png).
- [English, узкое окно](../../../../frontend/artifacts/project-placeholders/en-narrow.png).

## Команды

В каталоге `frontend`:

- `npm test -- src/domains/project/projects/ui/ProjectsPage.scmAvailability.test.tsx` — 3/3 теста прошли, код завершения 0.
- `npm run typecheck` — успешно, код завершения 0.
- `npm run build` — успешно, код завершения 0. Vite сообщает предупреждения о CSS-комментарии с `--status-*/--text-*` и размере bundle; затронутые исходники не меняют CSS или разбиение bundle.

Из корня проекта:

- `git diff --check` — успешно.
- `openspec validate clarify-project-creation-placeholders --strict` — change валиден.
