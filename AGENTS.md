# DiagramIo Project Guidelines

## Tech Stack

- Use Java 21 and Spring Boot for the backend REST API.
- Use PostgreSQL as the primary database.
- Use Spring Data JPA with Hibernate for persistence and Flyway for versioned database migrations.
- Use Spring Security for authentication and authorization. Implement short-lived JWT access tokens, refresh-token rotation/revocation, and BCrypt or Argon2 password hashing; do not store refresh tokens in plaintext.
- Use Jakarta Bean Validation (Hibernate Validator) for request validation and Jackson for JSON serialization/deserialization.
- Use JUnit 5, Mockito, and Spring Boot Test/MockMvc for automated tests. Use Testcontainers with PostgreSQL for tests that require database behavior when practical.
- Use springdoc-openapi for OpenAPI/Swagger documentation.
- Use Maven as the default build and dependency-management tool unless the repository already establishes Gradle.
- Package and run the service with Docker and Docker Compose. Keep local infrastructure configuration reproducible and do not commit secrets.
- Keep the Docker image layered (dependencies apart from application classes), running as a non-root user, with the container-aware JVM flags in `JAVA_TOOL_OPTIONS`. Keep `mvnw` and every `*.sh` executable in git (mode `100755`).

## Architecture

- Prefer the simplest approach that works. Add an optimization only when benchmark measurements show the problem and quantify the effect of the change (`bench/`, ADR-0001). Record the decision in an ADR.
- Implement cross-cutting concerns such as caching, rate limiting and bulkheads as decorators or adapters around domain ports. Domain services use those ports.
- Run external side effects from a database write, including cache updates, pub/sub notifications and event publication, after commit. Keep the pre-write share-token cache marker required below.
- Use three layers: API -> Business (domain) -> Data access (infrastructure). Dependencies point inward only.

| Layer | Package | May use |
|---|---|---|
| API | `com.diagramio.api` | Spring Web: controllers, DTOs, `@RestControllerAdvice` that maps domain exceptions to HTTP status codes |
| Business | `com.diagramio.domain` | Plain Java only: domain models, services, repository interfaces, domain exceptions |
| Data access | `com.diagramio.infrastructure` | Spring Data JPA (`@Entity`, `JpaRepository`) or hand-written SQL (`NamedParameterJdbcTemplate`), classes implementing the domain repository interfaces, Entity <-> domain mappers |
| Wiring | `com.diagramio.config` | Spring configuration: security, OpenAPI, `@Bean` definitions that create domain services |

- The business layer must NOT import any web framework or database library (no Spring, `jakarta.persistence`, Hibernate, Servlet). No `@Service`, `@Transactional`, `@Entity`, or `ResponseEntity` in `domain`. Register domain services as beans in `config`.
- The API layer calls domain services only, never `infrastructure` directly.
- Keep `ArchitectureTest` green. It checks layer dependencies, API dependencies on authentication and repositories, and BCrypt usage.
- Authentication is done once in a security filter (JWT or `X-Share-Token`), not repeated in each endpoint.
- Controllers receive the caller as a method parameter, resolved by `CallerArgumentResolver`: `Caller caller` for diagram, version and public endpoints (anonymous when there is no login or link), or `@CurrentUser UUID userId` for endpoints that need an account (401 otherwise). Never read `Authentication` or use `@AuthenticationPrincipal` in a controller.
- Services check diagram permissions only through `DiagramAccess` (`VIEW`, `VIEW_HISTORY`, `EDIT`, `MANAGE`): 404 if missing, 401 if the caller has neither an account nor a link to that diagram, 403 otherwise. Do not write `caller.canX(...)` checks or throw access exceptions by hand in services.
  - `require(diagramId, caller, Permission)` reads only `DiagramAccessInfo` (owner, public flag, version), never `data`. Use it whenever the operation does not return the diagram content.
  - `requireLocked(...)` does the same with `SELECT ... FOR UPDATE`; call it inside `TransactionRunner` when concurrent requests must queue (save or restore a version).
  - `requireDiagram(...)` loads the whole diagram, only when the response returns its content.

## Database Migrations

- Flyway migrations live in `src/main/resources/db/migration`, named `V<number>__<description>.sql` (two underscores).
- Never edit a migration that has been merged to `main`; add a new migration instead (Flyway verifies checksums and fails on changed files).
- Hibernate runs with `ddl-auto: validate`; the schema is owned by Flyway only.
- Tables used by several members are defined in `V1`. Each member adds changes for their own tables in a new migration.

## Project Scope

- Build the backend REST API for an online UML and ERD diagram service.
- Keep the current phase focused on account management, diagram storage, access control, sharing, version history, and restoration.
- Keep frontend/canvas editing, third-party OAuth, email password recovery, CRDT and OT out of scope. WebSocket (STOMP at `/api/v1/ws`) is used only by the B8 operation-based collaboration feature (ADR-0010), and only server to client: edits go through `PATCH /api/v1/diagrams/{id}/content`.
- Diagram export to PNG, SVG, PDF, and JSON is the phase-2 capability B6 (scope change recorded in ADR-0008): a queued job rendered by a separate worker process. The synchronous `GET /api/v1/diagrams/{id}/export` exists only to measure the difference (`diagramio.export.mode=sync`); keep both behind that switch.

## API Contract

- Use the `/api/v1` prefix for all application endpoints.
- Preserve the endpoint paths, HTTP methods, authentication requirements, and owner/editor/viewer permissions defined in `private/BTL KTPM.md`.
- Return JSON responses with clear, consistent error details and appropriate HTTP status codes.
- Public access is limited to public diagrams, valid sharing tokens, and the health endpoint. Protect all other resources with authentication.
- A newly created diagram must belong to the authenticated user, accept only `UML` or `ERD`, initialize its data as `{ "nodes": [], "edges": [] }`, and be private by default.

## Security and Authorization

- Never store plaintext passwords. Use the project's established password-hashing and token-handling libraries.
- Validate authentication and resource authorization at the service boundary; do not rely on frontend checks.
- Only owners may create, modify, or revoke sharing entries. Editors may update diagrams and create or restore versions but may not manage sharing.
- Generate cryptographically secure, unique sharing tokens and invalidate them immediately when revoked.
- Do not expose private diagram data, credentials, refresh tokens, or internal implementation details in public responses.
- Spring Boot Actuator serves only `health` and `prometheus`, only on the separate management port (`MANAGEMENT_PORT`, default 9090) bound to `127.0.0.1`. Never expose Actuator on the API port; `ManagementEndpointsE2eTest` guards this.
- Validate and constrain request bodies, including the maximum 2 MB diagram JSON payload, before persistence.
- `RequestSizeLimitFilter` rejects bodies above `diagramio.http.max-request-size` (default 4 MB) with 413 before anything reads or parses them (ADR-0005). Keep it ahead of Spring Security; the 2 MB `DiagramData` rule stays the domain check (400).
- Diagram JSON is a `DiagramData` value object: build it with `DiagramData.of(json)` from user input (validates the `nodes`/`edges` shape and 2 MB) and with `DiagramData.fromStorage(json)` only for data read back from the database. Do not pass raw JSON strings through the domain.
- Login, register and refresh are rate limited (ADR-0007): per client address in `RateLimitFilter` (Spring Security chain, before the JWT filter, so a rejected request costs no hash and no query), and failed logins per email in `AuthService` (token taken before the password check, given back when the password could not be checked, bucket reset on success; unknown emails count the same; the key is the SHA-256 of the email). Use the domain port `RateLimiter`; limits live in `diagramio.rate-limit.*`. 429 always carries `Retry-After`.
- `RedisRateLimiter` shares buckets between instances and falls back to `LocalRateLimiter` while Redis is unusable (the cache monitor's switch, or a failed command): limits get looser, never disappear. Do not add a path that allows a request because the limit could not be checked.
- The client address comes only from `TrustedProxyHeaderFilter`: `Forwarded`/`X-Forwarded-*` are applied only for peers in `diagramio.http.trusted-proxies` and removed for everyone else. Keep `server.forward-headers-strategy: none`. Nginx must overwrite `X-Forwarded-For` with `$remote_addr` and drop `Forwarded`; never append (`$proxy_add_x_forwarded_for`) or pass them through, or clients pick their own address. `NginxFailoverE2eTest` guards this. `diagramio.rate-limit.client-ip-header` is for the bench only (`bench/kaggle/app-bench.yml`).
- Every password hash goes through the `PasswordHasher` bean, which is `BoundedPasswordHasher` (bulkhead: at most `diagramio.auth.hashing.max-concurrent` hashes per instance, wait `max-wait`, then 503 with `Retry-After`). Never use `BCryptPasswordHasher` or a `BCryptPasswordEncoder` directly. The bulkhead bounds one JVM: several instances on one host multiply it.
- Refresh tokens belong to a family (`family_id`, one per login). Sending a revoked token again, or losing the conditional revoke race, revokes every active token of the family inside the refresh transaction, which commits before the 401. Logout revokes the family of the given token only.

## Multiple Instances and Shutdown

- Several instances run behind Nginx (ADR-0006). The Nginx configuration lives only in `deploy/nginx/` (`http.conf`, `server.conf`); `docker-compose.scale.yml`, the Kaggle bench (`bench/kaggle/env.sh`, `lb_config`) and `NginxFailoverE2eTest` all use these files. Change it there, and CI runs `nginx -t` on it.
- Nginx must never send a POST or PATCH again once it reached an instance: do not add `non_idempotent` to `proxy_next_upstream`. POST and PATCH use the upstream without keepalive (`diagramio_fresh`), so an instance that is shutting down refuses them at connect time and they move on safely.
- More than one instance needs cache mode `two-level` (or `redis`); `local` would serve stale data across instances. Keep the total number of database connections constant when changing the instance count (`APP_POOL_SIZE` = total / instances; bench `POOL_TOTAL`).
- Readiness (`/actuator/health/readiness`) reports only the instance itself. Never add PostgreSQL, Redis or another shared dependency to it: one outage would take every instance out of the load balancer at once.
- Keep the shutdown order (SmartLifecycle phases, higher stops first): readiness `REFUSING_TRAFFIC`, `ShutdownConfig` closes the listening socket (`WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE + 1`), Spring Boot drains running requests (`SHUTDOWN_TIMEOUT`), the STOMP broker closes WebSocket sessions with 1001 (`WebSocketConfig.PHASE`, `SMART_LIFECYCLE_PHASE - 512`, before Tomcat stops), then beans that requests still need stop (`RedisCacheMonitor` and `DiagramEventBus` at `SMART_LIFECYCLE_PHASE - 2048`). A new lifecycle bean that serves requests must use a phase below the web server's. `GracefulShutdownE2eTest` guards this.
- A planned restart first takes the instance out of Nginx (`down`, reload, wait until no worker of the old configuration is left), then stops it: `deploy/rolling-restart.sh`. `nginx -s reload` returns before old workers exit; never assume it is done.
- A rolling restart waits `SETTLE_SECONDS` (default 60) after an instance is ready before taking the next one out: a freshly started JVM uses 1-1.5 cores for 1-2 minutes while JIT compiles under load, and overlapping warm-ups saturated the CPU in the b4 session (p99 up to 12 s).
- Nginx keeps every request body the app accepts in memory (`client_body_buffer_size` at least the app's 4 MB limit). A body buffered to a temporary file reaches the instance in a second write that waits 40 ms for a delayed ACK (Nginx sets no `TCP_NODELAY` on buffered upstream requests); b4 measured this on 17-20% of PUTs. `NginxFailoverE2eTest` checks that a 1 MB body is not buffered to a file.
- Give each instance its own heap, sized for the in-JVM caches (up to 35% of a small heap) plus diagrams of up to 2 MB: 2 GB per container (heap 1.5 GB) in `docker-compose.scale.yml`. Splitting one heap budget across instances (682 MB each in b4) caused G1 evacuation failures and Full GCs under load.

## Data Integrity and Concurrency

- Enforce optimistic locking for diagram updates using the client-supplied `version`.
- Reject stale updates with `409 Conflict` and leave the stored diagram unchanged.
- Treat saved diagram versions as immutable snapshots.
- Before restoring an old version, snapshot the current state, then copy the selected snapshot into the current diagram state atomically.
- Keep authorization checks, version checks, and related writes within the appropriate transaction boundaries.
- Read only the columns an operation needs: lists and version history use summary projections without `data`; snapshots and restores copy `data` inside the database (`INSERT ... SELECT`, `UPDATE ... FROM`) instead of sending it through the app.
- Do not mix JPA and hand-written SQL on the same table: inside one transaction a JPA entity already loaded does not see JDBC `UPDATE`/`DELETE`. The `diagrams`, `diagram_versions` adapters are SQL only (and so is `diagram_contents`).
- Version content is stored once per diagram (B7, ADR-0009): `diagram_versions.content_hash` points to `diagram_contents (diagram_id, hash)`, which holds the `data`. Keep its invariants:
  - Every write of `diagrams.data` also sets `diagrams.content_hash`: the SHA-256 of the exact JSON string the app writes (`ContentHash.of`), or the content's own hash when a restore copies it back. The column is `NOT NULL` since V8, which filled rows written before B7 with `sha256(convert_to(data::text, 'UTF8'))` (the same hash V7 gave migrated versions). Never write `data` without its hash, and never hash `data` in a request path: on a large diagram that costs about 13 ms per MB while the row is locked (b7 session, ADR-0009).
  - A snapshot is one statement (CTEs: insert the content with `ON CONFLICT DO NOTHING`, then the version row); `data` never goes through the app for it.
  - Content rows are immutable and are never deleted on their own: they go only with their diagram (`ON DELETE CASCADE`), so no clean-up job is needed. Keep deduplication per diagram: never look content up across diagrams (whether a hash already exists would tell one user what another stored).
  - TOAST compression is a database setting (`default_toast_compression`), not part of the schema: `INSERT ... SELECT` keeps the compression a value was written with. LZ4 reads and writes faster but stores about 23% more than the default pglz (ADR-0009).
- Diagrams and versions are cached (`infrastructure/cache`, ADR-0003; mode `diagramio.cache.mode`: `none`, `local`, `redis`, `two-level`). Keep its invariants:
  - Every write to `diagrams` goes through `DiagramRepository`, so the decorator can write the new state to the cache after commit. Never change that table from another adapter or with SQL elsewhere.
  - The cache only accepts a newer `version` (version-checked write-through); deletes leave a tombstone. Do not add plain "put" or "evict then reload" paths.
  - Removals leave a version floor, never a hole (ADR-0003 §8): when versions below `v` are known stale (own write, change from another instance, failed conditional UPDATE), raise the floor before dropping entries, write L1 only through `putIfNewer` (floor and epoch checked inside the key's `compute`), and on Redis replace the key with a floor marker instead of `DEL`. Dropping the whole L1 bumps the epoch first.
  - A failed Redis command turns off L2 only; L1 is dropped only when the pub/sub heartbeat is lost. A failure of a command sent before the last state change must not change the state.
  - Cache entries are immutable (`CachedDiagram`); callers always get a new `Diagram`.
  - A conditional GET checks access before answering 304; never return 304 to a caller without the permission.
  - Access info read for a check may lag behind the database (cache, another instance) but never leads it: reject a PUT early only when its version is lower; let the conditional UPDATE decide everything else, and never write a column (such as `is_public`) from that read.
- Share-token lookups are cached too (ADR-0004; `diagramio.cache.share-tokens`): in JVM for `local`, only in Redis for `redis`/`two-level`. Keep its invariants:
  - Cache keys are the SHA-256 of the token; never store a raw token in a cache.
  - Every change to a link (role, revocation) goes through `DiagramShareRepository`, which marks the link as changing BEFORE the database change and drops the key after commit. If the marker cannot be written, do not change the link (503). Never add a path that changes `diagram_shares` without the marker.
  - The change marker must live at least as long as a cached positive entry; lookups fall back to the database when the cache fails, never allow a token that could not be checked.
- Use transactions by rule, not everywhere. Domain services get them through the `TransactionRunner` port:

| Operation | Transaction | Example |
|---|---|---|
| Read, check, then write | Yes (`TransactionRunner`) | restore a version, rotate a refresh token |
| Several rows or tables that must stay consistent | Yes | restore = backup snapshot + overwrite diagram |
| Concurrent requests must queue | Yes, plus a row lock (`SELECT ... FOR UPDATE`) | save or restore a version |
| One write that is already safe on its own | No | delete a share; update a diagram (one `UPDATE ... WHERE version = :expected`); change a share role (one conditional `UPDATE`) |
| Pure reads | No | get a diagram, list versions |
| Calls to outside systems (email, HTTP, files) | Never inside a transaction | do them after commit |
| Long CPU work | Never inside a transaction, never holding a connection | render an export between the claim and the result, each its own statement |

- Keep transactions short: each one holds a pooled connection and any row locks until it ends.

## Export Queue and Worker

- Exports go through the `export_jobs` queue on PostgreSQL (ADR-0008) via `ExportJobRepository`, SQL only. Creating a job copies title, type, version and `data` inside the database (`INSERT ... SELECT`), so the file shows the diagram as it was when requested; never send `data` through the app for it.
- The worker claims with one `UPDATE ... WHERE id = (SELECT ... FOR UPDATE SKIP LOCKED LIMIT 1)` and a lease (`locked_until`) from the database clock. Saving a result or an error must match the claim's `attempts` and `status = 'running'` (fencing token): a worker that lost its lease must not overwrite a newer attempt. A job reclaimed past `max-attempts` fails without rendering.
- Never hold a transaction, a row lock or a pooled connection while rendering. Never drop the poll fallback: `LISTEN/NOTIFY` only shortens the wait.
- Access is `Permission.EXPORT` through `DiagramAccess` (view plus an identity for the diagram: an account or its own share link; anonymous visitors of a public diagram get 401), checked again on every read of a job (status, file). Keep the per-requester pending limit (429 with `Retry-After`).
- The worker is the same jar with profile `worker` (`web-application-type: none`, cache `none`). Any new configuration that needs the web server or the servlet API must be `@ConditionalOnWebApplication`; `ExportWorkerProcessE2eTest` starts the worker profile.
- Renderers live in `infrastructure/export`; the domain must not import `java.awt`, `javax.imageio`, PDFBox or the PostgreSQL driver (`ArchitectureTest`). Images are capped (`max-image-side`, `max-image-pixels`). The Docker image must keep `fontconfig` and a font (`ttf-dejavu`): without them Java2D cannot draw text.
- Give workers their own CPUs in a deployment (own host or a cpuset the API does not use). On the SUT CPUs a lower priority is not isolation: in the b6 session workers with `nice 10` still raised API p95 by 64% during an export burst (hyper-thread siblings, shared cache), and a second worker added no throughput. The bench lowers workers with `WORKER_SCHED` (`nice`, or `idle` for SCHED_IDLE, checked on the running process); do not claim the API is unaffected without a measurement.

## Collaboration (B8)

- Operation edits go only through `CollaborationService.applyOperations`: one `TransactionRunner` transaction that locks the row (`DiagramAccess.requireLocked(..., EDIT)`), applies the batch with `DiagramEditor`, writes through `DiagramRepository.updateIfVersion` (version + 1, `content_hash` from `ContentHash.of`) and appends the batch to `diagram_ops` (`DiagramOperationLog`, SQL only) in the same transaction. Nothing applied means nothing written and no event.
- `DiagramEditor` is the only code that applies operations (server, convergence test, clients). Keep operations on different elements commutative (`DiagramEditorTest`): element ids and edge endpoints never change (reconnect = remove + add), removing a node removes its edges, a rejected operation rejects only itself. A `baseVersion` ahead of the diagram is 409; an older one is still applied.
- `GET /diagrams/{id}/ops?since=` answers only with a contiguous history up to the current version; anything else (a PUT or restore version, a trimmed batch, more than 2 MB) is 410 so the client reloads. Never return a partial history. The log keeps `diagramio.collab.kept-batches` per diagram, trimmed in the same statement that appends.
- Events go through the domain port `DiagramEventPublisher`, always after commit. `publish` never throws and never blocks a request (`DiagramEventBus`: bounded queue, one delivery thread, own events delivered locally, others via Redis pub/sub on a channel separate from the cache's). Events are not the source of truth: a lost event costs a catch-up, never data. An `ops` event carries the batch only up to 64 KB.
- `DiagramEventBus` delivers the versioned events of a diagram (`OperationsApplied`, `ContentReplaced`) in version order through `EventSequencer`, on its single delivery thread: an event whose predecessor has not arrived waits at most `diagramio.collab.reorder-wait` (100 ms) from its own arrival, then the gap is skipped (`missed`) and a later copy of the skipped version is dropped (`late`). Own events go out directly while other instances' go through Redis, so without it sessions saw `v + 1` before `v` (b8 session, ADR-0010 §4). Never hold `AccessChanged` or `Deleted`, never wait longer than `reorder-wait`, and keep `CollaborationOrderingE2eTest` (two instances, one with a slowed Redis link) green.
- Any change that can take access away must publish an event that rechecks live sessions: `AccessChanged` for share role changes and revocations, `ContentReplaced` for PUT (privacy) and restore, `Deleted` for deletes.
- WebSocket frames are authorized only in `StompAccessInterceptor`, with `CallerAuthenticator` (the same token checks as the HTTP filters): CONNECT needs a JWT or a share token (401), SUBSCRIBE only `/topic/diagrams/{uuid}` with `VIEW` through `DiagramAccess`, at most `max-subscriptions` per connection, SEND is rejected. Register the subscription in `LiveSessions` before checking access, so a concurrent revocation sees it.
- The interceptor must not throw: with `setPreserveReceiveOrder(true)` Spring logs and swallows interceptor exceptions, so the client would get nothing. Reject with `LiveSessions.reject` (ERROR frame with a `status` header, then the connection closes) and return null. Keep `setPreserveReceiveOrder` and `setPreservePublishOrder`.
- A live session's access is never older than `recheck-after` when an event reaches it, and `AccessChanged`/`ContentReplaced` recheck every session of that diagram at once. A recheck authenticates the session's token again and uses diagram access info at least as new as the event (`CollaborationService.subscriberAccess`). A recheck that cannot run (database error) closes the session (503), never lets it keep receiving. Sessions of expired access tokens are closed.
- Nginx forwards `Upgrade`/`Connection: upgrade` only for WebSocket handshakes (the maps in `deploy/nginx/http.conf`); every other request keeps `Connection ""`. Every Nginx wrapper (`deploy/nginx/nginx.conf`, the bench `lb_config`, `NginxFailoverE2eTest`) sets `worker_shutdown_timeout 10s`: without it open WebSocket sessions keep old workers alive after a reload and `rolling-restart.sh` gives up waiting. `proxy_read_timeout` stays above the STOMP heartbeat (`diagramio.collab.heartbeat`).
- Only `api`, `config` and `infrastructure.security` may use `org.springframework.messaging` or `org.springframework.web.socket` (`ArchitectureTest`).

## Implementation Practices

- Inspect the existing repository structure, framework conventions, schemas, and error-handling patterns before adding code.
- Reuse existing helpers, middleware, validators, and response types instead of duplicating them.
- Keep controllers/routes thin; place business rules in the appropriate service/domain layer.
- Validate enum values, identifiers, ownership, share permissions, token state, and JSON schema at the API boundary.
- Make migrations and schema changes explicit, reversible where the project supports it, and consistent with existing naming conventions.
- Update OpenAPI/Swagger documentation whenever an endpoint or request/response contract changes.
- Do not introduce unrelated refactors or silently change existing behavior.

## Testing and Verification

- Add or update tests for authentication, authorization, public/private access, sharing-token revocation, invalid payloads, optimistic-lock conflicts, immutable versions, and safe restoration.
- Include both successful and denied paths for owner, editor, viewer, unauthenticated, and public requests.
- Verify status codes and response shapes, not only whether a request succeeds.
- `SqlPerRequestE2eTest` pins the SQL statements, commits, pool checkouts, and `data` round trips of every endpoint (with the cache off, `diagramio.cache.mode=none`). A change that alters them must update the expected numbers in the same PR; performance claims are measured with `bench/` (see `docs/adr/0001-phuong-phap-do.md`).
- Every E2E request comes from 127.0.0.1, so `E2eTestBase` (and the multi-instance tests) raise the per-address limits; the per-email limit stays real. Tests of the limits themselves (`RateLimitE2eTest`) give each simulated client its own `X-Forwarded-For` (127.0.0.1 is a trusted proxy). Web slice tests (`@WebMvcTest`) import `WebSliceTestConfig` (the real `SecurityConfig`, no rate limit) rather than `SecurityConfig` alone.
- Run the smallest relevant formatter, linter, type checker, and test commands before considering a change complete.
- CI (`.github/workflows/ci.yml`) runs `./mvnw verify`, `shellcheck` on the bench scripts, a Python syntax check and a Docker build on every pull request and push to `main`; keep it green.
- Use the repository's documented commands and configuration; do not invent replacement tooling without a clear need.

## Documentation and Delivery

- Keep API documentation and implementation behavior synchronized.
- Document intentional scope changes, especially any decision to move a Phase 2 feature into the current phase.
- Report validation commands and any unresolved environment limitations with the completed change.
