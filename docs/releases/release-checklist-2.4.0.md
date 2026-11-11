# Подготовка HG SDLC 2.4.0

Статус: release notes и связанные документы подготовлены.
Релиз, тег и дистрибутивы в рамках этой работы не опубликованы.

## Состав и точки обновления

- База сравнения — `v2.3.1`; изучено состояние `feature/benchmark`
  на `286aa81e` до оформления notes.
- [Release notes](release-notes-2.4.0.md) и
  [обновление/откат](upgrade-2.3.1-to-2.4.0.md) описывают бенчмарки,
  проектные и глобальные MCP, Flow Debug, исправления и миграции `123–132`.
- `backend/src/main/resources/application.yml`: `app.version=2.4.0`,
  `app.nightly=false`. В `release-notes/app-release-notes.md` добавлена
  новая секция; предыдущая история сохранена. `ApiSmokeTest` проверяет
  новую версию и наличие предыдущих notes.
- Обновлены README, навигация пользовательского руководства,
  инструкции бенчмарков и их миграции, MCP/Debug, developer onboarding,
  русские и английские страницы продуктового справочника.
  `docs/index.html` пересобран из исходников.
- Версии Gradle/frontend-пакетов и npm CLI не менялись: версия
  приложения задаётся `app.version`. Выпуск CLI этим изменением не заявлен.

## Выполненные проверки

Среда: macOS, Java 21.0.12. Проверки относятся к релизным ресурсам
и документации, а не заменяют проверку всего состава выпуска.

| Проверка | Результат |
| --- | --- |
| `cd backend && ./gradlew test --tests 'ru.hgd.sdlc.api.ApiSmokeTest' --offline --console=plain` | 4 теста успешны: API версии, notes и базовые endpoints |
| `npm test --prefix docs/product` | HTML собран, 10 тестов успешны: RU/EN навигация, ссылки, поиск и переключение языка |
| Статическая проверка релизных материалов | Локальные ссылки, сохранение прежних встроенных notes, версия/nightly, включение миграций `123–132` и `git diff --check` |

## До публикации

- [ ] На итоговом коммите выполнить полные backend/frontend tests,
  frontend typecheck/lint, сборку и обязательные CI checks.
- [ ] Проверить миграции на отдельной PostgreSQL и обновление/откат
  на копии рабочей установки. Opt-in тест `BenchmarkMigrationPostgresTest`
  использует `BENCHMARK_POSTGRES_JDBC_URL`, `BENCHMARK_POSTGRES_USER`
  и `BENCHMARK_POSTGRES_PASSWORD`; ему нужна отдельная тестовая БД.
- [ ] Выполнить E2E: бенчмарк и повторная оценка, MCP project override,
  остановка/продолжение Debug, external gates и обычная публикация.
- [ ] Собрать JAR/образы с актуальным SHA итогового коммита. Принудительно
  обновить build metadata через `./gradlew generateBuildInfo --rerun-tasks`
  перед `./gradlew bootJar`, затем проверить `/api/system/version`
  в собранном артефакте.
- [ ] Завершить ревью и выпуск по
  [процессу релизов](../maintainers/release-process.ru-RU.md), выбрать
  `release/release-2.4.0`, синхронизировать изменения с `master`,
  создать `v2.4.0` и опубликовать проверенные артефакты.
