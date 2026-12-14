# Проверка external gate

Flow [`external-gate@1.0`](1.0/FLOW.yaml) создаёт `docs/aidlc-gate-check.md` агентом Qwen и передаёт Run в Jenkins. Первый отказ ведёт к повторному выполнению `create-file`, успех — к завершению. Допускается не более двух возвратов на доработку. Таймаут идёт в `terminal-complete`, но Run завершается со статусом `FAILED`.

## Что подготовить

- Запущенные backend и frontend, проект с Git-репозиторием и настроенный агент Qwen. Для локального backend задайте `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`; [инструкция запуска](../../../user-guide/getting-started/local-installation.md).
- При использовании [`metadata.yaml`](1.0/metadata.yaml) проверьте, что `team_code: Demo` и `platform_code: BACK` подходят вашей организации; при необходимости замените их. `coding_agent: qwen` соответствует инструкции Flow.
- Опубликуйте Flow в каталоге приложения и настройте в проекте активный Jenkins-адаптер. В Flow указан только `adapter.type`; URL, job и токен относятся к настройке адаптера. Если активных Jenkins-адаптеров несколько, выберите нужный при запуске Run.

## Проверка маршрутов через эмулятор

Эмулятор из [`testing/tools/jenkins-emulator`](../../../../testing/tools/jenkins-emulator/README.md) имитирует Jenkins API и по умолчанию возвращает `FAILURE` для первого build, `SUCCESS` для второго. Он проверяет маршрутизацию и повторную AI-ноду, но не читает файл Run.

Из корня репозитория запустите:

```bash
cd testing/tools/jenkins-emulator
./polling.sh
```

В настройках проекта → **External Gates** создайте Jenkins-адаптер с YAML:

```yaml
connection:
  baseUrl: http://127.0.0.1:8089
  username: demo
  crumb: auto
job:
  path: e2e/gate-job
```

Выберите `Polling`, таймаут 300 секунд и интервал опроса 5 секунд. В поле секрета введите любой тестовый API token: эмулятор по умолчанию принимает любые Basic credentials. Сохраните адаптер и нажмите **Проверить подключение**. Для запуска он должен иметь статус `ACTIVE`.

Запустите `external-gate@1.0` в проекте. В Run проверьте цепочку `create-file → verify-file → create-file → verify-file → terminal-complete` и итоговый статус `COMPLETED`. Состояние эмулятора доступно по адресу `http://127.0.0.1:8089/__admin/state`. Перезапуск эмулятора сбрасывает счётчик build. Для проверки таймаута используйте описанную в [README эмулятора](../../../../testing/tools/jenkins-emulator/README.md#сценарии) ручную задержку `autoCompleteMs: 0` и задайте короткий таймаут адаптера.

Для `Callback` задайте backend переменную `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL`, выберите режим `Callback` в адаптере и запустите `./callback.sh` с выданным токеном, как описано в [README эмулятора](../../../../testing/tools/jenkins-emulator/README.md#callback). По умолчанию callback-эмулятор завершает build успешно. Для проверки rework запустите его напрямую из `testing/tools/jenkins-emulator`: `HGSDLC_CALLBACK_TOKEN='<токен>' EMULATOR_MODE=callback MODE=sequence npm start`.

## Проверка содержимого реальной Jenkins job

Эмулятор не проверяет Git-файлы. Для проверки самого файла настройте Jenkins job на checkout ветки `HGSDLC_RUN_BRANCH`, которую передаёт HG SDLC, и выполните shell step:

```bash
set -eu
git fetch origin "$HGSDLC_RUN_BRANCH"
git checkout --detach FETCH_HEAD
test -f docs/aidlc-gate-check.md
printf '# Проверка external gate\n\nФайл создан кодинг-агентом Qwen.\n' |
  cmp - docs/aidlc-gate-check.md
```

В Jenkins объявите строковый параметр `HGSDLC_RUN_BRANCH`; при необходимости добавьте остальные передаваемые HG SDLC параметры. Ненулевой код шага приводит к `on_rework`, успешный — к `on_success`. Для интеграции с реальным Jenkins, настройки параметров и callback см. [руководство по внешним гейтам](../../../user-guide/team-setup/external-gates.md).

[`testing/tools/webhook-receiver`](../../../../testing/tools/webhook-receiver/README.md) принимает **исходящие вебхуки** HG SDLC. Он не заменяет Jenkins callback: его можно запустить отдельно для наблюдения событий `EXTERNAL_GATE_WAITING` и `EXTERNAL_GATE_RESOLVED`, если в проекте настроена отправка этих событий.
