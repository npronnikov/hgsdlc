# project-repository-form Specification

## Purpose

Форма репозиториев проекта помогает пользователю различать alias, URL и ветку через понятные подсказки в пустых полях, сохраняя существующие правила редактирования и сохранения.

## Requirements

### Requirement: Empty repository fields on project creation

При открытии формы создания проекта система SHALL показывать одну строку репозитория с пустыми значениями alias, URL и ветки. При добавлении строки репозитория система SHALL показывать эти поля пустыми.

#### Scenario: Open a new project form
- **WHEN** пользователь открывает форму создания проекта
- **THEN** первая строка репозитория содержит пустые значения alias, URL и ветки
- **AND** `main` не является введённым значением alias или ветки

#### Scenario: Add another repository
- **WHEN** пользователь добавляет строку репозитория в открытой форме проекта
- **THEN** в новой строке alias, URL и ветка пусты
- **AND** значения уже существующих строк сохраняются

#### Scenario: Reopen creation after editing or cancelling
- **WHEN** пользователь открывает новую форму создания после закрытия формы редактирования или отмены предыдущего создания
- **THEN** первая строка репозитория снова содержит пустые alias, URL и ветку

### Requirement: Descriptive localized repository placeholders

Пустые поля alias и ветки SHALL показывать placeholder на выбранном языке интерфейса, содержащие название соответствующего поля и `main` как пример. Placeholder SHALL оставаться подсказкой и не записываться в значение поля или данные проекта.

#### Scenario: Russian interface
- **WHEN** пользователь видит пустые alias и ветку в русскоязычном интерфейсе
- **THEN** placeholder alias обозначает псевдоним репозитория и приводит пример `main`
- **AND** placeholder ветки обозначает ветку и приводит пример `main`

#### Scenario: English interface
- **WHEN** пользователь видит пустые alias и ветку в англоязычном интерфейсе
- **THEN** placeholder alias обозначает repository alias и приводит пример `main`
- **AND** placeholder ветки обозначает branch и приводит пример `main`

### Requirement: Preserve repository submission behavior

Система SHALL сохранять существующее заполнение пустого alias из URL при потере фокуса поля URL, проверку обязательности alias и использование `main` при сохранении пустой ветки. Значения alias и ветки, введённые пользователем, SHALL сохранять приоритет над автоматическими значениями.

#### Scenario: Derive an empty alias from the repository URL
- **WHEN** пользователь вводит `git@example.com:org/backend.git` при пустом alias и покидает поле URL
- **THEN** alias заполняется значением `backend`

#### Scenario: Keep an explicitly entered alias
- **WHEN** пользователь вводит alias `service` и затем меняет URL репозитория
- **THEN** alias остаётся `service`

#### Scenario: Submit an empty alias
- **WHEN** пользователь отправляет форму с пустым alias, который не был заполнен из URL
- **THEN** форма показывает существующую ошибку обязательности alias
- **AND** проект не сохраняется до исправления ошибки

#### Scenario: Submit an empty branch
- **WHEN** пользователь сохраняет корректную форму, оставив ветку пустой
- **THEN** репозиторий сохраняется с веткой `main`
- **AND** текст placeholder не сохраняется как имя ветки

#### Scenario: Submit a custom branch
- **WHEN** пользователь сохраняет корректную форму с веткой `develop`
- **THEN** репозиторий сохраняется с веткой `develop`

### Requirement: Preserve existing repository values during editing

При открытии формы редактирования проекта система SHALL заполнять alias, URL и ветку существующими значениями репозитория, сохраняя текущие правила подстановки отсутствующих значений.

#### Scenario: Edit a configured project
- **WHEN** пользователь открывает проект с репозиторием alias `service`, URL `git@example.com:org/service.git` и веткой `develop`
- **THEN** форма показывает эти значения в соответствующих полях
- **AND** новые правила пустой формы создания не очищают данные существующего репозитория
