# Spec Delta

## ADDED Requirements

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
