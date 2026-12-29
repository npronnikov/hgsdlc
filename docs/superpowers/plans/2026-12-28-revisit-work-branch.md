# Автовозврат на рабочую ветку при откате — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Устранить падение отката из feature-ветки и detached HEAD по задаче GitVerse №162.

**Architecture:** В RevisitWorkspaceService оставить подготовку доступной только для чтения. При откате переключить ветку до сравнения дерева с чекпоинтом, затем использовать существующее восстановление и проверки. Сохранить проверки keepChanges и правила выбора workBranch для обеих версий чекпоинтов.

**Tech Stack:** Java 21, Git, JUnit 5, Mockito, Gradle.

---

### 1. Воспроизвести ошибку

Файл `backend/modules/orchestration/execution/src/test/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceServiceTest.java`.

- [ ] Использовать существующие @TempDir, audit и runRepositoryWorkspaceService. В отдельном тесте настроить RunGitCommandRunner через Mockito thenAnswer с ProcessBuilder в каталоге репозитория. Подготовить активную попытку с per-attempt чекпоинтами, записав для каждого alias SHA и ref в данные CheckpointAudit. Вызвать публичный путь подготовки и отката с keepChanges=false.
- [ ] Добавить тест `reworkRestoresFeatureAndDetachedRepositories`. В двух репозиториях создать ветки run/code и run/spec. Сохранить SHA веток. Сделать чекпоинт с содержимым, отличным от вершины рабочей ветки. В code создать feature/task, закоммитить изменение, затем изменить тот же файл без коммита. В spec выполнить git checkout --detach на другом коммите и привести файлы и индекс к чекпоинту. Это проверит путь, на котором сервис может пропустить restore.
- [ ] Из backend выполнить `./gradlew :modules:orchestration:execution:test --tests 'ru.hgd.sdlc.application.execution.support.RevisitWorkspaceServiceTest.reworkRestoresFeatureAndDetachedRepositories'`. До исправления зафиксировать ошибку несовпадения ветки. После исправления проверить для каждого клона имя ветки, исходный SHA рабочей ветки, отсутствие различий в файлах и индексе относительно чекпоинта, сохранность SHA feature/task и по одному событию revisit_work_branch_restored с alias, expected и actual (feature/task и HEAD).

### 2. Исправить порядок операций

Файл `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`.

- [ ] В freezeCheckpoint и verifyFrozenRepositories передать режим keepChanges в проверку ветки. Для отката разрешить несовпадение имени, сохранив ошибки чтения Git и проверки ref, SHA, состава и путей репозиториев. При keepChanges сохранить прежнюю проверку. В readOnly исключить запись логов и изменение Git.
- [ ] В restoreRepositoriesFromCheckpoint после requireCurrentRevisit и до предварительного clean и вычисления restored определить ожидаемую ветку из repository.workBranch() для per-attempt или run.getWorkBranch() для legacy. При совпадении пропустить переключение. При несовпадении проверить точный refs/heads/<expected>. Если его нет, проверить refs/remotes/origin/<targetBranch>^{commit} и создать рабочую ветку от найденного коммита без настройки upstream. Проверить доступность исходных веток всех репозиториев до первой очистки.
- [ ] Выполнять переключение через runGitCommand. Обычный checkout может упасть на правках отслеживаемых файлов. Для полного отката при конфликте разрешить сброс только отслеживаемых правок в области восстановления и повторить checkout. Не применять безусловный checkout -f, который может удалить мешающие untracked-файлы. При отсутствии обеих веток вернуть REVISIT_WORKSPACE_RESET_FAILED с причиной «ветка не найдена», alias и именами refs. При сбое checkout передать stderr и ожидаемую и фактическую ветки.
- [ ] После переключения повторно проверить ветку. Вычислять restored по текущему индексу и файлам. Сохранить существующие restoreWorkspaceFromCheckpoint, проверку SHA до и после restore, clean и verifyRestoredTree. В обеих ветках выполнения проверить имя ветки. До отметки progress.restored записать событие в аудит рана через существующий AuditTxService только для успешно переключённых репозиториев.
- [ ] Повторить команду из раздела 1. Ожидается успешный тест с двумя событиями аудита.

### 3. Проверить границы и обновить описание ошибки

Использовать тот же тестовый класс и `backend/worker/src/main/resources/assistant/skills/run-node-error-codes.md`.

- [ ] Добавить тест создания отсутствующей рабочей ветки. Подготовить git update-ref refs/remotes/origin/main HEAD, удалить локальную рабочую ветку после перехода на feature. Проверить, что SHA созданной ветки равен SHA origin/main, а дерево совпадает с чекпоинтом.
- [ ] Удалить обе ссылки во втором клоне и проверить код ошибки, причину и отсутствие изменений первого клона. Отдельно вернуть ненулевой exit code и stderr для checkout через Mockito и проверить payload и отсутствие события успеха.
- [ ] Проверить keepChanges=true на другой ветке с незакоммиченной правкой. Сравнить ветку, индекс и содержимое файла до и после вызова. Для уже выбранной рабочей ветки проверить отсутствие checkout ветки и события автовозврата.
- [ ] В строке REVISIT_WORKSPACE_RESET_FAILED описать автовозврат, отсутствие исходной ветки и ошибку checkout. Сохранить описание ошибок восстановления и очистки.
- [ ] Из backend запустить обе существующие группы тестов:

```sh
./gradlew :modules:orchestration:execution:test --tests 'ru.hgd.sdlc.application.execution.support.RevisitWorkspaceServiceTest' :worker:test --tests 'ru.hgd.sdlc.runtime.application.RevisitWorkspaceServiceTest'
```

- [ ] Ожидается BUILD SUCCESS, включая legacy rework и retry. Проверить git diff --check и состав изменений. Для фикса использовать коммит `fix(runtime): restore work branch before checkpoint rollback`.
