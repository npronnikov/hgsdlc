# Проверка add-no-publication-run-mode

Дата: 2026-10-06.

## Реализованное поведение

- Каталог `run_launch` предлагает включённый `local` последним; первым остаётся `branch`. Списки расписаний, отладки, пустого и неизвестных контекстов сохранены.
- Форма отправляет `publish_mode=local`; интерфейс RU/EN показывает «Без публикации» / «No publication».
- Runtime использует существующий `LOCAL` без изменений исполняющей логики: финальный локальный коммит, отсутствие push и PR/MR, прежние статусы и ограничения.
- Консоль использует итог «Завершено без публикации» / «Completed without publication», поясняет локальный коммит и показывает его SHA. Документация RU/EN обновлена.

## Автоматические проверки

| Проверка | Результат |
| --- | --- |
| `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.PublishModeAvailabilityServiceTest" --tests "ru.hgd.sdlc.adapters.rest.settings.SettingsControllerTest"` | Прошла; 29 тестов. |
| `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest" --tests "ru.hgd.sdlc.application.execution.PublishPipelineTxServiceTest"` | Прошла; включает финальные коммиты одного/нескольких репозиториев и отсутствие вызовов push/PR в local. |
| `cd backend && ./gradlew test` | Последний полный прогон: 2183 теста, 1 failed, 6 skipped; ошибка в `RuntimeApiContractTest.auditArtifactAndLogPayloadContracts` (`pre_attempt_sha`). Затронутые тесты прошли. Подробнее ниже. |
| `cd frontend && npm test` | 1512 passed, 4 skipped; 169 файлов passed, 1 skipped. |
| `cd frontend && npm run typecheck` | Прошла. |
| `cd frontend && npm run build` | Прошла; сохраняется предупреждение Vite о размере chunks. |
| `cd e2e && npx playwright test --config playwright.ui.config.js local-publication.spec.ts` | 2 passed: выбор и отправка local, завершённый сохранённый Run, подписи RU/EN, SHA, отсутствие ссылки PR. |
| `git diff --check` | Прошла. |

До изменения полный backend suite и frontend suite прошли. Новые проверки каталога и локализованного выбора сначала воспроизвели отсутствие local и пользовательской подписи. После добавления режима прошли. Полный backend-прогон обнаружил одно устаревшее ожидание `Local` в `RuntimeSettingsAssemblerTest`; оно обновлено на согласованное `No publication`, остальные проверки этого прогона прошли.

После исправления ожидания выполнены ещё два полных backend-прогона. В первом упал `AcpProcessManagerTest.cleanupOrphanForceKillsRecordedProcessTree` на проверке завершения дочернего процесса; его отдельный повтор прошёл. В последнем полном прогоне упал `RuntimeApiContractTest.auditArtifactAndLogPayloadContracts`: отсутствовало поле `$.data[0].pre_attempt_sha`; отдельный повтор также прошёл (`BUILD SUCCESSFUL`, 22 s). Код этих runtime/ACP-путей в change не менялся. Эти результаты показывают нестабильность общей проверки; полного зелёного backend-прогона после изменения нет. Исправления этих сбоев в scope change не включены.

Команды отдельных повторов:

```sh
cd backend
./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManagerTest.cleanupOrphanForceKillsRecordedProcessTree"
./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeApiContractTest.auditArtifactAndLogPayloadContracts"
```

Отдельное read-only ревью текущего diff не выявило блокирующих замечаний. Дополнительные проверки полностью non-Git workspace и ошибки коммита с последующим local retry не добавлялись: эти пути сохранены, runtime не изменён. Существующая проверка частично отсутствующих Git worktrees и запрета force-publish сохранена.

## Браузерные артефакты и границы проверки

Локальные backend/UI-стенды на `127.0.0.1:8080` и `127.0.0.1:4173` недоступны. Выполнен предусмотренный задачей 4.2 вариант проверки: реальный frontend через Vite и Chromium с детерминированными API-фикстурами. POST-запрос запуска проверен браузером; состояние завершённого Run и SHA в UI получены из фикстуры. Финальные Git-команды и отсутствие удалённых вызовов проверены сервисными тестами с подменой внешних операций. Реальное выполнение Flow и проверка внешнего Git-хостинга в этом сеансе не выполнялись.

- [Форма RU](verification/launch-ru.png)
- [Форма EN](verification/launch-en.png)
- [Консоль RU](verification/completed-ru.png)
- [Консоль EN](verification/completed-en.png)

Новые значения enum, миграции БД, зависимости и отдельная стратегия публикации не добавлены. Change не архивирован.
