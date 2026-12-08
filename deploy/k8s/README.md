# Kubernetes для разработки

Используйте контекст `docker-desktop` и namespace `hgsdlc`. Манифесты размещают backend в объединённом режиме, frontend и PostgreSQL на одном узле. Provisioner `rancher.io/local-path` создаёт два PVC с политикой `Retain`. При использовании другого кластера подставьте его локальный provisioner и имя выделенного узла в манифесты.

## Собрать образы

Из корня репозитория выполните:

```bash
docker build -f deploy/backend.Dockerfile --build-arg QWEN_CLI_VERSION=0.20.1 -t hgsdlc-worker-v2/backend:dev .
docker build -f deploy/frontend.Dockerfile -t hgsdlc-worker-v2/frontend:dev .
```

Образы должны быть доступны runtime Kubernetes. Для сборок с отдельными тегами задайте `images` в собственном Kustomize overlay.

## Подготовить namespace и Secret

```bash
kubectl --context docker-desktop apply -f deploy/k8s/namespace.yaml
```

Подготовьте файлы со значениями вне репозитория и ограничьте к ним доступ. Ключ шифрования должен содержать 32 байта в Base64. Сохраните тот же ключ при обновлении стенда.

| Secret | Ключи | Назначение |
|---|---|---|
| `hgsdlc-postgres` | `username`, `password` | Новая PostgreSQL и JDBC-подключение backend |
| `hgsdlc-runtime` | `encryption-key` | Шифрование настроек адаптеров |
| `hgsdlc-qwen` | `settings.json` | Служебная конфигурация Qwen для этого стенда |
| `hgsdlc-initial-admin` | `username`, `password` | Первый запуск с пустой БД |

```bash
kubectl --context docker-desktop -n hgsdlc create secret generic hgsdlc-postgres \
  --from-file=username="$DB_USERNAME_FILE" --from-file=password="$DB_PASSWORD_FILE"
kubectl --context docker-desktop -n hgsdlc create secret generic hgsdlc-runtime \
  --from-file=encryption-key="$ENCRYPTION_KEY_FILE"
kubectl --context docker-desktop -n hgsdlc create secret generic hgsdlc-qwen \
  --from-file=settings.json="$QWEN_SETTINGS_FILE"
kubectl --context docker-desktop -n hgsdlc create secret generic hgsdlc-initial-admin \
  --from-file=username="$INITIAL_ADMIN_USERNAME_FILE" --from-file=password="$INITIAL_ADMIN_PASSWORD_FILE"
```

Задайте в служебном Qwen-профиле доступную модель и доверие к CA вашего провайдера. Копии профиля в Git не требуются.

## Первый запуск

Сформируйте YAML командой `kubectl kustomize deploy/k8s-bootstrap` и примените его через **Create / Apply** в Headlamp. Эквивалентная команда для CLI:

```bash
kubectl --context docker-desktop apply -k deploy/k8s-bootstrap
kubectl --context docker-desktop -n hgsdlc rollout status statefulset/postgres
kubectl --context docker-desktop -n hgsdlc rollout status deployment/backend
kubectl --context docker-desktop -n hgsdlc rollout status deployment/frontend
kubectl --context docker-desktop -n hgsdlc port-forward svc/frontend 18080:80
```

Откройте [локальный frontend](http://127.0.0.1:18080/) и войдите с bootstrap-учётной записью. После первого входа примените Deployment backend из `stand-app.yaml` через Headlamp или весь обычный набор командой `kubectl --context docker-desktop apply -k deploy/k8s`. Если вы уже создали PVC через Headlamp, используйте CLI для повторного применения всего набора. Уже привязанный PV задаёт неизменяемое поле `volumeName`. Проверьте rollout backend и удалите bootstrap Secret после того, как Deployment перестанет его монтировать.

При обновлении используйте `deploy/k8s` и существующие PVC. Опция `DB_RESET=false` сохраняет данные PostgreSQL. Отдельный workspace хранит файловую историю и runtime Qwen.

Вариант запуска на хосте описан в [локальной установке](../../docs/user-guide/getting-started/local-installation.md).
