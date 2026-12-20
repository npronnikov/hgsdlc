# Single sign-on (OIDC/Keycloak)

Платформа поддерживает вход через внешний IdP по OpenID Connect (Authorization
Code + PKCE S256, public client — без клиентского секрета). Провайдер должен
отдавать endpoint'ы по схеме Keycloak: `{issuer}/protocol/openid-connect/{auth,token,logout}`
(Keycloak, совместимые сборки и прокси поверх них).

Режим входа определяется конфигурацией, без перечисления провайдеров в коде:

- `AUTH_OIDC_JWK_SET_URI` не задан — обычный локальный вход (login/password),
  поведение по умолчанию для локальной разработки и e2e;
- `AUTH_OIDC_JWK_SET_URI` задан — экран входа автоматически редиректит на IdP.
  Локальный вход при этом продолжает работать (смешанный режим).

Публичный `GET /api/auth/config` отдаёт фронтенду текущий режим, issuer и
client_id — по нему SPA решает, показывать форму или уходить на SSO.

При локальном входе платформа хранит SHA-256-хеш случайного токена сессии, а клиент продолжает использовать исходный bearer-токен. При обновлении с версии, хранившей токены локальных сессий в открытом виде, все прежние локальные сессии отзываются однократно. Для продолжения работы пользователю потребуется заново войти в систему. Пользователи, их пароли, роли и связи с IdP сохраняются. OIDC продолжает работать по существующему протоколу JWT.

## Переменные окружения backend

| Переменная | По умолчанию | Назначение |
|---|---|---|
| `AUTH_OIDC_JWK_SET_URI` | (пусто) | JWKS endpoint. **Единственный включатель SSO**: задан — OIDC активен. Тянется лениво, backend стартует без живого IdP |
| `AUTH_OIDC_ISSUER_URI` | (пусто) | Ожидаемый `iss` в токенах. Настоятельно рекомендуется задавать: без него подпись+`aud` проверяются, но `iss` — нет |
| `AUTH_OIDC_AUDIENCE` | `hgsdlc-backend` | Ожидаемое значение `aud`. См. ниже про audience-mapper в Keycloak — без него токены «из коробки» отклоняются |
| `AUTH_OIDC_CLIENT_ID` | `hgsdlc-frontend` | Public client_id SPA, попадает в `/api/auth/config` |
| `AUTH_OIDC_JIT_PROVISION_ENABLED` | `true` | Создавать пользователя при первом входе с неизвестной identity |

Дополнительные ключи (в `application.yml`, `auth.oidc.*`): `roles-claims`
(по умолчанию `realm_access.roles`), `role-map` (маппинг имён ролей IdP в
глобальные роли; пуст = прямое совпадение имён, без учёта регистра),
`ignored-role-patterns` (`offline_access`, `uma_authorization`,
`default-roles-*`), `clock-skew-seconds` (30), `max-token-lifetime-seconds`
(3600 — потолок `exp − iat`).

## Пример: Keycloak

Проверено на Keycloak 26 (`quay.io/keycloak/keycloak:26.0`, `start-dev`).
Далее: платформа на `http://localhost:5173`, Keycloak на `http://localhost:8180`,
realm — `hgsdlc`.

1. Запустите Keycloak и создайте realm `hgsdlc` (консоль администратора:
   `http://localhost:8180`, при `start-dev` — `KC_BOOTSTRAP_ADMIN_USERNAME/PASSWORD`).
2. В realm создайте client:
   - Client ID: `hgsdlc-frontend`, Type: **OpenID Connect**, **Public**
     (Client authentication выключен);
   - Standard flow: **включён** (Authorization Code Flow);
   - Valid redirect URIs: `http://localhost:5173/*` (SPA возвращает код на
     `{origin}{pathname}#/login/callback`; добавьте адреса всех деплоев
     фронтенда, включая префиксы reverse-proxy);
   - Web origins: адреса фронтенда;
   - Advanced → PKCE: **S256** (обязательно).
3. **Audience-mapper — обязательный шаг.** Access-токен Keycloak по умолчанию
   несёт `aud: ["account", ...]`, а backend ожидает `hgsdlc-backend` — без
   маппера каждый вход будет отклонён (401). Client scopes → dedicated scope
   клиента → Add mapper → Built-in → **Audience**: включите только
   `Add to access token`, в поле Include custom audience укажите
   `hgsdlc-backend`.
4. Создайте пользователя и выдайте ему realm-роль. Имена глобальных ролей
   платформы: `FLOW_CONFIGURATOR`, `ADMIN`. Роль попадает в токен через
   `realm_access.roles` и применяется при входе (перекрывает роль из БД,
   только если IdP прислал роли; служебные роли отфильтровываются). Отзыв всех
   ролей в IdP (в токене остаются только служебные) отзывает глобальную роль
   на входе — командная роль из БД сохраняется. Полное отсутствие ролевых
   клеймов (IdP без ролевого маппера) оставляет роль, назначенную в БД.
5. Подготовьте PostgreSQL и [локальное окружение standalone](local-installation.md#подготовить-окружение-backend). Загрузите его и задайте настройки OIDC перед запуском:

```bash
set -a
. "$HOME/.config/hgsdlc/standalone.dev.env"
set +a
export AUTH_OIDC_JWK_SET_URI='http://localhost:8180/realms/hgsdlc/protocol/openid-connect/certs'
export AUTH_OIDC_ISSUER_URI='http://localhost:8180/realms/hgsdlc'
cd backend && ./gradlew :standalone:bootRun
```

То же одним файлом — realm-импорт (шаги 1–4 целиком, mapper и пользователь
`tester/tester` с ролью `FLOW_CONFIGURATOR` внутри):

```json
{
  "realm": "hgsdlc",
  "enabled": true,
  "sslRequired": "none",
  "roles": { "realm": [ { "name": "FLOW_CONFIGURATOR" }, { "name": "ADMIN" } ] },
  "clients": [{
    "clientId": "hgsdlc-frontend",
    "publicClient": true,
    "standardFlowEnabled": true,
    "directAccessGrantsEnabled": true,
    "redirectUris": ["http://localhost:5173/*", "http://127.0.0.1:5173/*"],
    "webOrigins": ["+"],
    "attributes": { "pkce.code.challenge.method": "S256" },
    "protocolMappers": [{
      "name": "hgsdlc-backend-audience",
      "protocol": "openid-connect",
      "protocolMapper": "oidc-audience-mapper",
      "config": {
        "included.custom.audience": "hgsdlc-backend",
        "access.token.claim": "true",
        "id.token.claim": "false"
      }
    }]
  }],
  "users": [{
    "username": "tester",
    "enabled": true,
    "credentials": [{ "type": "password", "value": "tester", "temporary": false }],
    "realmRoles": ["FLOW_CONFIGURATOR", "default-roles-hgsdlc"]
  }]
}
```

## Docker Compose

`compose.prod.yml` прокидывает переменные из `.env.prod` в backend-контейнер:

```bash
# .env.prod
AUTH_OIDC_JWK_SET_URI=https://keycloak.example.com/realms/hgsdlc/protocol/openid-connect/certs
AUTH_OIDC_ISSUER_URI=https://keycloak.example.com/realms/hgsdlc
AUTH_OIDC_AUDIENCE=hgsdlc-backend
AUTH_OIDC_CLIENT_ID=hgsdlc-frontend
```

## Проверка

```bash
curl http://localhost:8080/api/auth/config
# {"status":"ok","data":{"enabled":true,"issuer":"http://localhost:8180/realms/hgsdlc","clientId":"hgsdlc-frontend"},...}
```

Откройте фронтенд: экран входа сам перенаправит на Keycloak; после входа
пользователь создаётся автоматически (JIT) с ролью из токена. Повторный вход
находит пользователя по связи `(issuer, subject)`.

## Особенности поведения

- **JWT stateless**: отзыв — максимум окно жизни токена (по умолчанию 1 час +
  30 c skew). Отключение пользователя закрывает вход немедленно (проверка на
  каждом запросе), сессии локального входа отзываются сразу.
- **JIT и коллизии имён**: при первом входе identity линкуется по
  `preferred_username` — если в платформе уже есть локальный пользователь с
  таким именем (например, `admin`), вход через IdP привяжется к нему. Домен
  имён IdP должен контролироваться, либо отключите JIT
  (`AUTH_OIDC_JIT_PROVISION_ENABLED=false`) и заведите связки заранее.
- Logout уходит на `end_session` IdP с `id_token_hint`; если id-токен истёк,
  Keycloak может показать экран подтверждения — это нормально.
- У backend нет OIDC-discovery на старте: указывайте `jwk-set-uri` (не
  `issuer-uri` провайдера) — приложение поднимается даже при недоступном IdP.

[Назад к установке](README.md)
