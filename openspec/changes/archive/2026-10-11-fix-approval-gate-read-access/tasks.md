# Tasks

## 1. Регрессионное покрытие

- [x] 1.1 Добавить service-тесты публичных `collectGateChanges` и `buildGateDiff` для активного DEV и approval snapshot с `type: human_approval`, `assignee: DEV`, отсутствующим `node_kind`; использовать существующий parser или эквивалентный snapshot и проверить отсутствие `node_kind`. До исправления targeted-тесты должны падать с исходным `Actor role is not allowed for this gate`.
- [x] 1.2 Добавить к той же service-проверке случаи явного `node_kind`, приоритета непустого `node_kind` и blank fallback, чтения другим участником, запрета неактивному аккаунту и обоих исходов human_input `allowed_roles`; подтвердить ожидаемые разрешения/отказы через публичные методы, сохранив тесты исходной регрессии падающими до исправления.

## 2. Исправление и HTTP-проверка

- [x] 2.1 Исправить распознавание эффективного типа в общей проверке чтения `GitReviewService`: нормализованный непустой `node_kind`, затем `type`. Сохранить активность пользователя, ветку human_input и существующие внешние проверки доступа; service-тесты 1.1–1.2 должны пройти после изменения.
- [x] 2.2 Расширить `GateReviewControllerTest` существующим Git fixture и snapshot через `type`: DEV-assignee получает успешные changes/diff, QA того же проекта читает их без assignee-прав, чужая команда и disabled account не получают данные. Проверить содержимое ответа и сохранить проходящими запреты write/ask/takeover для участника без соответствующих прав; `./gradlew test --tests '*GateReviewControllerTest'` должен пройти.

## 3. Проверка результата

- [x] 3.1 Из `backend` запустить `./gradlew test --tests '*GitReviewService*Test' --tests '*GateReviewControllerTest' --tests '*GateDecisionPolicyServiceTest' --tests '*GateReviewPolicyServiceTest' --tests '*FlowYamlParserRoleReviewTest'`; все проверки changes/diff, parser-представления, точных ролей и неизменного human_input должны пройти. Зафиксировать результаты без утверждения о проверке живого пользовательского run.
- [x] 3.2 Проверить итоговый diff и границы изменения: `git diff --check` и `openspec validate fix-approval-gate-read-access --strict` должны пройти; убедиться, что исправление не меняет parser, роли, API, БД или пользовательские snapshots, отметить выполненные tasks и описать полученный результат.

## Результаты проверки

- До исправления обе проверки DEV через настоящий parser падали с `Actor role is not allowed for this gate`. Расширенный набор service-проверок воспроизвёл отказ при fallback/нормализации типа; HTTP-проверки воспроизвели 403 для DEV/QA вместо 200 и отсутствие проверки активности при type-only approval для TEAM_MEMBER.
- После исправления все 22 service-проверки и все 25 проверок `GateReviewControllerTest` проходят. Предусмотренная командой задачи 3.1 выборка: 186 тестов, 185 прошли, 1 пропущен, ошибок и сбоев нет.
- Полный `cd backend && ./gradlew test` завершился успешно: 2451 тест, 2445 прошли, 6 пропущены, ошибок и сбоев нет (2026-10-09).
- Независимое ревью не выявило замечаний. `git diff --check`, проверка форматирования новых файлов и `openspec validate fix-approval-gate-read-access --strict` прошли.
- Production-изменение ограничено распознаванием типа в `GitReviewService`; parser, роли, API, БД и пользовательские snapshots не изменены. Живой пользовательский run не проверялся.
