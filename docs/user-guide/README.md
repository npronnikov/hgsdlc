# Руководство пользователя HG SDLC

Это руководство построено вокруг законченных пользовательских задач. Начните с установки, выполните тестовый Flow, затем переходите к созданию собственных процессов и командной настройке.

## Маршрут нового пользователя

1. [Проверьте требования](getting-started/prerequisites.md).
2. [Запустите HG SDLC локально](getting-started/local-installation.md) или [в Docker Compose](getting-started/docker-installation.md).
3. [Настройте coding agent](getting-started/coding-agents.md).
4. [Подключите тестовый каталог](tutorials/test-catalog.md).
5. [Выполните первый Flow](tutorials/run-sample-flow.md).

## Открытие страниц в новых вкладках

Нажмите Ctrl+Click (Cmd+Click на macOS) или среднюю кнопку мыши на пункте навигации, кнопке перехода, карточке или строке таблицы, чтобы открыть целевую страницу в новой вкладке браузера. Обычный клик открывает страницу в текущей вкладке. У ссылок, включая название объекта в карточке или строке, доступны команды браузера «Открыть ссылку в новой вкладке» и «Копировать адрес ссылки».

Исходная страница сохраняет своё состояние. Новая вкладка загружает сохранённые данные по адресу; несохранённые правки из исходной вкладки в неё не переносятся. Кнопки сохранения, удаления, фактического запуска операций, открытия модальных окон и переключения внутренних панелей сохраняют обычное поведение.

## Разделы

- [Установка и первый запуск](getting-started/README.md)
- [Учебные сценарии](tutorials/README.md)
- [Создание Flow](flow-authoring/README.md)
- [Настройка команды](team-setup/README.md)
- [Справочник](reference/README.md)
- [Эксплуатация](operations/README.md)

## Интеграции и согласование

- [Jenkins и GitLab CI: внешние гейты](team-setup/external-gates.md) · [English](team-setup/external-gates.en.md)
- [Множественное ревью в Human Approval](flow-authoring/multiple-approval-review.md) · [English](flow-authoring/multiple-approval-review.en.md)
- [Discovery Workflow и визуальное ревью HTML](tutorials/product-design-review.md)

## Новое в 2.4

- [Release notes 2.4.0](../releases/release-notes-2.4.0.md)
- [Бенчмарки на завершённых Run](benchmarks/benchmark-runs.md)
- [Группы Flow и поля окружения](flow-authoring/README.md)
- [Явные параметры внешних гейтов](team-setup/external-gates.md)
- [Обновление с 2.3.2](../releases/upgrade-2.3.2-to-2.4.0.md)
- [Обновление с 2.3.1](../releases/upgrade-2.3.1-to-2.4.0.md)

## Как читать документацию

Названия экранов и полей приводятся в том виде, в котором они отображаются в UI. `Flow`, `Run`, `Skill`, `Subagent`, `Gate`, `Artifact` и `Workspace` обозначают сущности HG SDLC. Ссылки «Назад» и «Далее» внизу страниц образуют последовательный учебный маршрут.

[К корневому README](../../README.md)
