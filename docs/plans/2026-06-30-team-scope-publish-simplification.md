# Team Scope Publish Simplification

**Дата:** 2026-06-30  
**Статус:** Ready to implement  
**Автор:** Madnick

## Цель

Убрать лишнюю ceremony при создании и публикации flow/skill/rule для `FLOW_CONFIGURATOR` в scope `team`.

Сейчас:
1. Создать черновик → Save (draft)
2. Нажать "Request publication" → модалка → "Request"
3. Перейти в Publications → Approve
4. Backend: `db_finalize` (без PR, просто DB-запись)

Стало должно быть:
1. Создать → Save & Publish (одна кнопка, без модалок)
2. Backend: сразу `published`

Pipeline для team scope уже поддерживает прямой DB-write — убираем только UX-обёртку поверх него.

---

## Задача 1: Убрать принудительный префикс `team-` для ID

Сейчас `FlowService`, `SkillService`, `RuleService` кидают `ValidationException` если ID team-scope не начинается с `team-`. Это излишнее ограничение.

**Изменения:**

Удалить оба блока в методе `validateIdForScope(id, scope, fieldName)` в каждом из трёх сервисов:

```java
// УДАЛИТЬ:
if (TEAM_SCOPE.equals(scope) && !id.startsWith(TEAM_ID_PREFIX)) {
    throw new ValidationException(fieldName + " for team scope must start with '" + TEAM_ID_PREFIX + "'");
}
if (ORGANIZATION_SCOPE.equals(scope) && id.startsWith(TEAM_ID_PREFIX)) {
    throw new ValidationException(fieldName + " for organization scope must not start with '" + TEAM_ID_PREFIX + "'");
}
```

**Файлы:**
- `backend/.../application/catalog/workflow/FlowService.java` (строки 412–418)
- `backend/.../application/catalog/skill/SkillService.java` (строки 692–698)
- `backend/.../application/catalog/rule/RuleService.java` (строки 527–533)

**Риск:** Низкий. Существующие данные с `team-` prefix остаются валидными. Новые данные без prefix тоже принимаются.

---

## Задача 2: Дефолтный scope = `team` при создании нового флоу

**Файл:** `frontend/src/hooks/useFlowEditor.js` строка 87

```js
// Было:
scope: 'organization',

// Стало:
scope: 'team',
```

Дополнительно проверить наличие аналогичного `emptySkill` / `emptyRule` дефолта в хуках для Skills и Rules — и поменять там тоже.

---

## Задача 3: Прямая публикация для team scope (backend)

### 3a. Добавить `directPublish*` методы в `PublicationService`

Метод `directPublishFlow(FlowVersion flow, String actorId)`:
- **Не** создаёт `PublicationRequest`
- Создаёт `PublicationJob` напрямую
- Вызывает `publicationPipeline.publishFlow(flow, job)` — для team scope это уже `db_finalize` (ветка уже есть)
- Финализирует: `flow.setStatus(PUBLISHED)`, `flow.setPublicationStatus(PUBLISHED)`, сохраняет

По аналогии: `directPublishSkill(...)` и `directPublishRule(...)`.

### 3b. Изменить ветку `requestPublish` в FlowService / SkillService / RuleService

Текущий код в `FlowService.save()` (строки 359–373):

```java
if (requestPublish) {
    entity.setPublicationStatus(PublicationStatus.PENDING_APPROVAL);
    entity.setLastPublishError(null);
    entity.setPublishedPrUrl(null);
    entity.setPublishedCommitSha(null);
}
// ...
if (requestPublish) {
    publicationService.upsertFlowRequest(saved, resolveSavedBy(command.user()));
}
```

Заменить на:

```java
if (requestPublish && isTeamScope(scope) && isPrivilegedUser(command.user())) {
    publicationService.directPublishFlow(saved, resolveSavedBy(command.user()));
} else if (requestPublish) {
    entity.setPublicationStatus(PublicationStatus.PENDING_APPROVAL);
    entity.setLastPublishError(null);
    entity.setPublishedPrUrl(null);
    entity.setPublishedCommitSha(null);
    // ... save entity first, then:
    publicationService.upsertFlowRequest(saved, resolveSavedBy(command.user()));
}
```

Где `isPrivilegedUser(User user)` — проверяет роль `ADMIN` или `FLOW_CONFIGURATOR`.

### Порядок в коде

Важно: `entity` нужно сохранить (`repository.save(entity)`) **до** вызова `directPublishFlow`, чтобы `saved` был персистентен.

---

## Задача 4: Frontend — кнопка "Publish" вместо "Request publication" для team scope

### 4a. `FlowEditor.jsx` — заменить кнопку в header

```jsx
// Было (в блоке canManageCatalog && isEditing):
<Button color="primary" variant="outlined" onClick={openPublishDialog}>
  Request publication
</Button>

// Стало:
{flowMeta.scope === 'team' ? (
  <Button
    color="primary"
    variant="outlined"
    onClick={async () => {
      const ok = await saveFlow({ publish: true });
      if (ok) setIsEditing(false);
    }}
  >
    Publish
  </Button>
) : (
  <Button color="primary" variant="outlined" onClick={openPublishDialog}>
    Request publication
  </Button>
)}
```

Аналогично для кнопки "Request publication" в блоке `!isEditing && currentStatus === 'draft'`.

### 4b. `useFlowEditor.js` — скорректировать success message

```js
// Было:
message.success(publish ? 'Publication requested' : 'Draft saved');

// Стало:
message.success(publish
  ? (flowMeta.scope === 'team' ? 'Published' : 'Publication requested')
  : 'Draft saved');
```

---

## Порядок реализации

| # | Задача | Файлы | Риск |
|---|--------|-------|------|
| 1 | Убрать prefix validation | FlowService, SkillService, RuleService | Низкий |
| 2 | Default scope = team | useFlowEditor.js (+ Skills/Rules хуки) | Минимальный |
| 3a | `directPublish*` в PublicationService | PublicationService.java | Средний |
| 3b | Ветка requestPublish в сервисах | FlowService, SkillService, RuleService | Средний |
| 4 | Frontend кнопка + message | FlowEditor.jsx, useFlowEditor.js | Минимальный |

## Проверка после реализации

- [ ] `./gradlew test` — все тесты зелёные
- [ ] Создать flow с scope=team без prefix `team-` — должен сохраниться
- [ ] Для FLOW_CONFIGURATOR + scope=team кнопка "Publish" → сразу `status=published`
- [ ] Для scope=organization кнопка "Request publication" → модалка → pending_approval как раньше
- [ ] Для PRODUCT_OWNER публикация по-прежнему идёт через approval (не FLOW_CONFIGURATOR)
