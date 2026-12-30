# Worker с Codex и Claude Code в Kubernetes

[Дополнительный Dockerfile](../worker-agents.Dockerfile) устанавливает в `worker-runtime` два ACP-моста вместе с клиентами. Выбор команды в Runtime определяет, какой из них запустит worker. Один образ подходит для обоих вариантов Kubernetes. Он наследует Qwen, пользователя `app`, supervisor и entrypoint от базового worker.

| Агент | Команда запуска в Runtime | Проверенная версия |
|---|---|---|
| Codex | `codex-acp` | `@agentclientprotocol/codex-acp` 2.6.0 и `@openai/codex` 0.166.0 |
| Claude Code | `claude-agent-acp` | `@agentclientprotocol/claude-agent-acp` 0.117.0 со встроенным Claude Code из SDK |

## Собрать образ

Используйте обычный worker той же ревизии, что и Control Plane. Выполните команды из корня проекта в Docker-контексте, где хранится базовый образ. Укажите его тег или digest в `WORKER_BASE`.

```bash
revision=$(git rev-parse HEAD)
docker build --target worker-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc-worker-v2/worker-runtime:dev .
docker build -f - --build-arg WORKER_BASE=hgsdlc-worker-v2/worker-runtime:dev \
  -t hgsdlc-worker-v2/worker-runtime:codex-claude - < deploy/worker-agents.Dockerfile
```

Второй шаг читает только Dockerfile из stdin. Файлы проекта и каталог профиля не входят в контекст этой сборки. Npm нужен во время сборки. Версии можно изменить через `CODEX_VERSION`, `CODEX_ACP_VERSION` и `CLAUDE_ACP_VERSION`. Перед выпуском проверьте поддержку ACP и новый Run на целевой архитектуре.

В этих локальных манифестах стоит `imagePullPolicy: Never`. Загрузите тег `hgsdlc-worker-v2/worker-runtime:codex-claude` в containerd **каждого** узла с worker. Для Docker Desktop используйте тот же [способ загрузки на узел](../k8s-split/README.md#публичный-frontend), что для frontend. Если кластер работает в kind, загрузите образ по имени кластера.

```bash
kind load docker-image hgsdlc-worker-v2/worker-runtime:codex-claude --name "$KIND_CLUSTER"
```

Если загрузчик kind не распознаёт конфигурацию containerd, на одноузловом стенде Docker Desktop импортируйте образ через `ctr` внутри контейнера узла. Укажите Kubernetes-контекст и узел этого же стенда.

```bash
set -o pipefail
: "${ctx:?Укажите контекст kubectl}" "${node:?Укажите контейнер узла kind}"
platform=linux/$(kubectl --context "$ctx" get node "$node" -o jsonpath='{.status.nodeInfo.architecture}')
docker image save --platform "$platform" hgsdlc-worker-v2/worker-runtime:codex-claude |
  docker exec -i "$node" ctr --namespace k8s.io images import --platform "$platform" -
```

## Выбрать вариант Kubernetes

Сначала подготовьте БД, тома и bootstrap для выбранного варианта. При создании Secret можно сразу передать обе секции. Для примера подготовьте в `AGENT_DIR` три обычных файла на одном уровне. Укажите пути относительно `profile.yaml`.

```yaml
codex:
  connection:
    baseUrl: https://gateway.example.org/openai/v1
    apiKeyFile: codex-v1
    defaultModel: GLM-5.2
claude:
  connection:
    baseUrl: https://gateway.example.org/anthropic
    apiKeyFile: claude-v1
    defaultModel: GLM-5.2
```

Все три поля в каждой секции обязательны. Codex использует Responses API, Claude, Qwen и GigaCode используют Anthropic Messages. Если нужен частный центр сертификации, добавьте его публичный PEM-файл в тот же каталог и укажите `caFile: gateway.pem` в соответствующих блоках `connection`. [Примеры секций и правила подключения](../../docs/user-guide/getting-started/coding-agents.md#пример-profileyaml)

В файлах `codex-v1` и `claude-v1` храните только соответствующие ключи, каждый в своём файле. Секция Qwen для этого примера не требуется. Создайте Secret по инструкции нужного стенда. В таблице приведены начальные имена.

| Вариант | Предварительная установка | Каталог для `kubectl apply -k` | Namespace | Secret |
|---|---|---|---|---|
| Основной | [deploy/k8s](../k8s/README.md) до применения рабочего набора | `deploy/k8s-agents/main` | `hgsdlc` | `hgsdlc-agents-v1` |
| Split | [deploy/k8s-split](../k8s-split/README.md) до применения workloads | `deploy/k8s-agents/split` | `hgsdlc-worker-v2-split-check` | `split-agents-v1` |

Вместо штатного рабочего набора примените один из двух каталогов из таблицы. Для split разверните frontend отдельной командой из инструкции split. По умолчанию для основного варианта используются две реплики, для split — одна. При обновлении существующего стенда сохраните в своём overlay имена действующих Secret, теги других ролей и настройки узлов. Для worker и его init-контейнера каждый overlay задаёт один и тот же тег. Повторное применение штатных манифестов без overlay, в том числе через локальный установщик, вернёт исходный образ.

```bash
: "${ctx:?Укажите контекст kubectl}" "${ns:?Укажите namespace}" "${overlay:?Укажите каталог из таблицы}"
kubectl --context "$ctx" -n "$ns" apply -k "$overlay"
kubectl --context "$ctx" -n "$ns" rollout status statefulset/hgsdlc-worker
kubectl --context "$ctx" -n "$ns" exec hgsdlc-worker-0 -c worker -- codex-acp --version
kubectl --context "$ctx" -n "$ns" exec hgsdlc-worker-0 -c worker -- claude-agent-acp --version
```

В мастере или Runtime выберите агента и задайте прямую команду из первой таблицы. Сохраните её, нажмите «Проверить агента», выберите модель и создайте Run. Для второго агента повторите эти действия. Использование прямых команд исключает загрузку пакетов через `npx` при каждом старте. При смене профиля выполните [ротацию Secret](../k8s/README.md#ротация-профиля-и-ключа) и перезапустите все worker.

Проверка образа при выпуске: Linux arm64, Docker Desktop, kind, две реплики в каждом из двух namespace. Мосты Codex и Claude успешно ответили на ACP `initialize` от имени непривилегированного пользователя worker во всех четырёх Pod. Проверка запуска и версии выполняется без ключей. Для проверки модели и Run подключите свой профиль.
