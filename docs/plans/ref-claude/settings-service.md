# SettingsService — план рефакторинга

Файл: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`  
Текущий размер: **1016 LOC**, 1 зависимость (`SettingsRepository`)  
Целевой: **~200 LOC** (use-case фасад) + 4 новых класса

## Зависимости сейчас

```
SettingsRepository repository  (единственное поле)
```

~25 публичных строковых констант ключей (`runtime.*`, `catalog.*`) на строках :28–53 — **остаются в SettingsService**. Они импортируются из других сервисов (CatalogGitService, RunLifecycleService и др.) через `SettingsService.KEY_*`, менять нельзя.

## Зависимости фасада после рефакторинга

```
SystemSettingStore, RuntimeSettingsAssembler,
SettingsNormalizer, AgentTemplateLoader
```

---

## Что остаётся в SettingsService (~200 LOC)

**Публичные константы ключей** (строки :28–53) — остаются, используются как `SettingsService.RUNTIME_WORKSPACE_ROOT` и т.д.

**Публичные use-case адаптеры (входные порты):**
- `getRuntimeSettings(GetRuntimeSettingsQuery)` :75 — делегирует `RuntimeSettingsAssembler`
- `getRuntimeAgentCommand(GetRuntimeAgentCommandQuery)` :80 — делегирует `RuntimeSettingsAssembler`
- `listAvailablePublishModes(ListPublishModesQuery)` :98 — делегирует `RuntimeSettingsAssembler`
- `updateRuntimeSettings(UpdateRuntimeSettingsCommand)` :103 — делегирует `RuntimeSettingsAssembler`
- `updateCatalogSettings(UpdateCatalogSettingsCommand)` :123 — делегирует `RuntimeSettingsAssembler`

**Публичные typed getters/setters (~25 штук, остаются как тонкие обёртки):**  
Каждый из них становится однострочным делегатом на `SystemSettingStore`:
```java
public String getWorkspaceRoot() {
    return systemSettingStore.getString(RUNTIME_WORKSPACE_ROOT, DEFAULT_WORKSPACE_ROOT);
}
```
Список: `getWorkspaceRoot` :150, `getWorkspaceRootSetting` :157, `getRuntimeCodingAgent` :161, `getRuntimeCodingAgentSetting` :169, `getRuntimeAgentLaunchCommand` :173, `getRuntimeAgentLaunchCommandSetting` :182, ... (все ~25 методов :150–423).

---

## Выносится: 4 новых класса

### 1. SystemSettingStore (~280 LOC)

**Имена-кандидаты:** `SystemSettingStore` | `SettingStorage` | `SettingsRepositoryFacade`  
**Ответственность:** низкоуровневый типизированный CRUD по `SettingsRepository`: read/write с дефолтами + валидаторы.

**Зависимости:** `SettingsRepository`

| Метод (src line) | Переезжает как |
|---|---|
| `upsert(key, value)` :714 | приватный |
| `latestOf(key, defaultVal)` :722 | приватный |
| `resolveSettingValue(key, normalize, defaultVal)` :735 | приватный |
| `validateAiTimeoutSeconds(value)` :954 | публичный validation helper |
| Все setter-методы `updateWorkspaceRoot` :317, `updateRuntimeCodingAgent` :327, `updateAiTimeoutSeconds` :337, `updateAllowParallelRuns` :347, `updatePromptLanguage` :356, `updateRuntimeAgentLaunchCommand` :366, `updateRuntimeAgentInitCommand` :377, `updateRuntimeAgentAutoInitWhenNoRule` :389, `updateRuntimeAgentSettingsJsonEnabled` :400, `updateRuntimeAgentSettingsJson` :411 | публичные |
| `getCatalogRepoUrl` :277, `getCatalogDefaultBranch` :284, `isCatalogVerifyChecksum` :291 | публичные getters |
| `isAllowParallelRuns` :256, `getAllowParallelRunsSetting` :265, `getPromptLanguage` :269 | публичные getters |
| `getAiTimeoutSeconds` :244, `getAiTimeoutSecondsSetting` :252 | публичные getters |
| `isRuntimeAgentSettingsJsonEnabled` :213, `getRuntimeAgentSettingsJsonEnabledSetting` :223 | публичные getters |
| `isRuntimeAgentAutoInitWhenNoRule` :199, `getRuntimeAgentAutoInitWhenNoRuleSetting` :209 | публичные getters |
| `getRuntimeAgentSettingsJson` :233, `getRuntimeAgentSettingsJsonSetting` :240 | публичные getters |

Оценочный размер: **~280 LOC**

---

### 2. SettingsNormalizer (~110 LOC)

**Имена-кандидаты:** `SettingsNormalizer` | `SettingValueNormalizer` | `SettingsCoercion`  
**Ответственность:** чистые normalization-функции — `@Component` или static class без состояния.  
**Используется также из:** `PublicationService` и `PublicationPrPollService` (3 копии `normalizeScmProvider`/`normalizeScmApiBaseUrl` схлопываются в один класс).

**Зависимости:** нет (чистые строковые преобразования)

| Метод (src line) | Переезжает как |
|---|---|
| `normalizeBranch(s)` :745 | публичный |
| `normalizePublishMode(s)` :752 | публичный |
| `normalizeScmProvider(s)` :763 | публичный (шарится с Publication) |
| `normalizeScmApiBaseUrl(s)` :774 | публичный (шарится с Publication) |
| `trimToEmpty(s)` :789 | публичный |
| `normalizeLocalGitUsername(s)` :826 | публичный |
| `normalizeLocalGitEmail(s)` :833 | публичный |
| `normalizeWorkspaceRoot(s)` :840 | публичный |
| `normalizePromptLanguage(s)` :851 | публичный |
| `normalizeCodingAgent(s)` :862 | публичный |
| `normalizeAgentLaunchCommand(s)` :869 | публичный |
| `normalizeAgentInitCommand(s)` :876 | публичный |
| `normalizeAgentSettingsJson(s)` :935 | публичный |

Оценочный размер: **~110 LOC**

---

### 3. AgentTemplateLoader (~150 LOC)

**Имена-кандидаты:** `AgentTemplateLoader` | `CodingAgentDefaults` | `AgentSettingsTemplates`  
**Ответственность:** чтение classpath-шаблонов, key-builders и дефолтные команды на каждый агент (claude, qwen, gigacode).

**Зависимости:** нет (classpath resource loading через `ClassPathResource`)

| Метод (src line) | Переезжает как |
|---|---|
| `loadClasspathResource(path)` :942 | приватный |
| `agentLaunchCommandKey(agent)` :883 | публичный |
| `agentSettingsJsonEnabledKey(agent)` :887 | публичный |
| `agentSettingsJsonKey(agent)` :891 | публичный |
| `agentInitCommandKey(agent)` :895 | публичный |
| `agentAutoInitWhenNoRuleKey(agent)` :899 | публичный |
| `agentSettingsJsonTemplateResourcePath(agent)` :903 | публичный |
| `defaultAgentLaunchCommand(agent)` :913 | публичный |
| `defaultAgentInitCommand(agent)` :924 | публичный |
| `getRuntimeAgentSettingsJsonTemplate(agent)` :227 | публичный |

Оценочный размер: **~150 LOC**

---

### 4. RuntimeSettingsAssembler (~220 LOC)

**Имена-кандидаты:** `RuntimeSettingsAssembler` | `RuntimeSettingsAggregator` | `SettingsFacade`  
**Ответственность:** композитная сборка/обновление агрегатов — `getRuntimeSettings()`, `updateRuntimeSettings(many args)`, `updateCatalogSettings(many args)`, `listAvailablePublishModes`, `getRuntimeAgentCommand`.

**Зависимости:** `SystemSettingStore`, `SettingsNormalizer`, `AgentTemplateLoader`

| Метод (src line) | Переезжает как |
|---|---|
| `getRuntimeSettings(userId)` :426 | публичный — собирает `RuntimeSettings` record из SystemSettingStore |
| `updateRuntimeSettings(много аргументов)` :514 | публичный — обновляет через SystemSettingStore |
| `updateCatalogSettings(много аргументов)` :626 | публичный — обновляет через SystemSettingStore |
| `listAvailablePublishModes(userId)` :300 | публичный — собирает список `PublishModeOption` |
| `getRuntimeAgentCommand(userId, agent)` :80 | публичный — собирает `AgentCommandResult` |
| record `RuntimeSettings` :965 | переезжает |
| record `PublishModeOption` :997 | переезжает |
| record `AgentCommandResult` :1002 | переезжает |

Оценочный размер: **~220 LOC**

---

### 5. LegacyGitPasswordMigration (~60 LOC)

**Имена-кандидаты:** `LegacyGitPasswordMigration` | `LegacyScmTokenMigration`  
**Место:** `bootstrap/` (с `@PostConstruct` аналогично другим инициализаторам)  
**Ответственность:** разовая миграция legacy git-password → scm-token при старте приложения.

**Зависимости:** `SystemSettingStore`

| Метод (src line) | Переезжает как |
|---|---|
| `migrateLegacyGitPasswordToScmToken()` :793 | `@PostConstruct migrate()` |
| `isPrPublishModeAvailable()` :819 | приватный |
| record `LegacyTokenMigrationResult` :1012 | переезжает |

Оценочный размер: **~60 LOC**

---

## Потребители SettingsService (нужно проверить после Phase 2.6)

После создания `SystemSettingStore` часть потребителей может начать зависеть от него напрямую:

```bash
git grep -n 'SettingsService\|settingsService\.' backend/src/main/java/ | grep -v SettingsService.java | grep -v test
```

Ожидаемые потребители:
- `RunLifecycleService` (getWorkspaceRoot, getRuntimeCodingAgent, etc.)
- `GateDecisionService` (getWorkspaceRoot)
- `PublicationService` (getCatalogRepoUrl, getCatalogDefaultBranch, etc.)
- `PublicationPrPollService` (те же catalog-настройки)
- `CatalogGitService` (те же)
- `CatalogService` (getPromptLanguage, etc.)
- `RunWorkspaceBootstrap` (getWorkspaceRoot, getRuntimeAgentSettingsJson, etc.)

После рефакторинга: SettingsService остаётся точкой входа для всего, что не требует прямого CRUD. `SystemSettingStore` инъектируется только внутри `SettingsService`-пакета.

---

## Миграционный чеклист

- [x] Phase 1.15 SettingsNormalizer создан (3 копии normalizeScm* схлопнуты)
- [x] Phase 1.16 AgentTemplateLoader создан
- [x] Phase 1.17 LegacyGitPasswordMigration вынесен в bootstrap/
- [x] Phase 2.6 SystemSettingStore создан — все upsert/latestOf/resolveSettingValue переехали
- [x] Phase 2.6 RuntimeSettingsAssembler создан — composit методы переехали
- [x] SettingsService делегирует в SystemSettingStore (typed getters и update-методы — делегаты)
- [ ] `wc -l SettingsService.java` < 250 (компромисс: сейчас 381, требуется отдельный cleanup)
- [x] Публичные константы ключей не тронуты (binary compatibility)
- [x] `./gradlew test` — зелёные
