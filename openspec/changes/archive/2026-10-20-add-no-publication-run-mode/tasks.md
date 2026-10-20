# Tasks

## 1. Каталог режимов и backend-контракт

- [x] 1.1 В `PublishModeAvailabilityService` добавить включённый `LOCAL` последним только для `run_launch`, обновить подпись и legacy-комментарий `RunPublishMode.LOCAL`; обновить `PublishModeAvailabilityServiceTest` и `SettingsControllerTest` для проверки `branch, direct_push, pr, local`, подписи `No publication`, доступности local при недоступном PR и неизменных списков `schedule`, `debug`, пустого и неизвестного контекстов. Проверка: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.PublishModeAvailabilityServiceTest" --tests "ru.hgd.sdlc.adapters.rest.settings.SettingsControllerTest"`.
- [x] 1.2 В существующем `RunPublishServiceTest` дополнить проверки успешной локальной финализации одного и нескольких репозиториев: финальные коммиты выполняются, завершение вызывается, Git push и SCM PR/MR не вызываются. Переиспользовать текущие fixtures и runtime без нового пути выполнения; сохранить проверки commit errors, workspace skip/error и запрета force-publish. Проверка: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest" --tests "ru.hgd.sdlc.application.execution.PublishPipelineTxServiceTest"`.

## 2. Выбор и отображение в frontend

- [x] 2.1 Добавить RU/EN ключ `publishMode.noPublication` и применить его к `local` в общем `PublishModeOptionLabel`. Сохранить передачу исходного `local`, серверные подписи остальных режимов и текущий default; дополнить существующие frontend-проверки выбора/отправки данными с `local`, проверяя пользовательскую подпись RU/EN, передачу `publish_mode=local` и default `branch`. Проверка: `cd frontend && npm test -- src/shared/lib/usePublishModes.test.tsx src/domains/runtime/run-launch/hooks/useRunLaunchActions.test.tsx src/domains/runtime/run-launch/api/runLaunchApi.test.ts src/shared/i18n/locales.parity.test.ts`.
- [x] 2.2 В `PublishPipeline` отображать локализованное имя local в деталях, обновить существующие `runInfo.publishedLocally` и `runInfo.subtitleLocal` в RU/EN на успешное завершение без публикации и пояснение о локальном коммите без push/PR/MR. Проверка: открыть завершённый local Run в обеих локалях, включая ранее созданный Run, и убедиться в согласованных подписях, сохранённых стадиях и отсутствии legacy-текста; выполнить `cd frontend && npm run typecheck`.

## 3. Документация

- [x] 3.1 Обновить четыре файла `docs/product/product-{ru,en}/capabilities/publication/run-result-publication.md` и `docs/product/product-{ru,en}/journeys/publish-result.md`: добавить доступный новым запускам режим в выбор результата, описать финальный локальный коммит без push/PR/MR, сохранить ограничения force-publish и правила очистки. Проверка: прочитать RU/EN версии и убедиться, что указание «local только для старых запусков» удалено, а API-код `local`, хранение результата и ограничения описаны одинаково.

## 4. Совместная проверка

- [x] 4.1 Выполнить полный backend suite (`cd backend && ./gradlew test`), frontend typecheck и production build (`cd frontend && npm run typecheck`, `cd frontend && npm run build`); зафиксировать результаты команд и убедиться, что новые значения enum, миграции БД и отдельная стратегия исполнения не добавлены.
- [x] 4.2 На рабочем стенде запустить короткий Flow с «Без публикации», проверить сохранённый `local`, финальный commit SHA в workspace и итог `completed`/`succeeded`; проверить отсутствие push и нового PR/MR по журналам и данным тестового репозитория, повторить проверку подписи в RU/EN. Сохранить скриншоты формы и итоговой консоли для UI review. Если стенд недоступен, явно зафиксировать этот пробел, приложить доступную UI-проверку и результаты автоматических тестов, не заявляя о проверке внешнего SCM.
