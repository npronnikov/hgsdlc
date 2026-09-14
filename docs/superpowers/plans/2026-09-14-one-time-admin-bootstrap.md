# One-Time Admin Bootstrap Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep deterministic seed users in local/test environments while creating exactly one customer-supplied administrator on the first self-hosted/on-prem production startup.

**Architecture:** Select one startup strategy through `auth.initialization.mode`: `seed`, `bootstrap`, or `none`. Production bootstrap uses a transactionally locked singleton database row, lazily reads a mounted password secret only for an empty fresh installation, and permanently records completion so restarts never reconcile users. Existing installations are adopted without creating another administrator.

**Tech Stack:** Java 21, Spring Boot 3.3, Spring Data JPA, Spring Security BCrypt, Liquibase, H2/PostgreSQL, JUnit 5, Mockito, Docker Compose.

---

## Execution preflight

> Post-review hardening: the production initializer is implemented as an early-phase
> `SmartLifecycle`, not an `ApplicationRunner`, so invalid bootstrap credentials fail context
> refresh before the embedded web server starts. Production Compose also forces the `prod`
> profile and `bootstrap` mode, and rollback rejects backend images that do not carry the
> safe-auth-initialization compatibility label.

At plan-writing time the shared worktree already contains unrelated uncommitted changes, including
changes to `SecurityConfig.java` and `application-test.yml`, which this plan also needs to edit.
Before Task 1, inspect `git status --short` and preserve or merge those changes deliberately. Do not
checkout, reset, overwrite, stage, or commit unrelated user work. If execution uses an isolated
worktree, first ensure the intended overlapping changes are committed into its base branch.

## File map

**Configuration and local fixtures**

- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/AuthInitializationMode.java`: typed mode enum.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/auth/AuthProperties.java`: safe `BOOTSTRAP` default, nested initialization config, empty seed default.
- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/AuthBootstrapProperties.java`: first-admin username and password-file path.
- Modify `backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java`: register both property classes.
- Modify `backend/src/main/resources/application.yml`: remove shared seed credentials and map bootstrap environment inputs.
- Create `backend/src/main/resources/application-local.yml`: development-only seed fixtures.
- Create `backend/src/main/resources/application-prod.yml`: explicit production bootstrap mode.
- Modify `backend/src/test/resources/application-test.yml`: explicit test seed mode.

**Shared user validation**

- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/UserAccountPolicy.java`: username, display-name, reserved-name, and password validation shared by REST creation and bootstrap.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/auth/UserManagementService.java`: delegate common credential rules to the policy.
- Create `backend/src/test/java/ru/hgd/sdlc/application/auth/UserAccountPolicyTest.java`: focused policy tests.

**Persistent bootstrap state**

- Create `backend/src/main/resources/db/changelog/102-auth-bootstrap.sql`: singleton bootstrap-state table and initial `PENDING` row.
- Modify `backend/src/main/resources/db/changelog/db.changelog-master.yaml`: include migration 102.
- Create `backend/src/main/java/ru/hgd/sdlc/domain/auth/AuthBootstrapStatus.java`: `PENDING`, `CREATED`, `ADOPTED_EXISTING`.
- Create `backend/src/main/java/ru/hgd/sdlc/domain/auth/AuthBootstrapState.java`: JPA entity and transition methods.
- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/AuthBootstrapStateRepository.java`: locking persistence port.
- Create `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateJpaRepository.java`: pessimistic-lock query.
- Create `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateRepositoryImpl.java`: persistence adapter.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/UserRepository.java`: add `existsAny()`.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/UserRepositoryImpl.java`: implement `existsAny()`.
- Modify `backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java`: wire the new adapter.
- Create `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateRepositoryTest.java`: migration/mapping/locking test.

**Bootstrap orchestration**

- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapService.java`: transactional state machine and user creation.
- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/PasswordSecretReader.java`: narrowly scoped UTF-8 secret reader.
- Create `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrap.java`: conditional `ApplicationRunner`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/SeedUserInitializer.java`: run only in `seed` mode.
- Create focused unit tests plus `InitialAdminBootstrapIntegrationTest`,
  `InitialAdminBootstrapConcurrencyTest`, `InitialAdminBootstrapMissingCredentialsIntegrationTest`,
  `LocalSeedProfileIntegrationTest`, and `TestSeedProfileIntegrationTest` under
  `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/`.

**Packaging and documentation**

- Modify `.gitignore`: allow a committed `deploy/.env.prod.example`.
- Create `deploy/.env.prod.example`: non-secret production variables plus paths to operator-owned secrets.
- Create `deploy/compose.bootstrap.yml`: first-start-only secret mount and bootstrap environment.
- Create `deploy/bootstrap.sh`: run once with the override, then recreate backend without the secret.
- Modify `deploy/deploy.sh`: accept an optional Compose override without changing normal upgrades.
- Modify `README.md`, `docs/onboarding/installation.md`, and `deploy/INSTALL-PROD-VM.md`: distinguish local seed login from first production bootstrap.
- Modify `backend/src/main/resources/release-notes/app-release-notes.md`: record the production security change.

### Task 1: Introduce explicit initialization modes and move seed fixtures to profiles

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/AuthInitializationMode.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/AuthBootstrapProperties.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/auth/AuthProperties.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java`
- Modify: `backend/src/main/resources/application.yml`
- Create: `backend/src/main/resources/application-local.yml`
- Create: `backend/src/main/resources/application-prod.yml`
- Modify: `backend/src/test/resources/application-test.yml`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/AuthPropertiesTest.java`

- [ ] **Step 1: Write the failing configuration-default test**

```java
package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthPropertiesTest {
    @Test
    void defaultsToBootstrapWithoutSeedUsers() {
        AuthProperties properties = new AuthProperties();

        assertEquals(AuthInitializationMode.BOOTSTRAP, properties.getInitialization().getMode());
        assertTrue(properties.getSeedUsers().isEmpty());
    }

    @Test
    void rejectsUnknownInitializationMode() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertyConfig.class)
                .withPropertyValues("auth.initialization.mode=unknown")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthProperties.class)
    static class PropertyConfig {
    }
}
```

- [ ] **Step 2: Run the test and confirm the new API is absent**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.AuthPropertiesTest"`

Expected: `compileTestJava` fails because `AuthInitializationMode` and `getInitialization()` do not exist.

- [ ] **Step 3: Add the typed configuration model**

```java
// AuthInitializationMode.java
package ru.hgd.sdlc.application.auth;

public enum AuthInitializationMode {
    SEED,
    BOOTSTRAP,
    NONE
}
```

Annotate `AuthProperties` with `@Validated`, then update its relevant fields exactly:

```java
private long sessionTtlSeconds = 86400;
@Valid
private Initialization initialization = new Initialization();
private List<SeedUser> seedUsers = new ArrayList<>();

public Initialization getInitialization() {
    return initialization;
}

public void setInitialization(Initialization initialization) {
    this.initialization = initialization == null ? new Initialization() : initialization;
}

public static class Initialization {
    @NotNull
    private AuthInitializationMode mode = AuthInitializationMode.BOOTSTRAP;

    public AuthInitializationMode getMode() {
        return mode;
    }

    public void setMode(AuthInitializationMode mode) {
        this.mode = mode;
    }
}
```

Import `jakarta.validation.Valid`, `jakarta.validation.constraints.NotNull`, and
`org.springframework.validation.annotation.Validated`. Validation plus enum binding makes an
explicit blank or unknown mode a startup configuration error.

Delete `defaultSeedUsers()` and `seedUser(...)`. Keep the existing defensive `setSeedUsers` copy.

Create the bootstrap property holder:

```java
package ru.hgd.sdlc.application.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "auth.bootstrap")
public class AuthBootstrapProperties {
    private String username;
    private Path passwordFile;

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public Path getPasswordFile() {
        return passwordFile;
    }

    public void setPasswordFile(Path passwordFile) {
        this.passwordFile = passwordFile;
    }
}
```

Register it alongside `AuthProperties`:

```java
@EnableConfigurationProperties({AuthProperties.class, AuthBootstrapProperties.class})
```

- [ ] **Step 4: Split base, local, production, and test YAML**

Replace the base `auth.seed-users` block with:

```yaml
auth:
  session-ttl-seconds: 86400
  initialization:
    mode: bootstrap
  bootstrap:
    username: ${INITIAL_ADMIN_USERNAME:}
    password-file: ${INITIAL_ADMIN_PASSWORD_FILE:}
```

Create `application-local.yml`:

```yaml
auth:
  initialization:
    mode: seed
  seed-users:
    - username: admin
      display-name: Admin
      password: admin
      global-role: ADMIN
    - username: flow_configurator
      display-name: Flow Configurator
      password: admin
      global-role: FLOW_CONFIGURATOR
    - username: product_owner
      display-name: Product Owner
      password: admin
      team-role: PRODUCT_OWNER
    - username: team_member
      display-name: Team Member
      password: admin
      team-role: TEAM_MEMBER
```

Create `application-prod.yml`:

```yaml
auth:
  initialization:
    mode: bootstrap
```

Update the existing `auth` mapping in `application-test.yml` to begin exactly like this, retaining
its current `test` and `admin` entries below `seed-users`:

```yaml
auth:
  initialization:
    mode: seed
  seed-users:
```

- [ ] **Step 5: Run the focused test**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.AuthPropertiesTest"`

Expected: `BUILD SUCCESSFUL`, one passing test.

- [ ] **Step 6: Commit the configuration boundary**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/auth/AuthInitializationMode.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/AuthBootstrapProperties.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/AuthProperties.java \
  backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java \
  backend/src/main/resources/application.yml \
  backend/src/main/resources/application-local.yml \
  backend/src/main/resources/application-prod.yml \
  backend/src/test/resources/application-test.yml \
  backend/src/test/java/ru/hgd/sdlc/application/auth/AuthPropertiesTest.java
git commit -m "feat(auth): separate user initialization modes"
```

### Task 2: Share credential validation between REST creation and bootstrap

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/UserAccountPolicy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/auth/UserManagementService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/UserAccountPolicyTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/auth/UserManagementControllerTest.java`

- [ ] **Step 1: Write failing focused policy tests**

```java
package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserAccountPolicyTest {
    private final UserAccountPolicy policy = new UserAccountPolicy();

    @Test
    void normalizesUsername() {
        assertEquals("owner", policy.normalizeUsername("  OwNeR  "));
    }

    @Test
    void rejectsReservedBenchmarkUsername() {
        assertThrows(ValidationException.class,
                () -> policy.normalizeUsername("benchmark-system"));
    }

    @Test
    void rejectsShortPassword() {
        ValidationException error = assertThrows(ValidationException.class,
                () -> policy.validatePassword("short"));
        assertEquals("Password must be at least 6 characters", error.getMessage());
    }

    @Test
    void requiresDisplayName() {
        assertThrows(ValidationException.class, () -> policy.normalizeDisplayName("  "));
        assertEquals("Owner", policy.normalizeDisplayName("  Owner  "));
    }
}
```

- [ ] **Step 2: Run the tests and confirm the class is absent**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.UserAccountPolicyTest"`

Expected: `compileTestJava` fails with `cannot find symbol: UserAccountPolicy`.

- [ ] **Step 3: Implement the policy**

```java
package ru.hgd.sdlc.application.auth;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Locale;

@Component
public class UserAccountPolicy {
    public String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ValidationException("Username is required");
        }
        String normalized = username.trim().toLowerCase(Locale.ROOT);
        if (BenchGatePolicyService.SYSTEM_USERNAME.equals(normalized)) {
            throw new ValidationException(
                    "Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
        return normalized;
    }

    public String normalizeDisplayName(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            throw new ValidationException("Display name is required");
        }
        return displayName.trim();
    }

    public void validatePassword(String password) {
        if (password == null || password.isBlank()) {
            throw new ValidationException("Password is required");
        }
        if (password.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }
    }
}
```

- [ ] **Step 4: Refactor `UserManagementService.createUser` to use the policy**

Add `UserAccountPolicy` to the constructor and replace its inline credential validation with:

```java
String normalizedUsername = userAccountPolicy.normalizeUsername(command.username());
String displayName = userAccountPolicy.normalizeDisplayName(command.displayName());
String password = command.password();
userAccountPolicy.validatePassword(password);

if (userRepository.findByUsername(normalizedUsername).isPresent()) {
    throw new ConflictException("Username '" + normalizedUsername + "' is already taken");
}
```

Use `displayName` directly in the builder. Refactor `changePassword` to call
`userAccountPolicy.validatePassword(newPassword)` and remove its duplicate checks. Do not route
`SeedUserInitializer` through this policy: the development password `admin` is intentionally a
five-character fixture and must remain confined to `seed` mode.

- [ ] **Step 5: Run the policy and existing controller tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.UserAccountPolicyTest" --tests "ru.hgd.sdlc.auth.UserManagementControllerTest"`

Expected: `BUILD SUCCESSFUL`; existing REST validation and user creation behavior remain green.

- [ ] **Step 6: Commit the shared policy**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/auth/UserAccountPolicy.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/UserManagementService.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/UserAccountPolicyTest.java
git commit -m "refactor(auth): share account credential policy"
```

### Task 3: Persist and lock one-time bootstrap state

**Files:**

- Create: `backend/src/main/resources/db/changelog/102-auth-bootstrap.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/auth/AuthBootstrapStatus.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/auth/AuthBootstrapState.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/AuthBootstrapStateRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/UserRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/UserRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateRepositoryTest.java`

- [ ] **Step 1: Write the failing migration/repository integration test**

```java
package ru.hgd.sdlc.adapters.persistence.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = {
                "auth.initialization.mode=none",
                "spring.datasource.url=jdbc:h2:mem:auth_bootstrap_state_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
        })
@ActiveProfiles("test")
@DirtiesContext
class AuthBootstrapStateRepositoryTest {
    @Autowired
    private AuthBootstrapStateRepository repository;

    @Test
    @Transactional
    void migrationCreatesLockablePendingSingleton() {
        var state = repository.lockSingleton().orElseThrow();

        assertEquals(AuthBootstrapStatus.PENDING, state.getStatus());
        assertFalse(state.isComplete());
    }
}
```

- [ ] **Step 2: Run the test and confirm persistence types are missing**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateRepositoryTest"`

Expected: compilation fails because the state repository and status enum do not exist.

- [ ] **Step 3: Add Liquibase migration 102**

```sql
-- liquibase formatted sql

-- changeset auth:102-auth-bootstrap
create table auth_bootstrap_state (
    id smallint primary key,
    status varchar(32) not null,
    completed_at timestamp with time zone,
    admin_user_id uuid references users(id) on delete set null,
    constraint ck_auth_bootstrap_singleton check (id = 1),
    constraint ck_auth_bootstrap_status check (status in ('PENDING', 'CREATED', 'ADOPTED_EXISTING'))
);

insert into auth_bootstrap_state (id, status, completed_at, admin_user_id)
values (1, 'PENDING', null, null);
```

Append to `db.changelog-master.yaml`:

```yaml
  - include:
      file: db/changelog/102-auth-bootstrap.sql
```

- [ ] **Step 4: Add the state model and locking port**

```java
// AuthBootstrapStatus.java
package ru.hgd.sdlc.domain.auth;

public enum AuthBootstrapStatus {
    PENDING,
    CREATED,
    ADOPTED_EXISTING
}
```

```java
// AuthBootstrapState.java
package ru.hgd.sdlc.domain.auth;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "auth_bootstrap_state")
public class AuthBootstrapState {
    public static final short SINGLETON_ID = 1;

    @Id
    private short id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private AuthBootstrapStatus status;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "admin_user_id")
    private UUID adminUserId;

    public boolean isComplete() {
        return status == AuthBootstrapStatus.CREATED
                || status == AuthBootstrapStatus.ADOPTED_EXISTING;
    }

    public void markCreated(UUID userId, Instant completedAt) {
        this.status = AuthBootstrapStatus.CREATED;
        this.adminUserId = userId;
        this.completedAt = completedAt;
    }

    public void markAdoptedExisting(Instant completedAt) {
        this.status = AuthBootstrapStatus.ADOPTED_EXISTING;
        this.adminUserId = null;
        this.completedAt = completedAt;
    }
}
```

```java
// AuthBootstrapStateRepository.java
package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.AuthBootstrapState;

import java.util.Optional;

public interface AuthBootstrapStateRepository {
    Optional<AuthBootstrapState> lockSingleton();
    AuthBootstrapState save(AuthBootstrapState state);
}
```

- [ ] **Step 5: Implement the JPA adapter and user-existence query**

```java
// AuthBootstrapStateJpaRepository.java
package ru.hgd.sdlc.adapters.persistence.auth;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;

import java.util.Optional;

public interface AuthBootstrapStateJpaRepository extends JpaRepository<AuthBootstrapState, Short> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select state from AuthBootstrapState state where state.id = 1")
    Optional<AuthBootstrapState> findSingletonForUpdate();
}
```

```java
// AuthBootstrapStateRepositoryImpl.java
package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;

import java.util.Optional;

@Transactional
public class AuthBootstrapStateRepositoryImpl implements AuthBootstrapStateRepository {
    private final AuthBootstrapStateJpaRepository repository;

    public AuthBootstrapStateRepositoryImpl(AuthBootstrapStateJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<AuthBootstrapState> lockSingleton() {
        return repository.findSingletonForUpdate();
    }

    @Override
    public AuthBootstrapState save(AuthBootstrapState state) {
        return repository.save(state);
    }
}
```

Add `boolean existsAny();` to `UserRepository` and implement it as `return repository.count() > 0;`.
Register `AuthBootstrapStateRepository` in `PersistenceAdaptersConfig` using the same explicit
bean pattern as `UserRepository`.

- [ ] **Step 6: Run migration/repository and context tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateRepositoryTest" --tests "ru.hgd.sdlc.ContextLoadsTest"`

Expected: `BUILD SUCCESSFUL`; Hibernate validation accepts the new table in H2.

- [ ] **Step 7: Commit persistent bootstrap state**

```bash
git add backend/src/main/resources/db/changelog/102-auth-bootstrap.sql \
  backend/src/main/resources/db/changelog/db.changelog-master.yaml \
  backend/src/main/java/ru/hgd/sdlc/domain/auth/AuthBootstrapStatus.java \
  backend/src/main/java/ru/hgd/sdlc/domain/auth/AuthBootstrapState.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/AuthBootstrapStateRepository.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateJpaRepository.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateRepositoryImpl.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/port/out/UserRepository.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/persistence/auth/UserRepositoryImpl.java \
  backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java \
  backend/src/test/java/ru/hgd/sdlc/adapters/persistence/auth/AuthBootstrapStateRepositoryTest.java
git commit -m "feat(auth): persist bootstrap completion state"
```

### Task 4: Implement the transactional bootstrap state machine

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapServiceTest.java`

- [ ] **Step 1: Write failing state-machine unit tests**

Build the test with Mockito mocks for `AuthBootstrapStateRepository`, `UserRepository`,
`PasswordEncoder`, and `UserAccountPolicy`. Include these five exact cases:

```java
@Test
void completedStateDoesNotReadSecretOrTouchUsers() {
    state.setStatus(AuthBootstrapStatus.CREATED);
    when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
    Supplier<String> secret = mock(Supplier.class);

    service.bootstrap(null, secret);

    verifyNoInteractions(secret, userRepository, passwordEncoder, userAccountPolicy);
}

@Test
void existingInstallationIsAdoptedWithoutReadingSecret() {
    when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
    when(userRepository.existsAny()).thenReturn(true);
    Supplier<String> secret = mock(Supplier.class);

    service.bootstrap(null, secret);

    assertEquals(AuthBootstrapStatus.ADOPTED_EXISTING, state.getStatus());
    verifyNoInteractions(secret, passwordEncoder, userAccountPolicy);
    verify(stateRepository).save(state);
}

@Test
void emptyInstallationCreatesOneGlobalAdmin() {
    when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
    when(userRepository.existsAny()).thenReturn(false);
    when(userAccountPolicy.normalizeUsername(" Owner ")).thenReturn("owner");
    when(passwordEncoder.encode("customer-secret")).thenReturn("hash");
    when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

    service.bootstrap(" Owner ", () -> "customer-secret");

    ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
    verify(userRepository).save(captor.capture());
    assertEquals(GlobalRole.ADMIN, captor.getValue().getGlobalRole());
    assertEquals(Role.ADMIN, captor.getValue().getRole());
    assertEquals(Set.of(Role.ADMIN), captor.getValue().getRoles());
    assertEquals("hash", captor.getValue().getPasswordHash());
    assertEquals(AuthBootstrapStatus.CREATED, state.getStatus());
}

@Test
void failedSecretReadLeavesPendingStateUnsaved() {
    when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
    when(userRepository.existsAny()).thenReturn(false);

    assertThrows(IllegalStateException.class,
            () -> service.bootstrap("owner", () -> { throw new IllegalStateException("secret unavailable"); }));

    assertEquals(AuthBootstrapStatus.PENDING, state.getStatus());
    verify(stateRepository, never()).save(any());
    verify(userRepository, never()).save(any());
}

@Test
void successfulBootstrapNeverLogsPassword(CapturedOutput output) {
    when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
    when(userRepository.existsAny()).thenReturn(false);
    when(userAccountPolicy.normalizeUsername("owner")).thenReturn("owner");
    when(passwordEncoder.encode("customer-secret")).thenReturn("hash");
    when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

    service.bootstrap("owner", () -> "customer-secret");

    assertThat(output).doesNotContain("customer-secret");
}
```

Initialize `state` as ID `1`, status `PENDING`, instantiate the service in `@BeforeEach`, and
annotate the class with
`@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})`. Import `CapturedOutput` and
`OutputCaptureExtension` from `org.springframework.boot.test.system` plus AssertJ's `assertThat`.

- [ ] **Step 2: Run the test and confirm the service is absent**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrapServiceTest"`

Expected: `compileTestJava` fails with `cannot find symbol: InitialAdminBootstrapService`.

- [ ] **Step 3: Implement the minimal transactional service**

```java
package ru.hgd.sdlc.application.auth.initialize;

import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@Slf4j
public class InitialAdminBootstrapService {
    private final AuthBootstrapStateRepository stateRepository;
    private final UserRepository userRepository;
    private final UserAccountPolicy userAccountPolicy;
    private final PasswordEncoder passwordEncoder;

    public InitialAdminBootstrapService(
            AuthBootstrapStateRepository stateRepository,
            UserRepository userRepository,
            UserAccountPolicy userAccountPolicy,
            PasswordEncoder passwordEncoder
    ) {
        this.stateRepository = stateRepository;
        this.userRepository = userRepository;
        this.userAccountPolicy = userAccountPolicy;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public void bootstrap(String rawUsername, Supplier<String> passwordSupplier) {
        var state = stateRepository.lockSingleton()
                .orElseThrow(() -> new IllegalStateException("Auth bootstrap state is missing"));
        if (state.isComplete()) {
            log.info("Auth bootstrap already completed: status={}", state.getStatus());
            return;
        }
        Instant now = Instant.now();
        if (userRepository.existsAny()) {
            state.markAdoptedExisting(now);
            stateRepository.save(state);
            log.info("Auth bootstrap adopted an existing installation");
            return;
        }

        String username = userAccountPolicy.normalizeUsername(rawUsername);
        String password = passwordSupplier.get();
        userAccountPolicy.validatePassword(password);
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .globalRole(GlobalRole.ADMIN)
                .teamRole(null)
                .teamId(null)
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash(passwordEncoder.encode(password))
                .enabled(true)
                .createdAt(now)
                .build();
        userRepository.save(admin);
        state.markCreated(admin.getId(), now);
        stateRepository.save(state);
        log.info("Created initial administrator: username={}", username);
    }
}
```

Do not catch persistence or validation exceptions. The `@Transactional` boundary must roll back
both user creation and state transition.

- [ ] **Step 4: Run the state-machine tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrapServiceTest"`

Expected: `BUILD SUCCESSFUL`, all state-machine branches pass and captured output contains no password.

- [ ] **Step 5: Commit the state machine**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapService.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapServiceTest.java
git commit -m "feat(auth): add initial admin bootstrap state machine"
```

### Task 5: Read the secret lazily and activate exactly one initializer

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/PasswordSecretReader.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/SeedUserInitializer.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/PasswordSecretReaderTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/AuthInitializerConditionTest.java`

- [ ] **Step 1: Write failing secret-reader tests**

```java
package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PasswordSecretReaderTest {
    @TempDir
    Path tempDir;

    private final PasswordSecretReader reader = new PasswordSecretReader();

    @Test
    void readsUtf8SecretAndRemovesOneLineEnding() throws Exception {
        Path file = tempDir.resolve("password");
        Files.writeString(file, "customer-secret\r\n");

        assertEquals("customer-secret", reader.read(file));
    }

    @Test
    void preservesIntentionalSpaces() throws Exception {
        Path file = tempDir.resolve("password");
        Files.writeString(file, " customer-secret ");

        assertEquals(" customer-secret ", reader.read(file));
    }

    @Test
    void rejectsMissingAndEmptyFilesWithoutEchoingContent() throws Exception {
        Path empty = tempDir.resolve("empty");
        Files.writeString(empty, "\n");

        assertThrows(IllegalStateException.class, () -> reader.read(tempDir.resolve("missing")));
        assertThrows(IllegalStateException.class, () -> reader.read(empty));
    }
}
```

- [ ] **Step 2: Run the reader test and confirm it fails to compile**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.initialize.PasswordSecretReaderTest"`

Expected: compilation fails because `PasswordSecretReader` is absent.

- [ ] **Step 3: Implement the reader without trimming password spaces**

```java
package ru.hgd.sdlc.application.auth.initialize;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
public class PasswordSecretReader {
    public String read(Path path) {
        if (path == null) {
            throw new IllegalStateException("INITIAL_ADMIN_PASSWORD_FILE is required");
        }
        try {
            String value = Files.readString(path, StandardCharsets.UTF_8);
            if (value.endsWith("\r\n")) {
                value = value.substring(0, value.length() - 2);
            } else if (value.endsWith("\n")) {
                value = value.substring(0, value.length() - 1);
            }
            if (value.isEmpty()) {
                throw new IllegalStateException("Initial admin password secret is empty");
            }
            return value;
        } catch (IOException error) {
            throw new IllegalStateException("Initial admin password secret is unavailable", error);
        }
    }
}
```

- [ ] **Step 4: Add conditional runners**

Annotate `SeedUserInitializer`:

```java
@Component
@ConditionalOnProperty(prefix = "auth.initialization", name = "mode", havingValue = "seed")
@Slf4j
public class SeedUserInitializer implements ApplicationRunner {
```

Create the production runner:

```java
package ru.hgd.sdlc.application.auth.initialize;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;

@Component
@ConditionalOnProperty(
        prefix = "auth.initialization",
        name = "mode",
        havingValue = "bootstrap",
        matchIfMissing = true)
public class InitialAdminBootstrap implements ApplicationRunner {
    private final InitialAdminBootstrapService service;
    private final AuthBootstrapProperties properties;
    private final PasswordSecretReader secretReader;

    public InitialAdminBootstrap(
            InitialAdminBootstrapService service,
            AuthBootstrapProperties properties,
            PasswordSecretReader secretReader
    ) {
        this.service = service;
        this.properties = properties;
        this.secretReader = secretReader;
    }

    @Override
    public void run(ApplicationArguments args) {
        service.bootstrap(
                properties.getUsername(),
                () -> secretReader.read(properties.getPasswordFile()));
    }
}
```

- [ ] **Step 5: Test conditional bean selection with `ApplicationContextRunner`**

In `AuthInitializerConditionTest`, create a small context that registers mocked constructor
dependencies and the two initializer classes. Assert:

```java
runner.withPropertyValues("auth.initialization.mode=seed").run(context -> {
    assertTrue(context.containsBean("seedUserInitializer"));
    assertFalse(context.containsBean("initialAdminBootstrap"));
});

runner.withPropertyValues("auth.initialization.mode=bootstrap").run(context -> {
    assertFalse(context.containsBean("seedUserInitializer"));
    assertTrue(context.containsBean("initialAdminBootstrap"));
});

runner.withPropertyValues("auth.initialization.mode=none").run(context -> {
    assertFalse(context.containsBean("seedUserInitializer"));
    assertFalse(context.containsBean("initialAdminBootstrap"));
});
```

Use `withBean(...)` for `UserRepository`, `PasswordEncoder`, `AuthProperties`, `TeamRepository`,
`InitialAdminBootstrapService`, `AuthBootstrapProperties`, and `PasswordSecretReader`; use
`withUserConfiguration(SeedUserInitializer.class, InitialAdminBootstrap.class)` for candidates.

- [ ] **Step 6: Run reader, condition, and legacy seed tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.initialize.PasswordSecretReaderTest" --tests "ru.hgd.sdlc.application.auth.initialize.AuthInitializerConditionTest" --tests "ru.hgd.sdlc.application.auth.initialize.SeedUserInitializerTest"`

Expected: `BUILD SUCCESSFUL`; `none` has no initializer and the existing password-preservation test remains green.

- [ ] **Step 7: Commit startup selection and secret handling**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/PasswordSecretReader.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrap.java \
  backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/SeedUserInitializer.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/PasswordSecretReaderTest.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/AuthInitializerConditionTest.java
git commit -m "feat(auth): select seed or bootstrap startup"
```

### Task 6: Prove first start, upgrades, restarts, and concurrency against the database

**Files:**

- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapIntegrationTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapConcurrencyTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapMissingCredentialsIntegrationTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/LocalSeedProfileIntegrationTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/TestSeedProfileIntegrationTest.java`

- [ ] **Step 1: Add a real first-start integration test**

Use `@SpringBootTest`, `@ActiveProfiles("test")`, a unique H2 URL, and
`@DynamicPropertySource` backed by a static temporary file containing `customer-secret`.
Override `auth.initialization.mode=bootstrap` and `auth.bootstrap.username=First_Admin`.
Assert after context startup:

```java
User admin = userRepository.findByUsername("first_admin").orElseThrow();
assertEquals(GlobalRole.ADMIN, admin.getGlobalRole());
assertTrue(admin.isEnabled());
assertTrue(passwordEncoder.matches("customer-secret", admin.getPasswordHash()));
assertEquals(AuthBootstrapStatus.CREATED,
        stateJpaRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus());
```

Then disable the user, replace its password hash, save it, call `initialAdminBootstrap.run(...)`
again, and assert both values are unchanged. Delete the user, invoke the runner again, and assert
`userRepository.findByUsername("first_admin")` stays empty. This single test proves repeat starts
do not update, reactivate, or recreate users.

- [ ] **Step 2: Run the first-start integration test**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrapIntegrationTest"`

Expected: `BUILD SUCCESSFUL`; exactly one bootstrap administrator is created.

- [ ] **Step 3: Add adoption and concurrency integration tests**

For adoption, start a unique H2 context in `none` mode, insert an existing admin, invoke
`InitialAdminBootstrapService.bootstrap(null, throwingSupplier)`, and assert status
`ADOPTED_EXISTING` without invoking the supplier.

For concurrency, reset the unique test DB to one `PENDING` state and no users, then call the
Spring-proxied service from two executor threads:

```java
var start = new CountDownLatch(1);
Callable<Void> call = () -> {
    start.await();
    service.bootstrap("owner", () -> "customer-secret");
    return null;
};
Future<Void> first = executor.submit(call);
Future<Void> second = executor.submit(call);
start.countDown();
first.get(10, TimeUnit.SECONDS);
second.get(10, TimeUnit.SECONDS);

assertEquals(1L, userJpaRepository.count());
assertEquals(AuthBootstrapStatus.CREATED,
        stateJpaRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus());
```

Use `try/finally` to shut down the executor. Keep each integration class on its own named H2
database so it cannot contaminate the cached `application-test.yml` contexts.

Also add `InitialAdminBootstrapMissingCredentialsIntegrationTest` with a unique H2 database,
`@ActiveProfiles("test")`, and inline `auth.initialization.mode=none`. Autowire the service and
reader, construct an empty `AuthBootstrapProperties`, and execute the same runner used at startup:

```java
AuthBootstrapProperties properties = new AuthBootstrapProperties();
InitialAdminBootstrap runner = new InitialAdminBootstrap(service, properties, secretReader);

ValidationException error = assertThrows(
        ValidationException.class,
        () -> runner.run(new DefaultApplicationArguments()));

assertEquals("Username is required", error.getMessage());
assertEquals(AuthBootstrapStatus.PENDING,
        stateJpaRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus());
assertEquals(0L, userJpaRepository.count());
```

The condition test from Task 5 proves this runner is active in bootstrap mode; this integration
test proves its exception escapes and leaves a fresh database unavailable and unchanged.

- [ ] **Step 4: Add local/test profile fixture tests**

Create two separate Spring test classes with unique H2 URLs.
`LocalSeedProfileIntegrationTest` uses `@ActiveProfiles("local")` and contains:

```java
assertEquals(
        Set.of("admin", "flow_configurator", "product_owner", "team_member"),
        userRepository.findAllByOrderByCreatedAtAsc().stream()
                .map(User::getUsername)
                .collect(Collectors.toSet()));
```

`TestSeedProfileIntegrationTest` uses `@ActiveProfiles("test")` and contains:

```java
assertEquals(
        Set.of("admin", "test"),
        userRepository.findAllByOrderByCreatedAtAsc().stream()
                .map(User::getUsername)
                .collect(Collectors.toSet()));
```

Use `auth.initialization.mode=seed` only through the selected profile, not as an inline property;
this proves the profile files themselves select seed mode.

- [ ] **Step 5: Run the complete auth initialization test group**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.auth.initialize.*" --tests "ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateRepositoryTest"`

Expected: `BUILD SUCCESSFUL`; bootstrap, adoption, concurrency, local seed, and test seed cases pass.

- [ ] **Step 6: Commit database-backed acceptance coverage**

```bash
git add backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapIntegrationTest.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapConcurrencyTest.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/InitialAdminBootstrapMissingCredentialsIntegrationTest.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/LocalSeedProfileIntegrationTest.java \
  backend/src/test/java/ru/hgd/sdlc/application/auth/initialize/TestSeedProfileIntegrationTest.java
git commit -m "test(auth): cover bootstrap lifecycle"
```

### Task 7: Add the first-install Compose path and update operator documentation

**Files:**

- Modify: `.gitignore`
- Create: `deploy/.env.prod.example`
- Create: `deploy/compose.bootstrap.yml`
- Create: `deploy/bootstrap.sh`
- Modify: `deploy/deploy.sh`
- Modify: `README.md`
- Modify: `docs/onboarding/installation.md`
- Modify: `deploy/INSTALL-PROD-VM.md`
- Modify: `backend/src/main/resources/release-notes/app-release-notes.md`

- [ ] **Step 1: Make normal deploy accept one optional Compose override**

After resolving `ENV_FILE`, add:

```bash
OVERRIDE_FILE="${2:-}"
COMPOSE_ARGS=(--env-file "${ENV_FILE}" -f "${COMPOSE_FILE}")
if [ -n "${OVERRIDE_FILE}" ]; then
  if [ ! -f "${OVERRIDE_FILE}" ]; then
    echo "ERROR: compose override not found: ${OVERRIDE_FILE}" >&2
    exit 1
  fi
  COMPOSE_ARGS+=(-f "${OVERRIDE_FILE}")
fi

compose() {
  docker compose "${COMPOSE_ARGS[@]}" "$@"
}
```

Remove the old scalar-argument `compose()` implementation. Normal `./deploy.sh ./.env.prod`
continues to use only `compose.prod.yml`.

- [ ] **Step 2: Add the first-run-only Compose override and wrapper**

Create `compose.bootstrap.yml`:

```yaml
services:
  backend:
    environment:
      INITIAL_ADMIN_USERNAME: ${INITIAL_ADMIN_USERNAME}
      INITIAL_ADMIN_PASSWORD_FILE: /run/secrets/initial_admin_password
    secrets:
      - initial_admin_password

secrets:
  initial_admin_password:
    file: ${INITIAL_ADMIN_PASSWORD_FILE}
```

Create `bootstrap.sh`:

```bash
#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="${1:-${SCRIPT_DIR}/.env.prod}"

echo "==> First start with the initial-admin secret mounted"
"${SCRIPT_DIR}/deploy.sh" "${ENV_FILE}" "${SCRIPT_DIR}/compose.bootstrap.yml"

echo "==> Recreate services without the bootstrap secret"
"${SCRIPT_DIR}/deploy.sh" "${ENV_FILE}"

echo "Initial administrator bootstrap completed; the password secret file can now be removed."
```

Mark it executable. The second deploy is intentional: it removes the first-run-only secret and
environment from the recreated backend container. Existing installations and all later upgrades
continue to use `deploy.sh` and need no bootstrap secret.

- [ ] **Step 3: Add a safe example environment file**

Add `!deploy/.env.prod.example` to `.gitignore`, then create the file without real secrets:

```dotenv
COMPOSE_PROJECT_NAME=hgsdlc
POSTGRES_VERSION=16-alpine
POSTGRES_USER=hgsdlc
POSTGRES_PASSWORD=REPLACE_WITH_STRONG_DATABASE_PASSWORD
POSTGRES_DB=hgsdlc
POSTGRES_PORT=5432
BACKEND_IMAGE_REPO=ghcr.io/your-org/hgsdlc-backend
BACKEND_TAG=latest
FRONTEND_IMAGE_REPO=ghcr.io/your-org/hgsdlc-frontend
FRONTEND_TAG=latest
BACKEND_PORT=8080
FRONTEND_PORT=80
QWEN_SETTINGS_FILE=/opt/hgsdlc/secrets/qwen-settings.json
WORKSPACE_HOST_PATH=/opt/hgsdlc/workspace
INITIAL_ADMIN_USERNAME=admin
INITIAL_ADMIN_PASSWORD_FILE=/opt/hgsdlc/secrets/initial-admin-password
```

The example value is an intentionally conspicuous sentinel. Documentation must tell operators to
replace it with a strong database password before deployment.

- [ ] **Step 4: Validate shell and merged Compose syntax**

Run:

```bash
bash -n deploy/deploy.sh deploy/bootstrap.sh
INITIAL_ADMIN_PASSWORD_FILE="$PWD/deploy/INSTALL-PROD-VM.md" \
docker compose --env-file deploy/.env.prod.example \
  -f deploy/compose.prod.yml \
  -f deploy/compose.bootstrap.yml \
  config --quiet
```

Expected: both commands exit `0`. The existing Markdown file is supplied only so Compose can
validate the secret source; neither a container nor the application reads it.

- [ ] **Step 5: Update local and production instructions**

Make these statements explicit in all three documents:

```text
Local development:
- `./gradlew bootRun` activates `local` automatically and creates development seed users.
- When explicitly selecting PostgreSQL, use `SPRING_PROFILES_ACTIVE=local,postgres`.
- `admin / admin` is a local/test fixture and must never be used in production.

First production installation:
1. Set `INITIAL_ADMIN_USERNAME` in `.env.prod`.
2. Create `/opt/hgsdlc/secrets/initial-admin-password` with mode `600`.
3. Run `./bootstrap.sh ./.env.prod` once.
4. Log in with the supplied credentials.
5. Remove the password file after the script has recreated backend without the mount.

Production updates:
- Run `./deploy.sh ./.env.prod`.
- Do not run `bootstrap.sh` again.
- Existing users are adopted on the first upgrade and are never reconciled at startup.
```

Replace every production-facing `admin / admin` claim. Keep it only where the text explicitly says
`local` or `test`. Add a release-note bullet saying production defaults were replaced by one-time
secret-based administrator bootstrap.

- [ ] **Step 6: Commit deployment and documentation changes**

```bash
git add .gitignore deploy/.env.prod.example deploy/compose.bootstrap.yml deploy/bootstrap.sh \
  deploy/deploy.sh deploy/INSTALL-PROD-VM.md README.md docs/onboarding/installation.md \
  backend/src/main/resources/release-notes/app-release-notes.md
git commit -m "docs(deploy): add first-install admin bootstrap"
```

### Task 8: Run final verification

**Files:** No new files; fix only failures caused by Tasks 1–7.

- [ ] **Step 1: Run all backend tests**

Run: `cd backend && ./gradlew test`

Expected: `BUILD SUCCESSFUL` with no failed tests.

- [ ] **Step 2: Run the production backend build**

Run: `cd backend && ./gradlew build`

Expected: `BUILD SUCCESSFUL`; Liquibase resources and the boot jar are assembled.

- [ ] **Step 3: Re-run packaging checks**

Run:

```bash
bash -n deploy/deploy.sh deploy/bootstrap.sh
INITIAL_ADMIN_PASSWORD_FILE="$PWD/deploy/INSTALL-PROD-VM.md" \
docker compose --env-file deploy/.env.prod.example \
  -f deploy/compose.prod.yml \
  -f deploy/compose.bootstrap.yml \
  config --quiet
```

Expected: exit code `0` from each command.

- [ ] **Step 4: Confirm production has no default application password**

Run:

```bash
rg -n "password: admin|admin / admin|admin/admin" \
  backend/src/main/resources deploy README.md docs/onboarding/installation.md
```

Expected: matches exist only in `application-local.yml` or text explicitly labelled local/test;
there is no production seed credential.

- [ ] **Step 5: Review repository state and commit any verification-only correction**

Run: `git status --short && git log -8 --oneline`

Expected: only pre-existing unrelated user changes remain. If verification required an in-scope
correction, stage only those exact files and commit with an appropriate Conventional Commit message.

Do not stage or modify unrelated work already present in the shared worktree.
