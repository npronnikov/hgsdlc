# План реализации

## Краткое резюме
Нужно внедрить provider-aware публикацию для GitHub/Gitea с корректным SSH push и созданием PR через API, сохранив обратную совместимость для текущего GitHub-сценария. План состоит из 7 атомарных шагов: сначала настройки и валидация, затем runtime publish, затем publication pipeline, затем UI и тесты. Основной риск — расхождение поведения между runtime-run publish и catalog publication (две разные реализации push/PR).

## Архитектурные решения
- **Решение 1**: Разделить auth для push и PR: push может идти по SSH или HTTPS+PAT, PR всегда через HTTP API выбранного провайдера (`github`/`gitea`) с токеном.
- **Решение 2**: Для SSH push использовать одну команду с upstream: `git push --force-with-lease --set-upstream origin <branch>:<branch>`, чтобы исключить ошибку про отсутствующий upstream.
- **Решение 3**: Транспорт push выбирать по `project.repo_url`: HTTPS URL + PAT -> push по HTTPS; SSH URL -> push только по SSH.
- **Решение 4**: Не добавлять миграции БД — системные настройки хранятся key-value в `system_settings`.

---

## Шаги реализации

### Шаг 1 — Зафиксировать требования и контракт настроек (complexity: low)
**Цель**: Формализовать новые настройки и правила, чтобы backend/frontend реализовывали один и тот же контракт.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/settings/application/SettingsService.java` — добавить ключи новых настроек (`catalog.scm_provider`, `catalog.scm_api_base_url`, `catalog.scm_api_token`), дефолты и нормализацию.
- `backend/src/main/java/ru/hgd/sdlc/settings/api/SettingsController.java` — расширить `CatalogSettingsRequest` и `RuntimeSettingsResponse` новыми полями.
- `docs/` (новый файл, например `docs/scm-publish.md`) — описать matrix поведения для GitHub/Gitea.

**Детали реализации**:
```java
// SettingsService.java
public static final String CATALOG_SCM_PROVIDER_KEY = "catalog.scm_provider";
public static final String CATALOG_SCM_API_BASE_URL_KEY = "catalog.scm_api_base_url";
public static final String CATALOG_SCM_API_TOKEN_KEY = "catalog.scm_api_token";

private String normalizeScmProvider(String provider) {
    // github | gitea
}
```

**Зависит от**: нет зависимостей

**Проверка**:
- `./gradlew compileJava` — компиляция успешна.
- Проверка JSON-контракта `/api/settings/runtime` на наличие новых полей.

---

### Шаг 2 — Реализовать provider-aware доступность publish_mode=pr (complexity: medium)
**Цель**: Если API token или API base URL не настроены, убрать опцию `PR` из списков выбора publish mode в UI и дополнительно защитить backend-валидацией.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunLifecycleService.java` — добавить проверку `publish_mode=pr` + непустой `scm_api_token`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/api/RuntimeController.java` — сохранить читаемую ошибку для клиента.
- `frontend/src/pages/RunLaunch.jsx` — удалить/скрыть опцию `PR` из списка `Publish mode`, если token или API URL не заданы.
- `frontend/src/pages/FlowDebugger.jsx` — аналогично удалить/скрыть `PR` в модалке `Run Draft`.

**Детали реализации**:
```java
if (publishMode == RunPublishMode.PR
    && (isBlank(settingsService.getRuntimeSettings().scmApiToken())
        || isBlank(settingsService.getRuntimeSettings().scmApiBaseUrl()))) {
    throw new ValidationException("publish_mode=pr requires configured scm_api_token and scm_api_base_url");
}
```

**Зависит от**: шаг 1

**Проверка**:
- В UI (RunLaunch/FlowDebugger) опция `PR` отсутствует в списке, когда token или API URL не заданы.
- Unit/интеграционный тест create-run с `publish_mode=pr` без токена/API URL -> `400`.
- create-run с `publish_mode=branch` без токена -> успешно.

---

### Шаг 3 — Обновить Runtime publish push под SSH-first сценарий (complexity: high)
**Цель**: Стабильно пушить ветку в GitHub/Gitea с корректным выбором транспорта: HTTPS+PAT для HTTPS URL, SSH-only для SSH URL; включить upstream в одной команде.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunPublishService.java` — заменить push-команду и стратегию выбора remote/URL.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java` — проверить наличие audit push-события; если отсутствует в нужной ветке, добавить.

**Детали реализации**:
```java
// HTTPS project URL + PAT -> push по authenticated URL
git push --force-with-lease --set-upstream <authenticatedHttpsUrl> <workBranch>:<workBranch>

// SSH project URL -> push только по origin (SSH remote)
git push --force-with-lease --set-upstream origin <workBranch>:<workBranch>
```

**Зависит от**: шаг 2

**Проверка**:
- Runtime flow с SSH `project.repo_url` и новым `run/<uuid>`: push проходит без ошибки upstream.
- Runtime flow с HTTPS `project.repo_url` и заданным PAT: push проходит по HTTPS.
- Повторный запуск publish для того же run не ломается.
- В audit есть событие успешного push (например `publish_push_succeeded`) с `work_branch` и transport-контекстом.

---

### Шаг 4 — Добавить PR-клиенты для GitHub/Gitea в Runtime publish (complexity: high)
**Цель**: Создавать PR через API выбранного провайдера (`github`/`gitea`) и хранить URL/номер как сейчас.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunPublishService.java` — вынести PR-часть в provider-aware методы.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunPublishService.java` (или новый helper-класс в том же пакете) — реализация GitHub/Gitea payload/endpoint.

**Детали реализации**:
```java
switch (settings.scmProvider()) {
  case "github" -> POST {apiBase}/repos/{owner}/{repo}/pulls
  case "gitea"  -> POST {apiBase}/repos/{owner}/{repo}/pulls
  default -> throw new PublishException("create_pr", "SCM_PROVIDER_UNSUPPORTED", ...);
}
```

**Зависит от**: шаги 1, 3

**Проверка**:
- GitHub regression: PR создаётся как раньше.
- Gitea: PR создаётся через `/api/v1/repos/{owner}/{repo}/pulls`.
- Без токена PR-режим не доходит до publish (пойман на шаге 2).

---

### Шаг 5 — Привести PublicationService к тем же правилам (complexity: high)
**Цель**: Единое поведение для публикации skill/rule/flow (catalog pipeline), чтобы GitHub/Gitea работали одинаково с runtime pipeline.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/publication/application/PublicationService.java` —
  - push через `origin` + `--set-upstream`;
  - provider-aware PR creation (GitHub/Gitea);
  - валидация токена для PR-ветки.
- `backend/src/main/java/ru/hgd/sdlc/settings/application/SettingsService.java` — использовать те же новые SCM-настройки при чтении catalog settings.

**Детали реализации**:
```java
runGit(List.of("git", "-C", repoPath, "push",
               "--force-with-lease", "--set-upstream",
               "origin", branchName + ":" + branchName));
```

**Зависит от**: шаги 1, 4

**Проверка**:
- Публикация skill/rule/flow в Gitea с SSH repo URL + токеном API -> push + PR OK.
- Публикация в PR-режиме без токена -> понятная validation error.

---

### Шаг 6 — Обновить UI Settings + RunLaunch + FlowDebugger (complexity: medium)
**Цель**: Дать выбор провайдера в настройках и провести финальную синхронизацию UI с правилом доступности PR.

**Файлы**:
- `frontend/src/pages/Settings.jsx` — добавить поля `SCM Provider`, `SCM API Base URL`, `SCM API Token`; отправка в `/settings/catalog`.
- `frontend/src/pages/RunLaunch.jsx` —
  - загрузить runtime settings;
  - убедиться, что список `Publish mode` соответствует правилу из шага 2.
- `frontend/src/pages/FlowDebugger.jsx` — аналогично для `Run Draft`.

**Детали реализации**:
```jsx
const prAllowed = Boolean(runtimeSettings?.scm_api_token?.trim());
<Select options={[{value:'branch'}, {value:'pr', disabled: !prAllowed}]} />
```

**Зависит от**: шаг 1

**Проверка**:
- Без токена или API URL: PR option отсутствует в обоих экранах запуска.
- С токеном: PR option доступен.
- Ошибка backend на прямой API-вызов корректно отображается в UI.

---

### Шаг 7 — Тесты, базлайны и документация эксплуатации (complexity: medium)
**Цель**: Зафиксировать поведение и защититься от регрессий.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/settings/application/SettingsServiceTest.java` — нормализация/дефолты новых SCM-настроек.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java` — сценарии PR/branch при наличии/отсутствии токена.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java` — контракт create-run валидации.
- `backend/src/test/resources/runtime/baseline/*.json` — обновить baseline при изменении audit/error payload.
- `docs/scm-publish.md` — runbook для GitHub/Gitea.

**Детали реализации**:
```java
// Пример проверки
assertThatThrownBy(() -> createRun(publishMode="pr", token=""))
  .hasMessageContaining("requires configured scm_api_token");
```

**Зависит от**: шаги 2–6

**Проверка**:
- `./gradlew test` — все тесты зелёные.
- `npm --prefix frontend run -s build` — фронт собирается.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Runtime и Publication реализуют разные правила push/PR | med | high | Вынести общие helper-методы/паттерн и покрыть интеграционными тестами оба контура |
| Неверный API base URL для Gitea | med | med | Валидация URL в settings + health-check в UI подсказке |
| SSH-ключ есть на хосте, но процесс не видит `SSH_AUTH_SOCK` | med | high | Документация запуска сервиса + явный error message в publish_failed |
| Регрессия GitHub PR | low | high | Сохранить текущий GitHub payload/headers и добавить regression test |
| Требования не зафиксированы в `requirements.md` | med | med | Зафиксировать текущие договоренности в `docs/scm-publish.md` до coding |

## Критические точки
- Шаг 3: смена push-команды и transport-поведения (ядро проблемы upstream/SSH/HTTPS+PAT).
- Шаг 4/5: provider-aware PR API (две интеграции, высокий риск несовместимости форматов).
- Шаг 6 + шаг 2: UI и backend должны одновременно блокировать PR без токена.

## Итоговые критерии готовности

- [ ] `./gradlew test` — все тесты проходят
- [ ] `npm --prefix frontend run -s build` — frontend собирается
- [ ] Для `scm_provider=gitea`, SSH `project.repo_url`, `publish_mode=branch` — push проходит одной командой без upstream-ошибки
- [ ] Для HTTPS `project.repo_url` и заданного PAT — push выполняется по HTTPS
- [ ] Для `scm_provider=gitea`, задан токен, `publish_mode=pr` — PR создается через Gitea API
- [ ] Для любого провайдера без токена/API URL опция `PR` отсутствует в UI и отклоняется backend
- [ ] В audit фиксируется событие успешного push (или явно добавлено, если ранее отсутствовало)
- [ ] GitHub текущий сценарий (push+PR) не деградировал
