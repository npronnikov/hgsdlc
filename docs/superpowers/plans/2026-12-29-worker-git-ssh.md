# Git по SSH на worker с Landlock

> **Для реализации агентом.** Использовать навык executing-plans и отмечать выполненные шаги по мере проверки.

**Цель.** Оператор монтирует выделенный каталог с ключом и списком доверенных серверов и задаёт одну переменную окружения контейнера worker. Git платформы, кодинг-агент и Shell используют один ключ. Любой код в этих Run сможет скопировать ключ. Все worker пула используют один ключ с согласованными для всех Run правами.

**Архитектура.** Java 21 читает настройку при старте worker и готовит окружение Git. Rust supervisor получает каталог от launcher через отдельную служебную переменную окружения и добавляет одно правило чтения Landlock. Формат START, ограничения профиля агента и временный HOME сохраняются.

## 1. Настройка worker

- [x] В `backend/worker/src/test/java/ru/hgd/sdlc/bootstrap/WorkerSandboxConfigurationTest.java` проверить запуск с отсутствующей и пустой настройкой, с валидным каталогом по нестандартному пути, с относительным путём, отсутствующим файлом и симлинком. Использовать временные фиктивные файлы. Сначала выполнить `./gradlew :worker:test --tests '*WorkerSandboxConfigurationTest'` из `backend/` и подтвердить падение новых проверок.
- [x] В `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerProcessConfiguration.java` прочитать `environment.getProperty("HGSDLC_WORKER_GIT_SSH_DIR", "")` один раз. Пустое значение отключает интеграцию. В первой версии поддержать split worker с Landlock. При явной настройке в неподдерживаемом режиме вернуть понятную ошибку конфигурации.
- [x] В пакете `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/` добавить `WorkerGitSsh.java`. Проверить абсолютный нормализованный путь без симлинков, наличие читаемых обычных файлов `id_ed25519` и `known_hosts`, владельца ключа и права 0400 или 0600. Отклонять каталог внутри workspace, каталог, содержащий workspace, и корень домашнего каталога. При ошибке останавливать запуск с именем настройки и причиной. Содержимое файлов в логи не выводить.
- [x] Передать одну проверенную настройку в `WorkerRunProcesses` и `LinuxSubreaperProcessLauncher`. Повторить тесты конфигурации. Все сценарии должны пройти.

## 2. Доступ через Landlock

- [x] В `native/process-supervisor/tests/landlock.rs` добавить тесты для PROJECT и AGENT на временном каталоге с фиктивным ключом. Проверить чтение, отказ записи, удаления и переименования, отказ чтения соседнего файла и отказ доступа без настройки. Проверить AGENT с нулём и двумя корнями профиля и PROJECT с кэшем.
- [x] В `LinuxSubreaperProcessLauncher.java` после `ChildProcessEnvironment.install` удалить из окружения запуска значение `HGSDLC_WORKER_GIT_SSH_DIR`, пришедшее из команды, и установить только значение из конфигурации worker для PROJECT и AGENT. Исключить подмену из Flow. Проверить это в `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/LinuxSubreaperProcessLauncherTest.java`.
- [x] В `native/process-supervisor/src/supervisor.rs` получить и удалить служебную переменную до запуска дочерних процессов по образцу NONCE_ENV. Передать значение в подготовку политики Landlock. Адаптировать `native/process-supervisor/src/self_check.rs` и вызов self-check из Java для проверки настроенного каталога при старте.
- [x] В `native/process-supervisor/src/landlock.rs` проверить путь отдельно от readOnlyRoots. Запретить корень, широкие системные каталоги, пересечение с workspace и state, компоненты . и .. и симлинки. Разрешить выделенный подкаталог домашнего каталога, сохраняя запрет на передачу /home/app через обычные roots. Использовать существующие openat2 и rule с READ. При ошибке открытия прервать запуск. Проверить, что права на запись из других правил не перекрывают каталог SSH.
- [x] На Linux с Landlock ABI ≥ 3 выполнить из `native/process-supervisor/` команды `cargo test --locked --test landlock` и `cargo build --release --locked`. Проверить, что тесты реально исполнились и бинарник проходит `target/release/hgsdlc-process-supervisor self-check landlock`.

## 3. Git платформы, агент и Shell

- [x] В `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ManagedWorkerExecutionTest.java` проверить конечное окружение AGENT и PROJECT, включая checkout до старта агента. При выключенной настройке сохранить прежнее окружение. Проверить путь с пробелом и одинарной кавычкой.
- [x] В `WorkerRunProcesses.prepareSandbox` после формирования окружения задать `GIT_SSH_COMMAND` для обоих типов запуска при наличии настройки. Использовать абсолютный путь к ssh и экранировать каждый аргумент для POSIX shell, поскольку Git интерпретирует эту переменную через shell. Пример для точки монтирования, выбранной оператором:

  ```sh
  /usr/bin/ssh -F /dev/null -i /home/app/.ssh/id_ed25519 \
    -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes \
    -o UserKnownHostsFile=/home/app/.ssh/known_hosts
  ```

- [x] Проверить прохождение команды через `ChildProcessEnvironment.java` и запуск Git из реального процесса агента. Сохранить изоляцию HOME. Установить `openssh-client` в слое worker-tools в `deploy/backend.Dockerfile`.
- [x] Из `backend/` на Linux выполнить `./gradlew :worker:test --tests '*WorkerSandboxConfigurationTest' :standalone:test --tests '*ManagedWorkerExecutionTest' --tests '*LinuxSubreaperProcessLauncherTest' --tests '*AcpProcessLauncherTest'` с переменными Linux supervisor job из `.gitverse/workflows/ci.yml`. Проверить XML на пропуски тестов Landlock.

## 4. Развёртывание и приёмка

- [x] В `deploy/compose.split.yaml` и `deploy/k8s-split/roles/worker.yaml` описать опциональное подключение только к worker. В Compose использовать дополнительный override с bind mount только для чтения. В Kubernetes выбирать overlay до применения манифеста через `deploy/k8s-split/render-workloads.sh`. При заданной `HGSDLC_WORKER_GIT_SSH_DIR` копировать файлы из обязательного Secret в выделенный emptyDir с UID 10001 и режимом 0400 для ключа, монтировать его в основной контейнер readOnly. Базовые установки без SSH должны запускаться без Secret. Проверить `docker compose -f deploy/compose.split.yaml config --quiet`, `kubectl kustomize deploy/k8s-split` и `kubectl kustomize deploy/k8s`.
- [x] Обновить `docs/user-guide/team-setup/scm-providers.md`, `deploy/k8s/README.md`, `deploy/k8s-split/README.md` и `docs/spec/execution/acp_runtime.md`. Указать пример `HGSDLC_WORKER_GIT_SSH_DIR=/home/app/.ssh`, ключ без интерактивного пароля, проверенный known_hosts, права всех Run, перезапуск worker при смене ключа и сохранение API-токена для Merge Request.
- [x] На изолированном Linux worker с тестовым SSH-сервером и одноразовым ключом проверить checkout приватного репозитория, fetch из агента и Shell, push рабочей ветки и совпадение SHA на сервере. Подменить ключ сервера и проверить отказ. Убрать переменную, оставив том, и проверить отказ чтения ключа и успешный checkout по HTTPS. Повторить SSH-сценарий с другой точкой монтирования, чтобы исключить зависимость от /home/app/.ssh.
