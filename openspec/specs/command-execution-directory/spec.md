# command-execution-directory Specification

## Purpose

Обеспечить предсказуемое расположение файлов command-ноды при первом выполнении и повторных попытках, чтобы подставляемые инструкции и обсуждения не меняли рабочий каталог процесса.

## Requirements

### Requirement: Command working directory is independent of substituted data

Для одной исходной команды и конфигурации workspace система SHALL выбирать одинаковый начальный рабочий каталог независимо от значений шаблонных переменных, feature request, сохранённых step summaries и обсуждений. Система SHALL передавать подставленные значения в выполняемую команду без удаления путей или изменения содержимого ради выбора каталога. Явный `cd` внутри команды SHALL сохранять обычное shell-поведение.

#### Scenario: Rework discussion contains a JSON escaped repository name
- **WHEN** исходная команда в single-repository flow использует относительный путь `role-review-fixture/calculator.js`, а подставленный JSON содержит `Repository: main\nFile: role-review-fixture/calculator.js`
- **THEN** начальным рабочим каталогом остаётся корень основного репозитория
- **AND** относительная запись изменяет файл внутри `main`, не создавая его копию в корне запуска

#### Scenario: Dynamic values contain workspace paths
- **WHEN** в строковые данные шаблона подставляются `main/file.txt`, `main\file.txt` или `.hgsdlc/report.txt`, отсутствующие в исходной команде
- **THEN** эти данные не переключают начальный рабочий каталог
- **AND** сами значения остаются доступными команде

### Requirement: Existing workspace selection rules remain supported

Для multirepository flow начальным рабочим каталогом command-ноды SHALL оставаться корень запуска. Для single-repository flow без исходных ссылок на workspace начальным каталогом SHALL быть корень основного репозитория. Если исходная команда явно содержит поддерживаемую ссылку `main/` или `.hgsdlc/`, начальным каталогом SHALL оставаться корень запуска; существующая поддержка обратных слешей SHALL сохраняться. При заданных `command_spec.args` выбор SHALL использовать исходную исполняемую команду из этих аргументов, а не неиспользуемый текст instruction.

#### Scenario: Single repository with ordinary relative paths
- **WHEN** исходная команда single-repository flow записывает `src/result.txt` без ссылок `main/` или `.hgsdlc/`
- **THEN** файл записывается относительно корня основного репозитория

#### Scenario: Explicit static workspace reference
- **WHEN** исходная команда single-repository flow содержит `cat .hgsdlc/nodes/work/attempt-1/report.txt` либо `cat main/src/result.txt`, включая поддерживаемую форму с обратными слешами
- **THEN** начальный рабочий каталог является корнем запуска

#### Scenario: Multiple repositories
- **WHEN** command-нода выполняется в multirepository flow
- **THEN** начальный рабочий каталог является корнем запуска при любых подставленных значениях

#### Scenario: Structured command takes precedence
- **WHEN** command_spec задаёт исполняемые args без ссылок на workspace, а неиспользуемый instruction содержит `main/`
- **THEN** для single-repository flow каталог выбирается по args и является корнем основного репозитория

### Requirement: Automatic Rework can execute its command target in the repository

Если initial verdict и все reviewer verdicts равны REWORK, система SHALL применить существующий on_rework и выполнить целевую command-ноду в каталоге, выбранном по её исходной команде. Содержимое сохранённых обсуждений SHALL NOT нарушать этот выбор. Система SHALL сохранять штатную проверку обязательных expected mutations; успешная повторная команда SHALL позволять flow вновь открыть approval gate с новым ID и сохранением истории старого гейта.

#### Scenario: Unanimous Rework with Keep returns to a new gate
- **WHEN** initial REWORK и все reviewer REWORK согласованы, Keep включён, а целевая команда подставляет сохранённые обсуждения с `Repository: main\nFile:` и исправляет обязательный файл
- **THEN** старый gate закрывается как REWORK_REQUESTED, целевая command-попытка изменяет файл в репозитории и проходит проверку expected mutations
- **AND** создаётся новый approval gate с отдельным ID без повторного применения решения старого cycle

#### Scenario: Command genuinely leaves required file unchanged
- **WHEN** целевая команда не изменяет обязательный expected_mutation в выбранном репозитории
- **THEN** штатная ошибка NODE_VALIDATION_FAILED сохраняется и не маскируется исправлением выбора каталога

### Requirement: Command start audit identifies the selected directory

Событие начала command-попытки SHALL сохранять фактически переданный процессу начальный рабочий каталог вместе с существующим контекстом выполнения. Добавление каталога SHALL NOT требовать сохранения полного текста команды или обсуждений в этом событии.

#### Scenario: Diagnose a command after Rework
- **WHEN** command-попытка начинается после перехода on_rework
- **THEN** её audit-событие содержит рабочий каталог, позволяющий отличить выполнение в репозитории от выполнения в корне запуска
