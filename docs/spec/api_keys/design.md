---
version: "1.0"
last_updated: 2026-05-31
---

# Дизайн: API Keys

## Обзор

Аутентификация по API-ключу реализована в виде Spring Security фильтра (`ApiKeyAuthFilter`), перехватывающего заголовки `Authorization: ApiKey ...`. Генерация токена использует `SecureRandom` для 32 байт → hex-кодирование. Верификация — bcrypt. Очистка выполняется через `ApiKeyCleanupJob` (`@Scheduled`).

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `ApiKeyService` | Создание, список, отзыв ключей; генерация plaintext-токена; вычисление хеша |
| `ApiKeyAuthFilter` | Spring Security фильтр: извлечение префикса → поиск в БД → bcrypt-верификация → установка контекста |
| `ApiKeyPrincipal` | Принципал безопасности с `allowedProjectIds`; помещается в контекст безопасности |
| `ApiKeyCleanupJob` | `@Scheduled(cron = "0 0 3 * * *")` — удаляет истёкшие+отозванные+старше 30 дней ключи |
| `ExternalRuntimeController` | Проверяет `ApiKeyPrincipal.allowedProjectIds` для доступа с привязкой к проекту |

---

## Схема БД — `api_keys`

| Поле | Тип | Описание |
|------|-----|---------|
| `id` | UUID | PK |
| `name` | VARCHAR | Отображаемое имя (не уникально) |
| `key_prefix` | VARCHAR(16) UNIQUE | Первые 16 hex-символов; индексировано для O(1) поиска |
| `key_hash` | VARCHAR | bcrypt-хеш полного токена |
| `expires_at` | TIMESTAMP | Дата истечения (обязательна, должна быть в будущем при создании) |
| `revoked_at` | TIMESTAMP | NULL = активен; устанавливается при отзыве |
| `last_used_at` | TIMESTAMP | Обновляется при каждой успешной аутентификации |
| `created_at` | TIMESTAMP | Время создания |
| `created_by` | VARCHAR | Имя пользователя, создавшего ключ |

### `api_key_allowed_projects`

| Поле | Описание |
|------|---------|
| `api_key_id` | FK → api_keys.id |
| `project_id` | UUID разрешённого проекта |

Пустое множество = без ограничений (интерпретируется в `ExternalRuntimeController`).

---

## Генерация токена

```java
ApiKeyService.generateToken():
  1. byte[] random = new byte[32];
     SecureRandom.nextBytes(random)
  2. String hexBody = HexFormat.of().formatHex(random)  // 64 символа
  3. String token = "hgd_" + hexBody                    // 68 символов всего
  4. String keyPrefix = hexBody.substring(0, 16)        // первые 16 символов
  5. String keyHash = BCrypt.hashpw(token, BCrypt.gensalt(12))
  // Хранить: key_prefix (открытый), key_hash (хеш)
  // Вернуть: token (показывается один раз), key_prefix (в ответе), key_hash (не в ответе)
```

---

## Фильтр аутентификации

```java
ApiKeyAuthFilter.doFilter(request):
  1. header = request.getHeader("Authorization")
  2. если не начинается с "ApiKey " → пропустить (следующий фильтр)
  3. token = header.substring(7)                         // длина "ApiKey "
  4. если не начинается с "hgd_" → 401
  5. keyPrefix = token.substring(4, 20)                  // символы 5–20 тела токена
  6. record = apiKeyRepository.findByKeyPrefix(keyPrefix)
  7. если не найден → 401
  8. если !record.isActive(now) → 401  (отозван ИЛИ истёк)
  9. если !BCrypt.checkpw(token, record.keyHash) → 401
  10. record.lastUsedAt = now  (асинхронное обновление, неблокирующее)
  11. principal = new ApiKeyPrincipal(record.id, record.allowedProjectIds)
  12. context.setAuthentication(principal with ROLE_API_KEY)
```

`isActive(now)`:
```java
revoked_at == null && expires_at > now
```

---

## Задание очистки

```java
@Scheduled(cron = "0 0 3 * * *")  // ежедневно в 03:00
ApiKeyCleanupJob.run():
  DELETE FROM api_keys
  WHERE revoked_at IS NOT NULL
    AND expires_at < now() - INTERVAL '30 days'
```

**Примечание:** Условие требует одновременно `revoked_at IS NOT NULL` И `expires_at < now() - 30 days`. Ключи, которые истекли, но не отозваны, сохраняются; администраторы должны явно отозвать их.

---

## Состояния жизненного цикла ключа

```
CREATED
  → ACTIVE      (revoked_at = null, expires_at > now)
  → EXPIRED     (expires_at <= now, revoked_at = null)
  → REVOKED     (revoked_at IS NOT NULL)
  → DELETED     (задание очистки: отозван + expires_at < now - 30d)
```

---

## Проектные решения

### Решение: Двухэтапный поиск — индекс по префиксу + bcrypt-верификация
**Выбор:** Хранить `key_prefix` (16 hex-символов) как уникальную индексированную колонку; использовать для начального поиска в БД, затем bcrypt-верифицировать полный токен.  
**Обоснование:** bcrypt намеренно медленный; перебор всех ключей для поиска совпадения — O(n) операций bcrypt. Использование префикса сужает кандидатов ровно до одной строки (O(1) поиск по индексу), затем одна bcrypt-верификация. Сам префикс не является секретом — злоумышленнику всё равно потребовались бы остальные 48 hex-символов.  
**Альтернативы:** Хранить быстрый хеш (SHA-256) для поиска и bcrypt для верификации — добавляет сложность; одного поиска по префиксу достаточно при гарантии уникальности.

### Решение: Префикс `hgd_` отличает API-ключи от токенов сессий
**Выбор:** Токены начинаются с `hgd_` и предъявляются со схемой аутентификации `ApiKey` (не `Bearer`).  
**Обоснование:** Фильтр должен быстро отличить аутентификацию по API-ключу от аутентификации по токену сессии без попыток запросов в БД не того типа. Схема в заголовке `Authorization` обеспечивает однозначную маршрутизацию.  
**Альтернативы:** Та же схема `Bearer` — отклонено, так как потребовало бы попытки bcrypt-верификации против токенов сессий или наоборот, создавая шум аутентификации.

### Решение: Отзыв + истечение + 30-дневная отсрочка перед удалением
**Выбор:** Очистка удаляет только ключи, удовлетворяющие условиям: отозван И истёк И истёк более 30 дней назад.  
**Обоснование:** Оператору может понадобиться проверить, какие ключи использовались недавно, даже после их отзыва. 30-дневная отсрочка сохраняет `last_used_at` для криминалистических целей. Отзыв всегда требует явного действия — истечение срока само по себе не удаляет ключ.  
**Альтернативы:** Удалять при отзыве — отклонено, так как уничтожает данные аудита. Удалять сразу при истечении — отклонено по той же причине.
