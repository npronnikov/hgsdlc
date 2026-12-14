# e2e-stand-configuration Specification

## Purpose

Обеспечить воспроизводимый запуск backend для E2E с одним профилем, тестовой базой и учётной записью, независимо от локальной конфигурации разработчика.

## Requirements

### Requirement: Standalone E2E startup

Backend SHALL запускаться с единственным активным профилем `e2e` без `local` и без параметров первоначального администратора `INITIAL_ADMIN_USERNAME` и `INITIAL_ADMIN_PASSWORD_FILE`.

#### Scenario: Fresh E2E startup without bootstrap credentials
- **WHEN** backend запускается с `SPRING_PROFILES_ACTIVE=e2e` на новой тестовой БД без начальных credentials
- **THEN** запуск завершается успешно и HTTP API становится доступен
- **AND** дополнительные профили не требуются

### Requirement: Isolated test database and schema

Раннер E2E SHALL создавать отдельную файловую H2 для каждого прогона. При штатном старте `standalone` Liquibase SHALL применять миграции Worker v2 к этой БД до проверки схемы Hibernate и начала работы воркера. Раннер SHALL подключать Liquibase и backend к одному файлу независимо от унаследованных настроек подключения.

#### Scenario: Unrelated database environment is present
- **WHEN** раннер наследует настройки подключения другого окружения
- **THEN** миграции и backend используют новую файловую H2 и тестовые credentials
- **AND** миграции создают команду `Default Team` с UUID `00000000-0000-0000-0000-000000000001`

#### Scenario: A new E2E stand starts
- **WHEN** раннер запускает следующий стенд с тем же индексом или отдельный стенд параллельно
- **THEN** каждый стенд получает новую БД и уникальный workspace с собственным UUID тома

#### Scenario: A schema migration fails
- **WHEN** Liquibase завершает миграцию ошибкой при штатном запуске backend
- **THEN** раннер завершает прогон до запуска Playwright и сохраняет сообщение об ошибке в `backend.log`

### Requirement: Test administrator authentication

На свежей БД профиль `e2e` SHALL создавать единственного seed-пользователя `admin` с паролем `admin`, глобальной ролью `ADMIN` и без командной роли. Успешный вход SHALL выдавать токен для авторизованных API-запросов. Пользователи отдельных сценариев могут создаваться самими тестами.

#### Scenario: Login and authenticated API access
- **WHEN** тест отправляет `POST /api/auth/login` с `admin/admin`
- **THEN** API отвечает HTTP 200 и возвращает токен
- **AND** запрос `GET /api/flows` с этим токеном получает HTTP 200
- **AND** учётная запись имеет глобальную роль `ADMIN` и не имеет командной роли

### Requirement: Stub agent behavior remains available

Профиль `e2e` SHALL сохранять существующие заглушки исполнения AI-нод, gate-ask и получения списка моделей без установленного реального CLI агента. Выбранным coding agent SHALL быть `claude`. Заглушки не обязаны исполнять текстовые инструкции по изменению файлов.

#### Scenario: Stub node execution without real CLI
- **WHEN** тест запускает AI-ноду со статической маршрутизацией без обязательных результатов на файловой системе
- **THEN** заглушка возвращает успешный результат без запуска внешнего агента
- **AND** последующий gate-ask может использовать сохранённую upstream-сессию и получить непустой ответ заглушки

### Requirement: Existing launch and local profile compatibility

CI и локальный E2E-скрипт SHALL поддерживать запуск с единственным профилем `e2e`. Изменение SHALL сохранять возможность переопределения порта и существующее поведение пользователей профиля `local`.

#### Scenario: Custom local E2E port
- **WHEN** локальный запуск задаёт `SERVER_PORT` и единственный профиль `e2e`
- **THEN** backend использует заданный порт и тестовую конфигурацию без подключения `local`

#### Scenario: Local development remains independent
- **WHEN** backend запускается только с профилем `local`
- **THEN** сохраняется прежний набор четырёх локальных пользователей
- **AND** заглушки профиля `e2e` не активируются

### Requirement: Explicit IPv4 loopback for local E2E HTTP

Локальный E2E-стенд SHALL использовать `127.0.0.1` для HTTP-подключений к frontend и backend по умолчанию. CI readiness, браузерная авторизация, E2E base URL и Vite API proxy SHALL согласованно использовать этот адрес. Vite dev/preview SHALL по умолчанию слушать IPv4 loopback. Явные переопределения адресов и портов SHALL сохраняться.

#### Scenario: Default local or CI startup
- **WHEN** локальный E2E-скрипт или CI запускает стенд без переопределений адресов
- **THEN** проверки готовности, вход, E2E-запросы и проксирование API используют `127.0.0.1`
- **AND** frontend принимает соединения на этом адресе

#### Scenario: Custom address or port
- **WHEN** запуск задаёт `E2E_BASE_URL`, `VITE_API_TARGET` или поддерживаемые параметры портов
- **THEN** соответствующий компонент использует явное значение
- **AND** локальный скрипт согласованно передаёт выбранные порты в backend, frontend и Playwright

#### Scenario: Local file repository fixture
- **WHEN** сценарий создаёт локальный git-репозиторий через `file://localhost`
- **THEN** соглашение файлового URL и сопоставление SCM provider сохраняются
