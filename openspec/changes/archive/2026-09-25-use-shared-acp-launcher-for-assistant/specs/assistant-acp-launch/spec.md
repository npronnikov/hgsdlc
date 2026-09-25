# Assistant ACP Launch Specification Delta

## Purpose

Зафиксировать согласованное с основным runtime окружение запуска агента чата и сохранение существующего жизненного цикла сессий.

## Requirements

### ADDED Requirements

#### Requirement: Consistent agent launch environment

Чат SHALL запускать выбранную в настройках ACP-команду с теми же правилами выбора shell и подготовки окружения, что основной runtime. Рабочим каталогом SHALL оставаться отдельный временный workspace чата с материализованными skills.

##### Scenario: Windows PATH contains Microsoft Bash Launcher before Git Bash

- **WHEN** на Windows установлен Git Bash в поддерживаемом runtime расположении, а Microsoft Bash Launcher находится раньше в PATH
- **THEN** чат запускает ACP-команду через Git Bash
- **AND** дочерний процесс получает пути к Git Bash Unix tools по правилам основного runtime.

##### Scenario: Non-Windows agent launch

- **WHEN** чат создаёт сессию на поддерживаемой платформе вне Windows
- **THEN** используется настроенная ACP-команда и обычный для runtime Bash
- **AND** рабочим каталогом процесса и ACP-сессии является workspace чата.

##### Scenario: Codex authorization inheritance

- **WHEN** выбран Codex и в исходном Codex home доступен `auth.json`
- **THEN** процесс получает отдельный Codex home внутри workspace чата с копией этого файла
- **AND** исходный файл авторизации не изменяется
- **AND** пользовательский `config.toml` и остальные файлы исходного home автоматически не копируются.

#### Requirement: Bounded session initialization

Чат SHALL выполнять `initialize` один раз на новый процесс и затем `session/new`. Каждая операция SHALL сохранять существующий предел ожидания: минимум из `assistant_turn_timeout_seconds` и 240 секунд; это отдельные пределы операций, а не единый бюджет двух вызовов.

##### Scenario: Successful handshake

- **WHEN** агент отвечает на `initialize` и `session/new` в пределах соответствующих таймаутов
- **THEN** чат регистрирует сессию с полученным идентификатором и информацией о моделях
- **AND** следующему запросу той же беседы доступна уже созданная живая сессия.

##### Scenario: Silent agent

- **WHEN** запущенный процесс не отвечает на `initialize` до истечения установленного предела
- **THEN** создание сессии завершается ошибкой `ACP_ASSISTANT_FAILED`
- **AND** частично созданная сессия не становится доступной для повторного использования.

#### Requirement: Failed creation cleanup

При ошибке запуска, инициализации или создания ACP-сессии чат SHALL сохранять существующий публичный код ошибки `ACP_ASSISTANT_FAILED`, не регистрировать сессию и не увеличивать счётчик живых сессий. Очистка SHALL инициировать остановку созданного дерева процессов и закрытие соединения до попытки удаления временного workspace.

##### Scenario: Process launch or initialize fails

- **WHEN** процесс не удалось запустить либо его инициализация завершилась ошибкой
- **THEN** ресурсы, созданные во время запуска, очищаются механизмом запуска
- **AND** чат выполняет очистку своего временного workspace, не повторяя очистку процесса, владение которым ему не было передано.

##### Scenario: Session creation fails after successful initialize

- **WHEN** `initialize` завершился успешно, но `session/new` завершился ошибкой или таймаутом
- **THEN** чат инициирует остановку дерева полученного процесса, закрывает соединение и затем выполняет очистку workspace
- **AND** не увеличивает счётчик живых сессий.

#### Requirement: Preserve assistant session lifecycle

Замена механизма запуска SHALL сохранять ограничения количества сессий и процессов, повторное использование живых сессий, выбор модели, вытеснение простаивающих сессий и защиту активного хода от вытеснения.

##### Scenario: Capacity is occupied by active sessions

- **WHEN** лимит достигнут и нет простаивающей сессии, которую можно вытеснить
- **THEN** чат возвращает существующую ошибку `ACP_ASSISTANT_BUSY`
- **AND** новый процесс не запускается.

##### Scenario: Idle session eviction or shutdown

- **WHEN** сессия вытесняется либо store завершает работу
- **THEN** её дерево процессов останавливается до закрытия соединения и очистки workspace
- **AND** учёт живых сессий освобождается по существующим правилам.
