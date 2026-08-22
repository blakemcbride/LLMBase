# LLMBase — Architecture Decisions

**What this document is.** The architecture decisions that govern LLMBase, and
the survey of the Kiss repository they were made against. Where the engine code
lives and why endpoints stay in hot-reloaded Groovy (D1, D2), how schema
migrations are versioned (D3), how multi-tenancy works and why the schema switch
sits in the Kiss request path rather than an ORM hook (D12), how deployment is
sized (D10) — all of it is here, and `AI/ApplicationDetails.md` cites these
decisions by number.

These decisions predate the system's current form: they were made for the
application this one grew out of, and they survived it unchanged. The sections
that described building that application's domain modules have been removed;
`LLMBase-Spec.md` specifies the system as it exists today.

---

## 1. Implementation Map (Phase 0 — completed)

```text
Backend service root:      src/main/backend/            (hot-reloaded Groovy/Java/Lisp)
  Web services:            src/main/backend/services/   (package services.*; dotted
                           package paths map to subdirectories — verified in
                           GroovyService.internalGroovy(), so services.llmbase.* works)
  Startup hook:            src/main/backend/KissInit.groovy  (init() + init2(Connection db))
  Authentication:          src/main/backend/Login.groovy     (users table + PasswordHash)
  Scripts/seed area:       src/main/backend/scripts/
  Configuration:           src/main/backend/application.ini  ([main] section →
                           MainServlet.getEnvironment(key))

Shared compiled Java:      src/main/precompiled/         (needs package decl; compiled by
                           ./bld -v build; server restart required to pick up changes)

Framework core (read-only): src/main/core/               (org.kissweb.*  — DO NOT MODIFY)
Frontend framework (read-only): src/main/frontend/kiss/  — DO NOT MODIFY

Frontend root:             src/main/frontend/
  Screens:                 src/main/frontend/screens/<Name>/<Name>.html + .js
  Routing:                 src/main/frontend/routes.js  (hash Router; file-based fallback
                           root 'screens'; shell '/' = screens/Framework/Framework with
                           content region id 'app-screen-area')
  Server calls:            Server.call('services/ClassName', 'method', {json})

Database:                  Repo currently ships the Kiss sample default: SQLite
                           (src/main/backend/DB.sqlite, DatabaseType = SQLite) with
                           tables users, phone. DECISION: the system runs on PostgreSQL
                           for dev, test, and production (see D3) — the switch happens
                           in Phase 2. NO migration framework exists — schema was
                           created directly. Kiss DB API: Connection/Command/Cursor/
                           Record + QueryBuilder/SchemaGraph (auto-join).

LLM support (in core, ready to use):
  org.kissweb.llm.Ollama      send(), send(prompt,onToken), chat(messages),
                              chat(messages, tools), getEmbeddings(), isOllamaUp(),
                              getAvailableModels()
  org.kissweb.llm.OpenAI      send(), stream(), getEmbeddings()
  org.kissweb.llm.Anthropic   send(), stream()
  org.kissweb.llm.QdrantClient  createCollection(), insertOrUpdate(), search(vector,
                              limit[, filter]), field indexes  → vector/RAG store
  Existing usage example:   services/OllamaQuery.groovy (note servlet.setTimeout(0)
                            for long LLM calls)

Auth/permission:           Session auth only (UserCache/UserData, boot-id restart
                           detection, _ErrorCode 2 → login). There is NO role or
                           permission system — it must be built at the application
                           layer (Phase 3).

Tests:                     JUnit 5 under src/test/app/** (application tests; the
                           framework's own tests stay in src/test/core, which
                           upgrade-kiss overwrites). Run: ./bld -v test

Build commands:            ./bld build | ./bld unitTests (builds work/KissUnitTest.jar;
                           run via JUnit ConsoleLauncher — see ApplicationDetails.md) |
                           ./bld startBackend/stopBackend | startFrontend/stopFrontend |
                           ./bld war | ./bld clean   (no `bld test` task exists)
Dev URLs:                  frontend http://localhost:8100, backend http://localhost:8180
                           (this project's bld defaults live in the 8100 block —
                           8180/8100/9100/8106 — because the owner's other Kiss project
                           occupies the 8000-8099/9000 range; never bind anything there)
Backend log:               tomcat/logs/catalina.out
Docs for app specifics:    AI/ApplicationDetails.md

Local environment (verified 2026-07-10):
  PostgreSQL 18.3 running locally; `psql -U postgres` works (no password).
  Multi-tenant reference: an existing production system using the
  admin/master/UUID-tenant schema layout — basis of D12.

Core inspection for the D12 schema switch (verified 2026-07-10):
  ProcessServlet.run2() creates the per-request Kiss Connection from the C3P0
  pool (newDatabaseConnection()), then authenticates, then dispatches the
  service. There is NO post-authentication hook on that connection — the
  generic connection-preparer capability of D12 must be added to core in
  Phase 2 (flagged for upstreaming). Note MainServlet.getConnection() and
  cron tasks obtain connections outside this path — the design must cover
  them explicitly (cron iterates tenants; D12).
```

---

## 2. Architecture Decisions and Deviations from the Spec

These are places where the original specification suggested something the actual repository
contradicts, plus decisions the spec left open. Each has a chosen default.

### D1. Code placement — NOT `src/main/core/org/kissweb/llmbase/`

The spec's suggested package layout puts code under `src/main/core/org/kissweb/`.
That is framework territory (read-only per project rules, and `org.kissweb` is the
framework namespace). Instead:

| Layer | Location | Package | Reload behavior |
|---|---|---|---|
| Domain engine, services, tools, LLM abstraction, models | `src/main/precompiled/com/llmbase/**` | `com.llmbase.*` | `./bld -v build` + restart |
| Thin JSON-RPC endpoints (one Groovy class per screen/feature area) | `src/main/backend/services/llmbase/**` | `services.llmbase` | hot reload |
| Schema + seed SQL/JSON | `src/main/backend/scripts/llmbase/**` | n/a | applied at startup |
| Screens | `src/main/frontend/screens/llmbase/**` | n/a | static, reload browser |
| Tests | `src/test/app/com/llmbase/**` | `com.llmbase.*` | `./bld unit-tests` |

Rationale: business-critical deterministic logic (tool registry, permission checks,
invoice math, procedure engine) belongs in compiled, testable Java shared across
services; the hot-reloadable Groovy layer stays thin (parse request → call engine →
shape response), so most day-to-day iteration on endpoints keeps hot reload.
Anything still in flux can start life in `services.llmbase` Groovy and be promoted
to `com.llmbase` once stable.

### D2. Package namespace

`com.llmbase` (not `org.kissweb.llmbase`). Keeps a clean boundary between framework
and application code, per the KnowledgeBase generic/app separation rules.

### D3. Database is PostgreSQL; migrations — build the missing convention

**PostgreSQL is the application database for dev, test, and production**
(owner's decision). The shipped `DB.sqlite` is only the Kiss sample default;
Phase 2 switches off it. Kiss fully supports PostgreSQL, and the spec's DDL is
already PostgreSQL-flavored (`bigserial`, `boolean`, `timestamp`, `decimal`),
so it is used nearly verbatim — no dialect translation layer is needed.
(Kiss's framework-private `oauth.db` is internally SQLite; that is a framework
detail and unaffected by this decision.)

No migration system exists. Create a minimal, deterministic one (Phase 2),
modeled on a proven per-tenant update mechanism but with **plain sequential
integer versions** (owner's decision — the system it is modeled on keys its
updates to version-control commit numbers; this system deliberately does not):

- **The schema version is a sequential integer, tracked per tenant schema.**
  Each version number corresponds to exactly one update script — **SQL or
  Groovy**: `V001__baseline.sql`, `V002__universal_memory.sql`, …
  `V017__backfill_case_summaries.groovy`. SQL for DDL/simple data changes;
  Groovy (convention: a class with `static void migrate(Connection db)`,
  invoked with the connection already switched to the target schema) for data
  transformations SQL can't express well. Scripts live in
  `src/main/backend/scripts/llmbase/schema/`; the migrator refuses gaps or
  duplicate numbers.
- `com.llmbase.db.SchemaMigrator` (precompiled), invoked from
  `KissInit.init2(db)` at every startup: it checks `admin`, `master`, and
  **every tenant schema independently**, and runs, in order, exactly the
  scripts above that schema's current version. **Each tenant can be at a
  different version when the system starts** (a tenant restored from backup
  or moved in from another server) — each is rolled forward to current
  individually.
- A version-log table **inside each schema** records applied versions (script
  number, description, applied_at); current version = max. Keeping it inside
  the schema means a tenant's version travels with it on `pg_dump`
  export/move — and a schema cloned from master starts already current.
- Each script (SQL or Groovy) runs in a transaction and its version row
  commits with it (PostgreSQL DDL is transactional), so a failed script rolls
  back cleanly, leaving that tenant at its prior version; the migrator then
  aborts and reports which tenant/script failed.
- `V001__baseline.sql` creates the multi-tenant scaffolding per D12 (`admin`
  and `master` schemas). The `users` table (with `varchar(255)` password
  column for PasswordHash values) and the sample `phone` table live in the
  **master template** so every tenant gets them; login keeps working inside a
  seeded dev tenant after the switch.
- Phase 2 also updates `application.ini`: `DatabaseType = PostgreSQL`,
  `DatabaseHost/Port/Name/User/Password` (a local `llmbase` database for dev),
  and documents one-time database/role creation in `AI/ApplicationDetails.md`.

### D4. Permissions — application-built, session-cached

Kiss authenticates but has no authorization model. Phase 3 adds
`llm_role` / `llm_user_role` / `llm_role_permission` tables, a
`PermissionService` in `com.llmbase.security`, and loads the user's effective
permission set into `UserData` at login (`ud.putUserData("llmbase.perms", ...)`)
so checks are cheap per-request. Every mutating engine method takes the acting
user and asserts permission before touching data.

### D5. LLM access — adapter over existing core classes

Do not modify `org.kissweb.llm.*`. Define `com.llmbase.llm.LlmClient` (interface)
with implementations: `MockLlmClient` (fixture-driven, used by all tests),
`OllamaLlmClient` (wraps `Ollama.chat(messages)` / `chat(messages, tools)`),
and later optional `OpenAiLlmClient` / `AnthropicLlmClient`. Provider and model
selected via `application.ini` (see config keys below). All prompts centralized
in `com.llmbase.llm.Prompts`. All structured outputs validated by
`com.llmbase.llm.LlmJsonValidator` before use (reject → retry once with error
feedback → fail safe with "missing information" response).

### D6. Vector search — optional, Qdrant + Ollama embeddings

Keyword search (SQL `ILIKE`, upgraded to PostgreSQL full-text search —
`tsvector`/`tsquery` with GIN indexes — where it earns its keep) ships first
and is always available. Vector retrieval uses the existing `QdrantClient` +
`Ollama.getEmbeddings()`, enabled only when `LlmBaseVectorEnabled = true` and
Qdrant is reachable; the system degrades gracefully to keyword search otherwise
(non-negotiable rule 8: useful without the LLM stack).

### D7. Frontend — second shell alongside the sample app

Add an application shell screen (`screens/llmbase/Shell/`) with left navigation
(Dashboard, Chat, Cases, Approvals, Tasks, Customers, Projects, Time, Invoices,
Admin) and a content region `erp-screen-area`. Register `/erp` as its full-body
route and all ERP sub-screens with `shell: '/erp', tag: 'erp-screen-area'`.
The existing Kiss sample screens stay untouched until Blake decides to retire
them. Use Kiss components (`$$()`, custom tags, AGGrid) exclusively; no direct
DOM access from application code.

### D8. Configuration keys (all in `application.ini` `[main]`)

```ini
; ==== LLMBase ====
LlmBaseTimeoutSeconds    = 120         ; defaults for the per-tenant knobs
LlmBaseMaxTokens         = 2048
LlmBaseTemperature       = 0.2
LlmBaseEncryptionKey     = ""          ; encrypts fields marked encrypted
LlmBaseVectorEnabled     = true        ; pgvector semantic recall
LlmBasePromptLogging     = metadata    ; off | metadata | full  (full = dev only)
LlmBaseExternalLlmAllowed = false      ; block sending business text to cloud providers
LlmBaseSeedDevTenants    = false       ; dev convenience only
LlmBaseAdminUser         = admin       ; first login of the administration tenant
LlmBaseAdminPassword     = ""
```

There is no installation-wide provider or model key: every tenant chooses its
own chat and embeddings providers on its LLM Settings screen.

Remember the KnowledgeBase gotcha: empty values must be written `Key = ""`, never
a bare `Key =`.

### D9. Money and totals

All financial arithmetic uses `java.math.BigDecimal` in `com.llmbase.finance`,
never doubles, never LLM output. Currency amounts stored as PostgreSQL
`decimal(14,2)` (verify the exact Kiss Record accessor for decimals during
Phase 2 and standardize a single money read/write helper).

### D10. Deployment target — cloud server, multiple simultaneous browser users

The system deploys as a Kiss WAR on a cloud server (Tomcat behind a
TLS-terminating reverse proxy — the framework's `web-secure.xml` +
`RemoteIpFilter` path) serving multiple simultaneous browser users. Kiss is
already a multi-user servlet app (per-user sessions, C3P0 pooling), and
PostgreSQL (D3) is the concurrency-safe store. Consequences made explicit:

- **Concurrent mutation guards:** approval resolution is atomic —
  first resolver wins (guarded `UPDATE … WHERE status = 'pending'`, Phase 14);
  duplicate billing prevented under concurrency (partial unique index +
  transaction, Phase 13); procedure-run resume is single-flight per run
  (guarded status transition, Phase 8).
- **Worker-thread pressure:** LLM calls are slow and each occupies a worker
  (`MaxWorkerThreads`, default 30). Endpoints use `servlet.setTimeout(0)` but
  Phase 21 tracks LLM-call concurrency, and Phase 23 sizes worker threads and
  the DB pool for expected simultaneous users. If chat load grows, a bounded
  LLM-request queue is the escape hatch (backlog note, not MVP).
- **LLM provider on the server:** local Ollama requires server capacity
  (GPU or a CPU-sized model); cloud providers require
  `LlmBaseExternalLlmAllowed = true` per the privacy rules. Phase 23 documents
  both options.

### D11. IDs and JSON

Follow the spec's schema (surrogate integer PKs, `metadata_json text` columns).
JSON helpers live in `com.llmbase.util.Json` using the framework's
`org.kissweb.json.JSONObject/JSONArray` (already the project standard — no new
dependencies).

### D12. Multi-tenancy — schema-per-tenant

**The system is multi-tenant** (owner's requirement): tenants are totally
independent of one another, each with any number of users. **Owner's decision:
use the proven schema-per-tenant architecture** — schema-per-tenant with
tenant-neutral services. This design was verified against a live production
implementation of the same pattern.

**Database layout (one PostgreSQL database):**
- **`admin` schema** — the control plane: `organization` (an organization can
  own several tenants), `tenant` (`tenant_id char(36)` primary key — this
  value **is** the tenant's schema name; unique `short_name` typed at login;
  `enabled` Y/N; unique `external_file_root` naming the tenant's document
  storage root; organization FK; `date_created`), `login_errors`.
- **`master` schema** — the complete template of a tenant schema: every
  `llm_*` business table, **no tenant_id columns anywhere**. Master is the
  migrator's primary target and the reference copy a new tenant is cloned from.
- **One schema per tenant**, named by a *modified UUID* (hyphens →
  underscores, first character guaranteed alphabetic, so it is a valid
  unquoted identifier). Globally unique names mean a tenant can be moved to
  another database server without clashes. Tenant schemas are fully
  self-contained — no foreign key reaches outside the schema — which is what
  makes `pg_dump --schema=<uuid>` a complete tenant export/move/delete unit.

**Request flow (services are tenant-neutral):**
1. The web service call is authenticated by Kiss.
2. The authenticated session's tenant is resolved from an in-memory tenant
   registry (loaded from `admin.tenant`, refreshable at runtime — the
   `TenantInfo` pattern).
3. **Before the service method is invoked**, the request's pooled connection
   is switched: `set search_path to <tenant-schema>`; the connection is reset
   on release.
4. The service then runs completely tenant-neutral SQL — no tenant ids, no
   schema names, identical for every tenant. There is no WHERE clause to
   forget: isolation is structural.

**The Kiss hook.** The reference implementation happens to put the switch inside
Hibernate's multi-tenant connection provider. **LLMBase does not use Hibernate or any
ORM** — all data access is Kiss's own database layer
(`org.kissweb.database`), and the schema switch is implemented natively in
the Kiss request path. Core inspection (2026-07-10, see the Implementation
Map) confirmed no such hook exists: `ProcessServlet.run2()` creates the
per-request connection, authenticates, and dispatches with no application
hook in between. Phase 2 therefore adds **one small generic capability to
core** — a registrable post-authentication connection preparer (invoked after
login validation, before service dispatch, with a matching reset at
connection close) — kept application-neutral, documented, and flagged for
upstreaming to the canonical Kiss repository. Connections obtained outside
the request path (`MainServlet.getConnection()`, cron tasks) are not covered
by the hook and must select their schema explicitly.
Fail-closed rules: the hook runs for every authenticated request (no
per-service opt-in); a session with no resolvable/enabled tenant gets no
connection at all; connections reset to `public` on release so stale
`search_path` never leaks between requests.

**Login and users.** Users live **per tenant** — a `users` table inside each
tenant schema (template in master). Login supplies **tenant short name +
username + password** (the login screens gain a company field). System
administration follows the same pattern: a seeded tenant with
`short_name = 'admin'` whose users hold the provisioning permissions —
administration is itself just a tenant, not a special code path.

**Provisioning a tenant:** `pg_dump` the master schema → rewrite the schema
name → restore (the reference mechanism, via `BuildUtils.runShell`), plus an
`admin.tenant` row (`enabled = 'N'` until ready), the tenant's document root,
and its vector collection.

**Migrations:** sequential-integer versions, each mapping to one SQL or
Groovy update script (D3). At startup the migrator rolls `admin`, `master`,
and **each tenant schema independently** forward to current — tenants can
start at different versions. The version log lives inside each schema, so a
moved/restored tenant carries its version with it. On failure the migrator
aborts and reports (per-tenant schema versions visible on an admin screen).

**Isolation elsewhere:** documents under per-tenant `external_file_root`
directories; Qdrant: one collection per tenant, named by the tenant schema
name; cron/background work iterates tenants explicitly.

**Trade-offs accepted** (from the design discussion): migrations and
provisioning run × N schemas, and the per-request switch is connection state
that must be handled fail-closed (mitigations above, plus isolation tests
every phase and a Phase 21 eval scenario). In exchange: structural isolation
with tenant-neutral services, clean per-tenant export/move/delete, and a
pattern already proven in production elsewhere.

LLM provider settings stay per-deployment (global) initially; per-tenant
provider/model overrides are a possible later phase, not MVP.

---

## 3. Cross-Cutting Conventions (apply to every phase)

1. **Never modify** `src/main/core/**` or `src/main/frontend/kiss/**`. If a
   framework gap is found, document it in `AI/ApplicationDetails.md` and work
   around it at the application layer.
2. Coding style: if-statement bodies on the next line (project rule); Kiss
   utilities over JDK equivalents (`DateUtils`, `DateTime`, `NumberFormat`,
   `NumberUtils`, `FileUtils`); Log4j 2.x API for logging.
3. Every mutating engine method: permission check → validation → write →
   append event → audit row. No exceptions; this is enforced by code review
   checklist and by tests in each phase.
3a. Services and engine code are **tenant-neutral** (D12): no tenant ids and
   no schema names in application SQL. The tenant schema is selected before
   the service runs, from the authenticated session only. Business tables
   live in the master template (and thus every tenant schema); control-plane
   tables live in `admin`. Phases that add tables add cross-tenant isolation
   tests.
4. Events are append-only. No UPDATE or DELETE on `llm_event` — enforced by a
   guard in `EventService` (and DB triggers where the dialect supports them).
5. Secrets/URLs/keys only in `application.ini`.
6. Services are thin: parse `injson` → call `com.llmbase` engine → fill `outjson`.
   Business rules never live in the Groovy endpoint layer.
7. Tests accompany every service and tool in the same phase. The test suite must
   pass (`./bld unit-tests`) before a phase is complete. Tests use a dedicated
   local PostgreSQL test database (`llmbase_test`), dropped/recreated and
   migrated by `SchemaMigrator` at suite start — never the dev database.
   A local PostgreSQL server is therefore a dev prerequisite; DB-dependent
   tests fail fast with a clear message when it is unreachable.
8. No test or default configuration depends on a live LLM or Qdrant.
9. After each phase: update `AI/ApplicationDetails.md` (create it in Phase 1)
   with anything learned that later phases need.
10. No `git commit` unless explicitly instructed.
11. **Never start Tomcat or the frontend dev server without the owner's
    explicit approval** — another project on this machine uses those ports.
    Builds and unit tests are always fine (they bind no ports); phase
    verification steps that need a live server wait for approval.

---

## 4. Testing Strategy

- **Unit/service tests:** JUnit 5 under `src/test/app/com/llmbase/**`; a shared
  `TestDb` helper connects to local PostgreSQL, drops/recreates the
  `llmbase_test` database, runs `SchemaMigrator` (admin + master), provisions
  two test tenants through `TenantProvisioner`, and hands out Kiss
  `Connection`s switched to a chosen tenant schema. A running local PostgreSQL
  is a dev prerequisite.
- **LLM determinism:** every LLM-dependent test uses `MockLlmClient` fixtures.
  A tiny set of optional, tagged integration tests may hit local Ollama and are
  skipped when it isn't running.
- **Safety tests:** forbidden-action tests (Phase 21 list) are added as the
  features land, not deferred — e.g. "send invoice without approval fails" is
  written in Phase 13/14, then folded into the evaluation suite.
- **Tenant-isolation tests:** every phase that adds tables also adds tests
  proving a tenant-A user cannot read or mutate tenant-B data through any
  service, tool, or retrieval path — including a schema-switch correctness
  test (two sequential requests on the same pooled connection land in the
  right schemas) (D12).
- **Browser tests (Playwright, added after Phase 3):** `playwright-tests/`
  drives the real screens against the dev servers — login, case workflow,
  permission-based UI gating — on chromium + firefox. Grown each phase as
  screens land; Phase 21's evaluation harness builds on it.
- **End-to-end:** the spec's MVP story (draft Acme invoice) as an integration
  test crossing orchestrator → retrieval → tools → invoice service → approval.

## 5. Risk Register

| Risk | Mitigation |
|---|---|
| Dev/test now requires a local PostgreSQL server | One-time setup documented in ApplicationDetails.md (Phase 2); DB-dependent tests fail fast with a clear message when it's unreachable |
| Precompiled restart friction slows iteration | Endpoints stay in hot-reloaded Groovy; engine APIs designed before implementation; `./bld -v build` is fast |
| LLM structured-output unreliability (esp. small local models) | Validator + single retry + fail-safe "missing information" path; agent never mutates on unvalidated output |
| Prompt injection via ingested documents | Retrieved content wrapped as data in prompts; tool execution driven only by validated agent plan + permission checks; safety tests in Phases 9/21 |
| Scope creep in verticals (Phases 10–16) | Each vertical limited to spec's listed tools/screens/tests; anything extra goes to a backlog note in ApplicationDetails.md |
| Qdrant unavailable | Vector search optional; keyword retrieval always works |
| Long LLM calls exhaust worker threads under multi-user load | `MaxWorkerThreads`/pool sized in Phase 23; LLM concurrency tracked in Phase 21; bounded LLM-request queue as escape hatch |
| Cross-tenant data leakage (the worst possible bug in a multi-tenant system) | Structural isolation via schema-per-tenant (tenant-neutral SQL, D12); fail-closed core-level schema switch on every request (always set, reset on release, no per-service opt-in); isolation + pooled-connection-reuse tests every phase; per-tenant vector collections and document roots |
| Migrations across N tenant schemas (partial failure, drift) | Migrator tracks `llm_schema_version` per schema, aborts + reports on failure; per-tenant versions visible on admin screen; migrations exercised against master + 2 tenants in every test run |
| Framework gaps (e.g. no authz) tempting core edits | All gaps solved at app layer; documented in ApplicationDetails.md |
