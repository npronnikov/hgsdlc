# Tasks

## 1. Конфигурация самостоятельного профиля

- [x] 1.1 Дополнить существующий `backend/src/main/resources/application-e2e.yml` явными настройками H2 в памяти, `sa`, пустого пароля, Liquibase и `ddl-auto: validate`; сохранить seed единственного `admin/admin` с глобальной ролью ADMIN без командной роли. Проверить загрузку этих значений тестом из 2.1; `application.yml`, `application-local.yml` и набор активных профилей в командах запуска не менять.

## 2. Проверка контракта запуска

- [x] 2.1 Добавить `E2eProfileIntegrationTest` рядом с тестами auth initialization: единственный профиль `e2e`, случайный HTTP-порт, без подмены проверяемых auth/datasource-настроек. Проверить реальные H2 connection metadata при посторонних `DB_*`, наличие Default Team, единственного seed-admin с нужными ролями, отсутствие bootstrap-инициализатора, HTTP 200 и токен при входе, HTTP 200 для `/api/flows`, выбор существующих stub-компонентов и `claude`. Завершённость: новый тест проходит и выявляет отсутствие профильных auth/datasource-переопределений при контрольной проверке.
- [x] 2.2 Запустить из `backend` целевые тесты `./gradlew test --tests '*E2eProfileIntegrationTest' --tests '*LocalSeedProfileIntegrationTest' --tests '*AuthInitializerConditionTest'` и зафиксировать результат. Проверить реальным запуском с `SPRING_PROFILES_ACTIVE=e2e` и нестандартным `SERVER_PORT` вход `admin/admin`; повторный процесс должен получить свежую БД. Остановить созданные процессы после проверки.

## 3. Документация и E2E-проверка

- [x] 3.1 Обновить `e2e/README.md`: описать один профиль, тестовые credentials, БД в памяти, независимость от `DB_*`, сохранение приоритета прямых `SPRING_DATASOURCE_*` overrides и существующие заглушки. Проверка: приведённая команда использует только `e2e` и согласуется с `.gitverse/workflows/ci.yml` и `e2e/scripts/run-local.sh`.
- [x] 3.2 На отдельном E2E-стенде выполнить `npx playwright test tests/ai-stub-agent.spec.ts tests/assistant/assistant-chat.spec.ts`, чтобы проверить AI и gate-ask с новым профилем; затем выполнить полный `npx playwright test` и записать фактический результат отдельно. Проверка: целевые сценарии используют заглушки без реального CLI; известные сбои отсутствующего smoke-flow и `gate-rework` отражены как ограничения вне области изменения, а не как успешный полный прогон. Не менять фикстуры или ожидания тестов в рамках этой задачи; завершить созданные процессы стенда.
