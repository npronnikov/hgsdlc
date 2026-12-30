# Тестовые интеграции в Kubernetes

Дополнительный набор для локального стенда HGSDLC запускает демонстрационный MCP-сервер и два независимых Jenkins-эмулятора из [testing/tools](../../testing/tools/). Контейнеры используют Node.js из уже загруженного образа worker.

## Установка и остановка

При установке стенда через Docker Desktop передайте флаг `--with-test-tools`:

```bash
HGSDLC_AGENT_PROFILE_FILE=/path/to/private-agents/profile.yaml bash deploy/install-local.sh kubernetes /path/to/private-state --with-test-tools
```

Флаг можно сочетать с `--skip-build`. Установщик задаёт `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL=http://control-plane:8080` в Control Plane и worker через [overlay](platform/kustomization.yaml) и проверяет доступность тестовых сервисов по HTTP. При обновлении стенда с интеграциями снова передавайте `--with-test-tools`.

Для ранее установленного стенда запустите только тестовые интеграции в том же namespace:

```bash
ctx=hgsdlc-local
ns=hgsdlc
bash deploy/k8s-tools/start.sh "$ctx" "$ns"
```

При необходимости третьим аргументом передайте тег уже импортированного образа worker. По умолчанию скрипт берёт образ из StatefulSet `hgsdlc-worker`. Если callback URL ещё отсутствует в конфигурации платформы, добавьте его в свой overlay для Control Plane и worker и выполните согласованное обновление ролей.

| Сервис | Адрес внутри namespace |
|---|---|
| MCP | `http://acceptance-tools:3333/mcp` |
| Jenkins polling | `http://acceptance-tools:8089` |
| Jenkins callback | `http://acceptance-callback:8090` |

Все сервисы имеют тип ClusterIP. Deployment `acceptance-tools` содержит два контейнера (MCP и polling), а Deployment `acceptance-callback` — отдельный callback-эмулятор.

Для остановки завершите тестовые Run и уменьшите число реплик:

```bash
kubectl --context "$ctx" -n "$ns" scale \
  deployment/acceptance-tools deployment/acceptance-callback --replicas=0
```

Для повторного запуска используйте `start.sh`. Конфигурация и Secret сохраняются, а Jenkins при запуске Pod начинает новую историю build.
Если вы изменили исходники или содержимое Secret во время работы сервисов, повторно примените `start.sh` и выполните `rollout restart` соответствующего Deployment.

## MCP

Скрипт один раз создаёт Secret `acceptance-tools` с ключом `mcp-token`. В настройках MCP-серверов нужного проекта создайте включённый сервер `demo-ticket` с транспортом HTTP, адресом из таблицы и Bearer-аутентификацией.

Сохраните токен в приватный файл для ввода в настройках:

```bash
umask 077
MCP_TOKEN_FILE=/path/to/private-state/mcp.token
kubectl --context "$ctx" -n "$ns" get secret acceptance-tools \
  -o jsonpath='{.data.mcp-token}' | base64 --decode > "$MCP_TOKEN_FILE"
```

Запустите flow `ticket-over-mcp` с `env.ticket_number=DEMO-101` или `DEMO-102`.
Для инструмента `validate_flow` можно дополнительно задать ключ `hgsdlc-token` в том же Secret с действующим Bearer-токеном HGSDLC и перезапустить Deployment `acceptance-tools`.
Подробнее о протоколе и тестовых задачах см. в [README MCP-сервера](../../testing/tools/mcp-server/README.md).

## Jenkins polling

В настройках External Gates нужного проекта создайте активный Jenkins-адаптер с режимом Polling и конфигурацией:

```yaml
connection:
  baseUrl: http://acceptance-tools:8089
  username: demo
  crumb: auto
job:
  path: e2e/gate-job
```

Укажите тестовый исходящий API-токен, таймаут 300 секунд и интервал опроса 5 секунд. По умолчанию первый build завершится `FAILURE`, следующие — `SUCCESS`.

## Jenkins callback

Создайте второй активный Jenkins-адаптер в режиме Callback:

```yaml
connection:
  baseUrl: http://acceptance-callback:8090
  username: demo
  crumb: auto
job:
  path: e2e/gate-job
request:
  parameters:
    - name: HGSDLC_CALLBACK_URL
      value: '${gate.callback_url}'
      in: body
```

Сохраните выпущенный платформой callback-токен без завершающего перевода строки в приватный файл `CALLBACK_TOKEN_FILE`. Создайте или обновите Secret, затем перезапустите эмулятор:

```bash
CALLBACK_TOKEN_FILE=/path/to/private-state/callback.token
kubectl --context "$ctx" -n "$ns" create secret generic acceptance-callback \
  --from-file=callback-token="$CALLBACK_TOKEN_FILE" \
  --dry-run=client -o yaml | kubectl --context "$ctx" -n "$ns" apply -f -
kubectl --context "$ctx" -n "$ns" rollout restart deployment/acceptance-callback
kubectl --context "$ctx" -n "$ns" rollout status deployment/acceptance-callback --timeout=120s
```

На свежем стенде callback-эмулятор доступен сразу, а отправка callback заработает после привязки токена к адаптеру. При ротации токена повторите обновление Secret.

Запустите flow `external-gate` с каждым из двух адаптеров по очереди.
Административные эндпоинты эмуляторов защищены токеном из Secret `acceptance-jenkins-admin`; его создаёт `start.sh`. Для проверки истории запросов и доставок:

```bash
kubectl --context "$ctx" -n "$ns" exec deployment/acceptance-tools -c polling -- \
  sh -ec 'curl -fsS -H "X-Admin-Token: $ADMIN_TOKEN" http://127.0.0.1:8089/__admin/state'
kubectl --context "$ctx" -n "$ns" exec deployment/acceptance-callback -- \
  sh -ec 'curl -fsS -H "X-Admin-Token: $ADMIN_TOKEN" http://127.0.0.1:8090/__admin/state'
```

Параметры режимов и управление результатами build описаны в [README Jenkins-эмулятора](../../testing/tools/jenkins-emulator/README.md).
