# Clean Architecture Migration Map

| Legacy package | Target package |
|---|---|
| `ru.hgd.sdlc.rule` | `ru.hgd.sdlc.domain.catalog.rule`, `ru.hgd.sdlc.application.catalog.rule`, `ru.hgd.sdlc.adapters.*` |
| `ru.hgd.sdlc.skill` | `ru.hgd.sdlc.domain.catalog.skill`, `ru.hgd.sdlc.application.catalog.skill`, `ru.hgd.sdlc.adapters.*` |
| `ru.hgd.sdlc.runtime` | `ru.hgd.sdlc.domain.execution`, `ru.hgd.sdlc.application.execution`, `ru.hgd.sdlc.adapters.plugin`, `ru.hgd.sdlc.adapters.persistence.execution` |
| `ru.hgd.sdlc.idempotency` | `ru.hgd.sdlc.domain.idempotency`, `ru.hgd.sdlc.application.idempotency`, `ru.hgd.sdlc.adapters.persistence.idempotency`, `ru.hgd.sdlc.adapters.rest.idempotency` |
| `ru.hgd.sdlc.dashboard` | `ru.hgd.sdlc.domain.dashboard`, `ru.hgd.sdlc.application.dashboard`, `ru.hgd.sdlc.adapters.rest.dashboard` |
| `ru.hgd.sdlc.platform` | `ru.hgd.sdlc.bootstrap` |
| `ru.hgd.sdlc.common` | `ru.hgd.sdlc.domain.shared` (domain exceptions) and `ru.hgd.sdlc.application.shared` (cross-cutting application ports/contracts) |
