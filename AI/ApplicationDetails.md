# Application Details (LLMBase)

Application-specific notes for this system, built on the Kiss framework.
**The build specification for the current (second) incarnation is
`LLMBase-Spec.md` (repo root).**  The first incarnation's documents
(the ERP specification and description) were removed once the system was
renamed; their still-governing architecture decisions survive in
`LLMBase-Plan.md`.  Generic
Kiss framework knowledge belongs in `AI/KnowledgeBase.md`, never here;
application specifics belong here, never there.

**How this file is maintained (owner's instruction, 2026-07-31).**  Anything
newly learned that is specific to THIS application — as opposed to the generic
Kiss framework — is written here, as it is learned.  This file states the
application's **current state**; it is not a history.  Correct or replace the
section that has become wrong rather than appending a dated entry describing
the change.  (The Phase Log below the M2 line is the pre-existing historical
record of how the system was built; leave it as it stands and do not extend it.)

## Overview

A self-building application kernel: an LLM, an embeddings LLM, and PostgreSQL,
plus chat (persistent conversations + memories), multi-tenancy, users/roles,
and auditing.  The application itself — entities, forms, navigation — will be
BUILT by natural-language instruction (LLMBase-Spec.md phases M3+); every build
instruction is stored (English + compiled ops) and replayable.  Deterministic,
auditable code — never the LLM — executes every change.

**M2 (the Strip) is complete**: all first-incarnation domain modules (cases,
facts, events, documents, CRM, projects, time, invoicing, accounting,
applicants, HR, procedures, approvals, graph, panels, import) were removed;
the tenant migration stream was re-baselined to a single kernel V001.

## Implementation Map

```text
Engine (compiled Java):    src/main/precompiled/com/llmbase/**   (package com.llmbase.*)
                           requires ./bld -v build + server restart after changes
Web-service endpoints:     src/main/backend/services/llmbase/**  (package services.llmbase)
                           hot-reloaded; thin wrappers over the com.llmbase engine
Schema/seed files:         src/main/backend/scripts/llmbase/**   (from Phase 2)
Screens:                   src/main/frontend/screens/llmbase/**  (Shell + sub-screens)
Routes:                    src/main/frontend/routes.js          (/llmbase shell + /llmbase/* sub-screens)
Tests:                     src/test/core/com/llmbase/**          (JUnit 5; ./bld unit-tests)
Configuration:             src/main/backend/application.ini     (LlmBase* keys, [main] section)
                           typed access via com.llmbase.Config
```

## The Kiss framework

Kiss is `libs/Kiss.jar`; its source is in the canonical Kiss repository.  `src/main/frontend/kiss/`,
Kiss's files in `src/main/frontend/lib/` and `AI/KnowledgeBase.md` are unpacked from it by `bld` and
are not in git (after a fresh clone run `./bld libs`).  Never edit them; a change to Kiss is made in
Kiss.  To upgrade, run `./upgrade-kiss <this directory>` in the Kiss repository.
`src/main/precompiled/Tasks.java` has only the port block, the database drivers, and the cleaning of
the manual's build products.

## Key Decisions

- **Deployment target: cloud server, multiple simultaneous browser users**
  (owner's requirement). WAR on Tomcat behind a TLS-terminating reverse proxy;
  concurrency guards on approvals/billing/procedure runs; worker-thread and
  DB-pool sizing addressed in Phase 23. See LLMBase-Plan.md D10.
- **Multi-tenant via schema-per-tenant** (owner's decision): `admin` control-plane schema (`organization`, `tenant` with
  `tenant_id char(36)` = the tenant's schema name, unique `short_name` typed
  at login, `enabled`, unique `external_file_root`), `master` template schema,
  and one modified-UUID-named schema per tenant (movable across database
  servers). Services are tenant-neutral: after authentication the request's
  connection gets `set search_path to <tenant-schema>` (reset on release);
  no tenant ids or schema names in application SQL. Users live per tenant;
  login = tenant short name + username + password. Tenant administration is a
  special case: the `admin` tenant is created automatically on first startup
  (`TenantProvisioner.ensureAdminTenant`; first login from
  `LlmBaseAdminUser`/`LlmBaseAdminPassword`) and exists solely to administer
  tenants and its own users. **Any** user of the `admin` tenant may administer
  tenants — membership is the gate, not a permission — and no other tenant's
  users can. **No Hibernate / no ORM in LLMBase** — systems built this way
  usually hang the schema switch on an ORM hook; this one implements the same
  `set search_path` behavior natively in the Kiss database layer (see
  LLMBase-Plan.md D12 "The Kiss hook").
- **Database: PostgreSQL** for dev, test, and production (owner's decision).
  The repo still runs the Kiss sample's SQLite until Phase 2 performs the switch
  (`llmbase` dev database, `llmbase_test` test database, migration runner,
  baseline recreating `users`/`phone`). See LLMBase-Plan.md D3.
- **Schema migrations** (owner's decision): sequential integer versions —
  never version-control commit numbers — each mapping to one update script,
  `.sql` or `.groovy` (`V001__baseline.sql`, `V007__backfill.groovy`), in
  `src/main/backend/scripts/llmbase/schema/`. Version log lives **inside each
  schema** (travels with a moved/restored tenant). At startup the migrator
  rolls `admin`, `master`, and every tenant schema forward independently —
  tenants can be at different versions. See LLMBase-Plan.md D3.
- **Package namespace `com.llmbase`** — never `org.kissweb.*` (framework namespace).
- Deterministic engine logic lives in precompiled; endpoints stay thin so most
  iteration keeps hot reload.
- LLM access only through the (Phase 4) `com.llmbase.llm.LlmClient` adapter over
  the framework's `org.kissweb.llm.*` classes; `mock` provider is the default.
- Backend language: Groovy for endpoints, Java for the precompiled engine.

## Naming (the system is LLMBase)

The system took its current name on 2026-08-22, when the second incarnation had
generalized it from an ERP into a kernel for any database-oriented application.
Everything carries that name:

- **Named for the system:** the Java package (`com.llmbase`), the two classes carrying the
  old name (`LlmBase`, `LlmBaseConnectionPreparer`), every `application.ini`
  key prefix (`LlmBase*`), the backend service / script / screen / test
  directories (`services/llmbase`, `scripts/llmbase`, `screens/llmbase`,
  `src/test/core/com/llmbase`), the permission strings (`llmbase.read` …), the
  route root and shell ids (`/llmbase`, `/llmbase/*`, `llmbase-screen-area`,
  `llmbase-nav-*`), the client-side state keys (`llmbasePermissions`,
  `llmbaseChatHistory`), and all live documentation.
- **Stored permissions were migrated**, not just re-declared:
  `V004__rename_permissions.sql` (tenant stream) re-prefixes every
  `llm_role_permission.permission` row that does not already carry the current
  name, so a tenant built under the earlier naming keeps working.  It is a
  no-op for tenants created since (V001 seeds the current names).
- **The databases** are `llmbase` (dev) and `llmbase_test` (recreated by
  `TestDb` on every run).  Both were renamed on 2026-08-22 along with
  everything else; `DEPLOYMENT.md` and `application.ini.sample` tell a fresh
  installation to create `llmbase`.
- **The first incarnation's documents** were reviewed on 2026-08-22: the ERP
  specification and the marketing description were removed as no longer
  applicable, and its architecture decisions were kept as `LLMBase-Plan.md`
  because D1-D12 still govern this system.
- **The working copy** was moved to `GitHub.blakemcbride/LLMBase` when the
  project was published.
- **No trace of the former name remains** in the repository, the configuration,
  or the databases — by the owner's instruction (2026-08-22).


**Version control (2026-08-22).**  The system moved to the public GitHub
repository **`blakemcbride/LLMBase`**, which is now the sole source of truth,
with a single initial commit.  The project was then **deleted from the private
Subversion server** (only this project — the other projects in that repository
were untouched) and the local `.svn` working-copy metadata was removed, so this
directory is now a plain git working tree.  A portable dump of the old
Subversion history was kept outside the repository before the deletion.

**`src/main/backend/application.ini` is no longer in version control** — it
holds the database password, the field-encryption key, and the first
administrator's password.  The committed
file is `application.ini.sample`; a new deployment copies it and replaces
every `CHANGE-ME` / `GENERATE-ME` value.

**No references to the owner's other systems (2026-08-22).**  Before
publication, every mention of the commercial system whose schema-per-tenant
design informed D12 was removed from this repository — from these notes, from
`LLMBase-Plan.md`, from the `Login` / `TenantProvisioner` / `TenantRegistry`
comments.  The design rationale survives in neutral wording.

**The manual (2026-08-22).**  `manual/` is the **LLMBase user manual** (LaTeX:
`manual.tex` + `chapters/*.tex`, built with `make` — 50 pages, 5 parts, 12
chapters, 3 appendices).  It was moved here from `user-manual/` when the Kiss
framework's own manual, which previously occupied `manual/`, was removed from
this repository: that manual documents the framework, not this application, and
it lives in the Kiss repository and at kissweb.org.  The PDF is a build product
and is never committed.  `./bld clean` and
`realclean` also remove its build products.  Note that `AI/KnowledgeBase.md`
still describes the stock Kiss arrangement (framework manual + JSDoc generated
from `manual/`); that is the generic framework description and is correct for
Kiss generally, but this repository does not carry those framework documents.

## Application Route Map

```text
/                       home: the shell on desktop, mobile/page1 on small screens
/llmbase                full-body shell (screens/llmbase/Shell), region
                        'llmbase-screen-area'
/llmbase/dashboard      system status (Health.status: version, both LLMs with live
                        reachability, database, server time)
/llmbase/chat           chat workspace (system questions, remember/recall)
/llmbase/memories       remembered information (user + tenant scopes; add/edit/forget)
/llmbase/observability  LLM/tool counters + live safety checklist (llmbase.admin)
/llmbase/users          tenant user + role management (llmbase.user.admin)
/llmbase/llm-settings   per-tenant LLM provider setup (llmbase.admin)
/llmbase/audit          audit trail         (llmbase.admin)
/llmbase/tenants        tenant provisioning (admin tenant only — membership is the gate)
/llmbase/password       change own password (every user)
/llmbase/app/:form      a built form (the generic DynamicForm screen)
```
Nav buttons for Users/Audit/etc. are hidden without the matching permission
(display only — the server enforces every permission regardless).  The `admin`
tenant is a special case: its users see ONLY Tenants + Users (all business
screens hidden), and the Tenants button shows for admin-tenant users only.

## Chat Screen (`screens/llmbase/Chat`)

One screen, **two independent dialogues**, chosen by the Build-mode checkbox
(hidden without `llmbase.admin`): Use mode talks to the agent
(`services/llmbase/Agent.ask`), Build mode instructs the builder
(`services/llmbase/AppBuild.propose` → Apply/Discard).

Each mode keeps its **own history**, and both survive navigating away and back
— and a reload.  They live in one `Utils.saveData('llmbaseChatHistory', ...)`
record (`AppState`, so per browser tab; `Server.logout()` clears it) holding,
per mode, `{transcript, conversationId, evidence, planWasPending}` plus the
selected mode, written through on every change:

- The **transcript** shown is always the current mode's; switching modes swaps
  it and never interleaves the two.
- **Use mode's `conversationId`** is persisted with its transcript, so the
  server-side turns the agent replays stay in step with what is on screen (a
  screen load no longer starts a new conversation).  Build mode has no
  server-side conversation — `AppBuild.propose` is stateless, and continuity
  there comes from the catalog.
- The **evidence grid** follows the transcript being shown (Build mode produces
  none).
- A compiled-but-unapplied **plan is deliberately NOT persisted** (the catalog
  it was compiled against can change while the user is elsewhere).
  `planWasPending` records that one was outstanding, and on return the builder
  says the plan is gone and to send the instruction again.  Apply/Discard show
  only while Build mode is displayed.

**Clear** empties the mode being shown, after a `Utils.yesNo` confirmation, and
leaves the other mode untouched.  In Use mode it also drops the
`conversationId`, so the next message starts a fresh server-side conversation
and the agent replays nothing (the old `llm_conversation_turn` rows remain —
they are append-only audit).  Memories are unaffected.

## UI Convention: default focus (owner's instruction, 2026-08-01)

Every screen and data-entry window that takes input opens with the cursor
already in its FIRST control — no click needed before typing.  Two framework
hooks do it, and both must be used when adding a screen or a popup:

- **Screens** — the route's `focus:` id in `routes.js` (`Utils.loadPage` focuses
  it after the screen's JS loads).  Currently: chat → `chat-input`, audit →
  `audit-actor`, llm-settings → `lls-provider`, password → `cp-current`.
  Grid-only screens (Dashboard, Memories, Users, Tenants, Build Log,
  Observability) have no input control and set nothing.
- **Popups** — the second argument of `Utils.popup_open(id, focusCtl)`.
- **The built-application screen** sets its own (its controls are data): the
  scope dropdown when the form is scoped, else the search box; its editor
  focuses the first field that is not display-only `datetime`; its assignment
  popup focuses the first checkbox.

Two popups deliberately focus the first control the user would CHANGE rather
than the literally-first one, which predates this instruction: the Users editor
focuses `ue-password` when editing (username is fixed) and the Memories editor
focuses `me-value` when editing (`me-key` when new, skipping the scope
dropdown, which has a good default).

This convention is also what makes the browser tests reliable: a focused first
control is the signal that a screen's JS has RUN (the HTML is in the DOM
earlier), so `helpers.login()` waits for `#company` to be focused before
filling — without it, fills can land in a control the screen is still
rebuilding.

## Built Screens (`screens/llmbase/DynamicForm`)

ONE generic screen renders every built form from `AppData.describeForm`.  It
has two shapes, chosen by the form's catalog definition:

- **Plain list** — search + grid of every record + New/Edit/Delete popup (+ an
  Assign button when the entity is on the `from` side of a relationship).  A
  many-to-one `reference` field renders as a dropdown INSIDE the popup.
- **Scoped ("select the client first")** — the form names one of its entity's
  `reference` fields as its **scope field** (`app_form.scope_field_id`, tenant
  migration V003).  That reference then renders on the SCREEN, above the grid,
  as the first thing the user selects: until one is chosen the grid is empty
  and New/Search are disabled; choosing a parent lists only that parent's
  records (`AppData.list` with `scopeField`/`scopeValue` →
  `DynamicDataService.list`, which accepts only an active reference field and
  binds the value); saving files the record under the selection.  Being
  implied for every record on the screen, the scope field appears in neither
  the grid nor the popup.

Ops: `define_form`'s optional `scope_field`, and `set_form_scope {form, field}`
to scope (or, with an empty `field`, unscope) a form that already exists — the
op that fixes a screen built before the user described the behavior.  The
validator requires an active `reference` field of the form's entity (a text or
lookup field is refused).  The scope is part of the canonical catalog
(`CatalogJson.describe` → ` scope=<field>`), so replay/transfer reproduce it.
`Prompts.compileBuildOpsSystem` teaches the pattern explicitly, including that
putting the reference in the form's field list INSTEAD is the wrong answer for
these requests.

## Endpoints

- `services/llmbase/Health.ping` — unauthenticated liveness check (registered via
  `MainServlet.allowWithoutAuthentication` in `KissInit.groovy`); returns only
  `ok` + version.
- `services/llmbase/Health.status` — authenticated; version (with the svn
  revision as `revision` when running from a working copy), database type,
  server time, and per-tenant `llm` + `embeddings` blocks, each
  `{configured, provider, model, up, detail-when-down}` — reachability is
  probed live per provider (`com.llmbase.llm.ProviderProbe`: mock always up,
  ollama via its version endpoint, cloud providers via their models endpoint
  with the saved key).

## Configuration Keys (application.ini [main])

There is no installation-wide LLM provider or fallback: every tenant configures
its own chat AND embeddings providers on /llmbase/llm-settings, and both are
required (`TenantLlmSettings.validate`; `LlmClients` refuses an incompletely
configured tenant).  Keys: `LlmBaseTimeoutSeconds`, `LlmBaseMaxTokens`,
`LlmBaseTemperature` (defaults for the per-tenant numeric knobs),
`LlmBaseVectorEnabled` (pgvector-backed semantic memory recall; per-tenant
embeddings settings supply the provider/model), `LlmBasePromptLogging`
(off|metadata|full), `LlmBaseExternalLlmAllowed`, `LlmBaseSeedDevTenants`,
`LlmBaseAdminUser`/`LlmBaseAdminPassword`. All optional; defaults in
`com.llmbase.Config`.
Reminder: empty ini values must be `Key = ""`, never bare `Key =`.

## Database Setup (one-time, dev machine)

```sh
psql -U postgres -c "create database llmbase owner postgres"
```
`application.ini` points at `llmbase` (localhost:5432).  On this machine the
application connects as `postgres`/`postgres` (see the note below); a fresh
deployment should use a dedicated role instead, per `DEPLOYMENT.md`.  The schema
(admin + master + tenants) is created/updated automatically at startup by
`SchemaMigrator` from `KissInit.init2()`; with `LlmBaseSeedDevTenants = true`
the dev tenants `admin` and `demo` (user `kiss` / `password` each) are seeded.
Tests drop/recreate `llmbase_test` themselves.

## Multi-Tenant Runtime (how it works here)

- `admin` schema: `organization`, `tenant` (tenant_id char(36) = schema name,
  unique `short_name` typed at login, `enabled`, unique `external_file_root`),
  `login_errors`.  `master` schema: the tenant template.  Tenant schemas:
  modified UUIDs (`TenantId.generate()` — first char always a letter).
- Request flow: `ProcessServlet` authenticates → the registered
  `LlmBaseConnectionPreparer` (core hook `RequestConnectionPreparer`, registered
  in `KissInit.groovy`) switches the request's connection to the session's
  tenant schema (`Connection.setSchema`, which also provides the per-schema
  SchemaGraph for QueryBuilder) → the tenant-neutral service runs → on
  connection close, `release()` resets to `public` (rollback + SET + commit so
  pool checkin can't undo it).  Fail-closed: authenticated session without a
  resolvable enabled tenant aborts; unauthenticated-allowed calls get `public`
  only.
- Login = company (tenant short name) + username + password
  (`Login.groovy`; reads the extra field via `ProcessServlet.getInjson()`).
  The tenant lands in `UserData` under `llmbase.tenantId`.  `checkLogin`
  re-validates user AND tenant every ~2 minutes.  Failed logins are recorded
  in `admin.login_errors` (best-effort).
- Provisioning (`TenantProvisioner.createTenant`) creates the schema and runs
  the tenant script stream (NOT pg_dump-from-master, deliberately: the
  versioned scripts are the template definition, so a new tenant is born
  identical to master and at the current version; `pg_dump --schema=<uuid>`
  remains the tool for MOVING a tenant between servers).
- Migrations: two streams under `scripts/llmbase/schema/` — `admin/` (control
  plane) and `tenant/` (template, applied to master + every tenant).  Version
  log `llm_schema_version` inside each schema.  A stream directory that is
  missing or empty aborts the migration loudly (before anything is created) —
  a misresolved script root must never silently half-create a fresh database.  Non-request connections (cron,
  `ProcessServlet.getConnection()`) are NOT tenant-switched — they must call
  `TenantSchema.use()` themselves.
- Core framework additions made for this (generic, flagged for upstreaming to
  Kiss): `org.kissweb.restServer.RequestConnectionPreparer` (new interface),
  `MainServlet.setRequestConnectionPreparer()` + `release()` call in
  `closeConnection()`, and the `prepare()` invocation in
  `ProcessServlet.run2()` after auth, before dispatch.

## Browser Tests (Playwright)

`playwright-tests/` holds the UI suite (`@playwright/test` pinned to 1.57.0 to match the browsers in
`~/.local/share/ms-playwright`; chromium + firefox projects; HTML reporter).
Run on demand against the dev servers (8100/8101 must be up):

```sh
cd playwright-tests
npm run test:chromium     # fast pass
npm run test              # chromium + firefox
SLOW_MO=400 PLAYWRIGHT_BROWSERS_PATH=$HOME/.local/share/ms-playwright \
    npx playwright test --headed --project=chromium   # watch it
```

Covered (kernel suite: smoke, chat, memories): tenant login (good + bad
company), dashboard system status, permission-based UI gating (admin vs demo
vs a readonly user created through the Users screen — remember to fill BOTH
password fields, `#ue-password` and `#ue-password2`), observability counters,
chat system-knowledge answers, remember/recall through chat with
memory-evidence navigation, and Memories add/edit/forget.  Built-app specs
(`dynamic-form`, `scoped-form`) build a uniquely-named app through the API and
then drive it by mouse — the scoped-form spec covers the master selector
(screen inert until a parent is chosen, per-parent grid, no parent dropdown in
the popup, new records filed under the selection).  `focus.spec` asserts the
default-focus convention (login, the kernel entry screens, the file-chooser and
new-tenant windows, and the built screen + its editor).  Tests leave data
behind in the dev db (timestamped memories; a `uiviewer` readonly user in
demo) — acceptable for dev.
**Firefox is not installed on this machine** (`~/.local/share/ms-playwright`
has chromium only), so the firefox project fails to launch on every spec; run
`npm run test:chromium` unless the browsers have been reinstalled.
Test-authoring notes: after navigating to a screen, wait for
`#<grid-id> .ag-root-wrapper` before clicking (signals the screen's JS has
bound its handlers); popups/components carry their HTML ids onto the real
inputs, so `page.fill('#id', ...)` works directly.  The Memories grid shows
keys with spaces (`playwright color`), not the stored snake_case key.

The Chat screen has no grid to wait on, so `helpers.openChat(page)` waits for
`#chat-input` to be **focused** — Chat.js focuses it as its last act, so that is
the "handlers are bound" signal.  Without it, a `fill`+`click` can land while
the HTML is in the DOM but Chat.js has not run, and the click is silently
dropped.  Use it everywhere instead of `waitForSelector('#chat-input')`.
Because the Chat transcript now persists across navigation, a test must never
assert "the transcript contains X" to mean "the new answer arrived" — earlier
text matches instantly.  `builder.spec` waits on the Apply button appearing and
on the *count* of `Applied (build #n)` lines increasing.

**The demo tenant is configured with a live cloud provider, not the mock**
(check with `LlmSettings.getSettings`; currently `openai` / `gpt-5.6-luna`), so
every chat/builder browser test is subject to model nondeterminism no matter
what the spec comments say.  The known intermittent failure is `builder.spec`'s
`I assign <A>s to <B>s.` sentence: the model sometimes returns zero ops and the
build is refused with "I could not turn that into build operations" (reproduce
straight against `AppBuild.propose` with curl — no browser involved).  Retries
absorb it; a red builder run on that step is not a regression.

## Running Tests

There is no `bld test` task in this repo. The working procedure:

```sh
./bld unitTests    # builds work/KissUnitTest.jar (a JUnit ConsoleLauncher bundle)
java -cp "work/KissUnitTest.jar:tomcat/lib/servlet-api.jar:work/exploded/WEB-INF/lib/*" \
     org.junit.platform.console.ConsoleLauncher execute \
     --select-package com.llmbase --select-package org.kissweb
```

Notes: `--scan-classpath` finds nothing (it scans directories, not jars) — use
`--select-package`. The extra classpath entries are required: the test jar
alone lacks the servlet API and log4j, which several framework (oauth) tests
need; without them 9 tests fail on `NoClassDefFoundError`.

## Security Model (Phase 3)

- Roles/permissions/audit live **inside each tenant schema** (`llm_role`,
  `llm_user_role`, `llm_role_permission`, `llm_audit`) — per-tenant structurally.
  The kernel baseline (V001) seeds roles `tenant_admin`, `staff`, `readonly`.
  Permission constants: `com.llmbase.security.Permissions` — the kernel set is
  `llmbase.read`, `llmbase.write`, `llmbase.admin`, `llmbase.tool.execute`,
  `llmbase.user.admin` (builder/per-entity permissions arrive in later phases).
- Effective permissions load at login into `UserData` (`llmbase.perms`) and
  refresh in `checkLogin` (~2 min), so role changes take effect quickly.
- Every mutating engine method takes a `com.llmbase.security.Actor` and calls
  `actor.require(db, permission)` first (denials are audited + abort), then
  writes, appends the event, and records an `llm_audit` row.  Read endpoints
  check `llmbase.read`.  Audit writes are best-effort (logged on failure).
- Tenant administration is **not** a permission: `TenantAdmin` gates every method
  on the caller's tenant being `admin` (`TenantProvisioner.ADMIN_SHORT_NAME`), so
  any admin-tenant user can administer tenants and no other tenant's users can.
- The `admin` tenant is created unconditionally on first startup by
  `TenantProvisioner.ensureAdminTenant` (idempotent/self-healing), independent of
  the dev `Seeder`; its first login comes from `LlmBaseAdminUser` /
  `LlmBaseAdminPassword` (no login created until the password is set).
- New-tenant provisioning creates a first user with the tenant_admin role
  (`TenantProvisioner.createTenant(db, short, name, enabled, user, password)`).

## LLM Layer

All model access goes through `com.llmbase.llm.LlmClient` (`LlmClients.get()`).
Kernel operations: **classifyIntent** (question | system_question | remember |
unknown) and **renderUserAnswer**; the builder operation (compileBuildOps)
arrives with LLMBase-Spec.md M5.  `AbstractLlmClient` adds validation with one
retry (feedback appended), the external-provider guard (business text refused
to non-local providers unless the tenant recorded consent on its LLM Settings
screen, or `LlmBaseExternalLlmAllowed`), and prompt logging per
`LlmBasePromptLogging`.  Prompts live in `Prompts.java` (system preamble
carries the prompt-injection defense).  `MockLlmClient` is deterministic:
fixtures via `register(operation, inputContains, response)` + rule-based
fallbacks, so the app runs and all tests pass with no LLM.

**Per-tenant provider selection:** each tenant configures its own
provider — mock | ollama | openai | anthropic | openrouter — in the
`llm_settings` row of its schema (kernel baseline V001; loaded by
`TenantLlmSettings`), edited on the `/llmbase/llm-settings` screen
(`services/llmbase/LlmSettings.groovy`: status/getSettings/saveSettings/
testSettings; llmbase.admin; API keys are write-only, never returned).  The
connection preparer warms a per-tenant client cache
(`LlmClients.ensureLoaded`); `LlmClients.get()` returns the current tenant's
client.  There is no installation-wide fallback, and a valid configuration
needs BOTH sections — chat and embeddings (`TenantLlmSettings.validate`): an
unconfigured or partially configured tenant gets `LlmNotConfiguredException`
(a subclass of `LlmException`, so graceful fallbacks still degrade); the
shell checks `LlmSettings.status` at login and
chat catches the `llmSetupRequired` flag — both send an administrator to the
settings screen.  Provider clients: `OllamaLlmClient` (per-tenant server URL
/ model / timeout via `Ollama.chat`), `OpenAiLlmClient` (reasoning models —
o-series/gpt-5 — detected by name; no temperature for them; models OpenAI
serves only on its responses endpoint, such as the codex models, need no
setting here — the framework class switches endpoints itself),
`AnthropicLlmClient` (maxTokens + temperature), `OpenRouterLlmClient`
(OpenRouter model ids like `anthropic/claude-sonnet-4.5`).  The Kiss cloud
classes own their request envelope, so the operation's system prompt is
prepended to the user prompt.  `llm_settings` also carries the independent
embeddings provider (mock | ollama | openai + model/url/key) used by semantic
memory recall (`Embeddings.embed`; mock yields deterministic pseudo-vectors for
offline dev/tests); dev seeding (`Seeder`) writes mock/mock so a fresh
database works with no LLM server.

## Phase Log

Entries below the M2 line describe the FIRST incarnation; much of what they
reference was removed by the Strip and survives only in Subversion history.

- **Post-plan (2026-07-23, after r6965): "Edit employees" opens the form
  (owner's live transcript: a form built without a nav button was
  unreachable by conversation — "Edit employees" answered from memories,
  "How do I run it?" answered with capabilities).  494/494 JUnit + 28/28
  Playwright green.**  planDataAction gained action **open**
  (prompt + MockDataPlanner OPEN grammar "open|edit [the] X [form|screen|
  records]", resolving record types AND forms by name/label);
  `AgentOrchestrator.answerOpen` answers deterministically — names the nav
  button when one exists, or says the form has no button yet and how to add
  one, or (no form at all) gives the exact Build-mode instruction — with an
  "Open: <label>" evidence row of type `form` that Chat double-click
  navigates to `/llmbase/app/<form>`.  Because the live provider classified
  "Edit employees" as a plain question, `answerQuestion` now rescues
  data-shaped messages through the deterministic check before the memory
  flow can answer "nothing remembered" (actor threaded through
  answerQuestion for it).  Build-mode Apply note now warns when define_form
  was applied without add_nav_item ("The form has NO navigation button
  yet...").  Tests: UseModeTest editPhrasesOpenTheForm (incl. the
  question-misclassification rescue) + openWithoutAFormGivesBuildGuidance;
  usemode.spec drives "Edit the <entity>s" → evidence dblclick → form in
  the browser.  Docs + manual updated (manual: 50pp, 0/0/0).

- **Post-plan (2026-07-23): User manual rewritten for the builder (owner
  request; closes the M10 deferral).  The PDF is a build product and is NOT
  stored in the repository (owner requirement).**  `user-manual/` restored
  from the M2 deletion and rewritten: same book design (11pt twoside
  openright, mirrored margins, fancyhdr running heads, makeidx, hyperref)
  under the new title "LLMBase — User Manual".  Five parts /
  12 chapters + 3 appendices: The Idea (philosophy, getting started),
  Building (the build conversation incl. the canonical narrative and
  destructive-op confirmation; record types & field types incl. encrypted
  fields/lookups/references; forms & navigation), Using (records via forms
  and conversation with the no-value-leak guarantee, the assistant, memories
  incl. semantic recall), Sharing & Replay (export file, initial
  functionality, import into existing, exact vs reinterpret, worked
  example), Administration (tenants incl. Delete/Export/Import, users/roles,
  LLM settings, audit/observability/safety checklist); appendices: build-op
  reference, permission reference, glossary.  13 obsolete ERP chapters
  svn-removed; 7 new chapters added.  Build: `make` in user-manual/
  (pdflatex ×3 + makeindex) — 50 pages, 0 errors, 0 undefined references,
  0 overfull boxes.  manual.pdf and all intermediates are excluded via BOTH
  `.gitignore` and a new `svn:ignore` property on user-manual/.

- **Post-plan (2026-07-23, addendum 2): File-based export/import (owner:
  "I do not want to paste... I want to browse and select an export file").
  492/492 JUnit + 28/28 Playwright green.**  Export Tenant (Tenants screen)
  and Export Build Script (Build Log) now DOWNLOAD
  `<shortname>-functionality.json` via `DOMUtils.downloadFile`; every import
  point is a browse/select `file-upload` control read client-side
  (`uploadFile(0).text()` → JSON.parse, with a not-a-build-script check):
  New Tenant's "Initial functionality", Tenants → Import Script, and Build
  Log → Import Build Script.  transfer.spec/replay.spec drive the file
  flows for real (Playwright download events + setInputFiles).
  ALSO this session: the owner live-tested the new tenant Delete button and
  deleted the `demo` and `live` tenants (audit-confirmed, working as
  designed) — `demo` reseeds automatically on backend restart
  (LlmBaseSeedDevTenants); `live` (the real-Ollama verification tenant) is
  gone and can be recreated via TenantAdmin + LLM Settings if wanted; the
  owner's `test` tenant was left untouched.  Ops note: running `npx
  playwright` outside playwright-tests/ silently installs a mismatched
  playwright version — always run from playwright-tests/.

- **Post-plan (2026-07-23, addendum): "Export Tenant" on the Tenants screen
  (owner expected the export there, not only inside each tenant's Build
  Log).**  New `TenantAdmin.exportScript(tenantId)` (admin-tenant gated,
  audited 'tenant.exportScript'): switches to the target schema, exports,
  restores — the administrator pulls any tenant's functionality WITHOUT
  logging into it.  Tenants screen: Export Tenant button + copyable-script
  popup (disabled for the admin row, like Import/Delete).  The owner's full
  workflow: Export Tenant → copy script → New Tenant ("Initial
  functionality" paste — relabeled from "Build script") or Import Script
  into an existing unbuilt tenant.  `transfer.spec.js` reworked to run that
  exact flow through the UI (Export Tenant popup asserted data-free →
  Import Script into existing tenant B).  28/28 Playwright green.

- **Post-plan (2026-07-23): Functionality transfer WITHOUT data (owner
  request: export a tenant's built functionality and give it to another
  tenant without sharing data).  492/492 JUnit + 28/28 Playwright green.**
  The build script was already data-free by design (D-M2/M3: it stores the
  English + normalized ops, never records); what was missing was importing
  into an EXISTING tenant, and a code-level proof of the no-data guarantee.
  New `ReplayService.importScript(db, actor, script, mode)` (shared by
  provisioning); `AppBuild.applyScript` gained replayMode; new
  `TenantAdmin.importScript(tenantId, script, replayMode)` (admin-tenant
  gated, audited 'tenant.importScript') — the administrator pushes a script
  into any existing tenant.  UI: Tenants screen "Import Script" button
  (popup: paste + exact|reinterpret; disabled for the admin row) and Build
  Log screen "Import Build Script" (a tenant's own admin importing a script
  they were given; reloads on success).  Import requires the target's build
  log to be empty (no catalog merging); the target keeps its users/memories
  and gains the application EMPTY.  Tests: `FunctionalityTransferTest` —
  the export contains the functionality (entities, encrypted-field flags,
  lookup choices, relationships) and PROVABLY none of the data (record
  values, encrypted ciphertext '$KC1$', memory values, conversation text
  all absent); an existing tenant with its own user + memory receives the
  identical catalog with all-empty d_* tables, its own state intact, and
  the source unchanged; a tenant that has built is refused.
  `transfer.spec.js` — the owner's exact flow in the browser: tenant A
  builds + enters a record, admin pushes the exported script to existing
  tenant B via Tenants → Import Script, B's form shows the app EMPTY (A's
  record provably absent) and B enters its own records; both probe tenants
  deleted at the end.

- **Post-plan (2026-07-23): TOTAL tenant deletion (owner request: create/
  enable/disable existed; deletion with an "Are you sure" popup added).
  489/489 JUnit + 26/26 Playwright green.**
  `TenantProvisioner.deleteTenant(db, tenantId)`: drops the schema CASCADE
  (everything the tenant ever held), deletes the admin.tenant row and the
  organization row (unless another tenant shares it — orgs are
  found-or-created by company name), reloads the registry, and clears the
  tenant's LlmClients/Catalog cache entries.  The administration tenant can
  NEVER be deleted — enforced in the engine, not just the endpoint.
  Sessions of a deleted tenant die fail-closed (the preparer no longer
  resolves their tenant).  `ReplayService.provisionTenant`'s failure cleanup
  now uses this one shared deletion path.  `TenantAdmin.delete` endpoint
  (admin-tenant gated, audited — and TenantAdmin now restores the caller's
  schema before auditing, fixing a latent M7 bug where tenant.create's audit
  row was silently dropped on the public schema).  Tenants screen: Delete
  button (disabled for the admin row) behind a strongly-worded Utils.yesNo
  ("PERMANENTLY delete ... cannot be undone ... disable instead").  Tests:
  `TenantDeleteTest` (schema/control-plane/registry all gone, shared
  organizations survive until their last tenant, admin-tenant refusal at
  engine level, unknown-tenant rejection); `replay.spec.js` REWORKED to be
  self-contained and constant-size — it was exporting and replaying demo's
  ever-growing build history (each suite run slower until timeout); now it
  builds in a fresh source tenant, provisions the copy from the pasted
  script, uses it, then DELETES BOTH tenants through the real popup and
  proves the deleted tenant's login is dead — the suite no longer
  accumulates tenants at all.

- **Post-plan (2026-07-23): Cross-tenant isolation audited, hardened, and
  PROVEN IN CODE (owner requirement: "no way for one tenant to see or change
  anything on another tenant" — via code, not LLM instructions).  485/485
  JUnit + full Playwright green (isolation.spec on both browsers).**
  Audit walked the whole chain: session→tenant binding (Login stores the
  tenant id in server-side UserData; nothing in any request names a tenant
  or schema), the core preparer hook (prepare() after auth/before dispatch,
  fail-closed; release() resets to public on every checkin), all
  schema-qualified SQL (admin control plane only, membership-gated or
  startup), every identifier-concatenation site (all catalog/validated
  sources; values parameterized), ThreadLocal current tenant, and cache
  keying (Catalog by schema, LlmClients by tenant id, Kiss PK metadata by
  schema since the M2 core fix).  Hardening: (1) GENERIC core fix flagged
  for upstreaming — ProcessServlet's requiresAuthentication()==false branch
  was missing `return` after loginFailure (unreachable here since a
  database is configured, but fail-closed now); (2) the connection preparer
  REFUSES to run any request while C3P0 statement caching
  (DatabaseMaxStatements/...PerConnection) is configured — pooled prepared
  statements pin unqualified names to the schema active at prepare time,
  which would silently cross tenants (testable via
  LlmBaseConnectionPreparer.statementCacheProblem); (3)
  TenantProvisioner's create-schema DDL now passes TenantSchema.validated
  (server-generated anyway); (4) JVM-wide tool metrics collapse dynamic
  names to app.*.<action> so one tenant's entity names never show on
  another tenant's Observability screen (full names stay in the per-tenant
  llm_tool_call).  Proof: `TenantIsolationTest` — SAME entity name and SAME
  record ids in two tenants never cross (list/get/update by shared id,
  catalog, build log independence, dynamic tools unresolvable across
  tenants + per-tenant tool catalogs, memories/conversations invisible
  across tenants even for the same username, identifier/dot sanitization,
  ThreadLocal check across threads, statement-cache refusal); and
  `isolation.spec.js` — two live HTTP sessions (demo + admin tenant): every
  AppData/AppBuild endpoint against a foreign entity fails, nav/log/export
  never mention it, and the record is untouched.  Isolation model
  documented in docs/Architecture.md ("Tenant isolation — enforced by code,
  not convention").

- **M10 (2026-07-22): Documentation.**  docs/ recreated for the builder:
  `Architecture.md` (kernel layout, the build pipeline, runtime, tenancy),
  `Builder.md` (the canonical conversation, field types, op reference,
  identifier rules, replay), `AdminGuide.md` (tenants, roles, LLM settings,
  the encryption key, observability/safety checklist).  README's start-here
  table links them; DEPLOYMENT.md was already rewritten (M2/M3).
  SafetyCheck reviewed — kernel items + the M3 encryption-key item.
  LLMBase-Spec.md §8 phase headers now carry DONE markers (M1–M10).
  **Deferred for the owner: a full LaTeX user manual** (the first
  incarnation had one; recreating it is an owner-priced artifact), and
  M11+ (validations, computed fields, per-entity permissions, reports,
  workflow — the growing op vocabulary).

- **M9 (2026-07-22): Use mode over built apps — "Add a courier named Bob"
  works conversationally.  478/478 JUnit + full Playwright green (replay
  spec retried once under parallel load).**  `DynamicTools` derives
  per-tenant tools from the catalog on demand — `app.<entity>.create`
  (WRITE; args = the entity's fields, coerced by DynamicDataService) and
  `app.<entity>.list` (READ; returns ONLY {id,label} — record values,
  encrypted fields above all, never ride back into the LLM context).
  `ToolRegistry` gained the dynamic layer: `list(db, actor)` merges static +
  app.* tools; `invoke` resolves `app.*` names through the catalog — same
  validation/permission/record/audit path as every tool (`ArgValidator`
  gained type "any" for dynamic fields).  New LlmClient op
  `planDataAction(message, catalog)` → {action: create|list|none, entity,
  values|search} (prompt + `MockDataPlanner`'s anchored grammar: "Add a X
  named Y" / "List|Show the Xs [containing Z]", entity resolved against the
  catalog by name or label).  classifyIntent vocabulary gained
  `data_action`; the orchestrator executes it through the tools and answers
  deterministically (list answers cap at 10 labels), degrading to the
  question flow when nothing in the catalog matches; evidence rows type
  `record` carry the entity's form — Chat double-click opens
  `/llmbase/app/<form>`.  `WorkingContext.application` +
  `RetrievalService.assemble` now feed the built catalog to the classifier
  and planner.  Tests: `UseModeTest` (conversational create/list/filter,
  list-tool leak-proofing incl. encrypted badge, permission denial audited +
  write-gated tools hidden from the catalog, unresolvable phrases degrade),
  `usemode.spec.js` (chat create → list → record evidence navigates to the
  built form).

- **M8 (2026-07-22): Builder UX hardening.  474/474 JUnit + 22/22 Playwright
  green.**  `OpDescriber` renders each op as one deterministic English line
  ("Add field 'ssn' (text, ENCRYPTED) to 'employee'") — the numbered plan the
  user confirms in chat is DERIVED FROM THE OPS, not from what the model says
  about them (the LLM summary remains the headline).  `BuilderService.propose`
  now also feeds the last 10 build-log instructions to `compileBuildOps` as
  `recentBuilds` in the catalog context, so follow-up phrasings can resolve
  against what was just built.  Build-history viewing shipped in M7
  (`/llmbase/build`); the M6 live punch list (define_form field objects) was
  fixed in M6.

- **M7 (2026-07-22): Replay & export — "build another copy of the
  application."  474/474 JUnit + 22/22 Playwright green.**
  `ReplayService.reinterpretScript` (English recompiled per instruction via
  BuilderService, stop-on-error, target must be unbuilt) and
  `ReplayService.provisionTenant` (create tenant + first admin user → replay
  the script in mode exact|reinterpret → on ANY failure the tenant is removed
  ENTIRELY: schema dropped, admin rows deleted, registry reloaded — a failed
  provisioning never leaves a half-built tenant).  Reinterpret uses the
  provisioning administrator's tenant LLM client (the new tenant has no
  llm_settings yet).  `TenantAdmin.create` gained optional script/replayMode;
  the Tenants screen's New Tenant popup gained a paste-the-script textarea +
  replay-mode dropdown (exact = identical copy, no LLM; reinterpret = fresh
  derivation).  New **Build Log** screen (`/llmbase/build`, admin nav): every
  applied instruction (NEWEST first — AG-Grid virtualizes long lists, the
  old ProcedureService lesson re-learned live), double-click views the
  normalized ops, Export Build Script popup serves the JSON.  Tests:
  `ReplayProvisionTest` (source built from English; exact copy has an
  IDENTICAL canonical catalog and a working app incl. encrypted field;
  reinterpret copy identical too under the deterministic mock; failing
  script → tenant fully vanished), `replay.spec.js` (build in demo → export
  via the real Build Log screen → provision a new tenant from the pasted
  script on the Tenants screen → log into the copy — dismissing the
  LLM-setup notice a fresh tenant correctly shows — and enter a record
  through its replayed form).

- **M6 (2026-07-22): The narrative as the acceptance suite + LIVE
  verification against a real model.  472/472 JUnit + 20/20 Playwright
  green; the full §1 narrative compiled and applied by REAL gemma4 via
  Ollama.**  `NarrativeTest` locks the canonical story in as regression:
  every sentence through BuilderService.propose → BuildEngine.apply, then
  the built app is USED (encrypted-at-rest SSN, junction assignment, form
  order) and the build log carries all 7 instructions in both forms.
  `SystemKnowledge` rewritten for the builder: overview now says Build mode
  EXISTS; new topics build mode / entity / field / form / relationship /
  build script (+ capabilities text); SystemKnowledgeTest extended.  Live
  pass (tenant `live`, provider ollama/gemma4:latest + embeddings
  ollama/embeddinggemma): all 7 narrative instructions compiled and applied
  by the real model — which made its own valid naming choices (full_name,
  email_address, ssn — a "fresh derivation" exactly as D-M2 describes) and
  correctly used the ACTUAL catalog names when reordering; the live app
  verified end-to-end (save, ciphertext at rest, decrypted read, assign).
  Real-model finding FIXED during the pass: gemma4 sent define_form.fields
  as {name:...} objects — OpValidator now accepts both strings and objects
  in define_form.fields and reorder_form_fields.order (normalizing to
  strings), and the compile prompt says "field NAMES as plain strings".

- **M5 (2026-07-22): The builder conversation — English in, confirmed ops
  applied.  471/471 JUnit + 20/20 Playwright green.**  New LlmClient operation
  `compileBuildOps(instruction, catalogJson)` → `{summary, ops}` (interface /
  AbstractLlmClient with the full op-vocabulary prompt in Prompts /
  MeteredLlmClient / mock).  The mock path delegates to
  `com.llmbase.builder.MockBuildCompiler` — a small anchored grammar covering
  the canonical narrative (define_entity from "I have Xs... keep their a, b",
  add_field+encrypted from "store the X's ... must be encrypted", form+nav
  from "form for these Xs"+"button", reorder from "different order: ..."
  (form resolved by unique field-subset match so parallel test runs never
  collide), define_relationship from "assign Xs to Ys") — the rule-8 fallback
  and test harness, NOT the product's language understanding.
  `BuilderService.propose` (llmbase.admin): compile → OpValidator on a catalog
  copy → on failure ONE compile retry with the validator's findings appended →
  plan `{summary, normalized ops, destructive[]}` (destructive = the names
  drop_* ops would destroy; the UI requires typing the first one).  Apply =
  the existing `BuildEngine.applyInstruction` (re-validates).  Endpoint
  `AppBuild.propose` (setTimeout(0); llmSetupRequired passthrough).  Chat
  gained the **Build mode** checkbox (admins only): plan rendered into the
  transcript with Apply/Discard buttons and a typed-name confirmation popup
  for destructive plans; `MockLlmClient.registerOnce` added for retry-path
  tests.  Use-mode guard: `AgentOrchestrator`'s unknown branch answers
  build-shaped messages (BuilderService.isBuildShaped) with a pointer to
  Build mode — never a guess.  Tests: `BuilderTest` (grammar per narrative
  sentence, propose end-to-end, unintelligible-instruction guidance,
  validation-retry via once-fixtures, destructive surfacing, mode guard);
  `builder.spec.js` (the narrative TYPED into Build mode in a real browser:
  five instructions applied, nav button appears, record entry with masked
  encrypted SSN, reorder-by-chat changes the popup order; letters-only
  per-run names so cross-browser parallel runs never collide).

- **M4 (2026-07-22): Dynamic UI — the built app is usable in the browser.
  465/465 JUnit + 18/18 Playwright (both browsers) green.**  ONE generic
  screen `screens/llmbase/DynamicForm` renders any built form from
  `AppData.describeForm`: AG-Grid list (per-type value formatters; encrypted
  fields masked '•••••'; reference columns show the referenced record's label
  via the new `<field>_label` join in `DynamicDataService.list`) + an edit
  popup whose inputs are Kiss components chosen per field type (text-input,
  textbox-input, numeric-input [money/decimal-places], date-input,
  time-input, check-box, drop-down for lookup/reference; datetime
  display-only in v1) + a relationship-assignment popup (checkbox list →
  junctionSet).  Route `/llmbase/app/:form` (Router path param).  Shell renders
  the catalog's nav buttons into `#llmbase-dynamic-nav` (non-admin tenants).
  Dynamic Kiss tags are injected with ONE `DOMUtils.html()` call then
  activated by `Utils.rescan()` — the documented mechanism for dynamic
  controls; this is the approved DOMUtils exception (SafePanel precedent),
  and values flow only through setValue/getValue, never into HTML.  Test:
  `dynamic-form.spec.js` — builds a uniquely-named employee/project app via
  the API, then drives it by mouse: create with encrypted SSN (masked in
  grid, decrypted in editor), edit, junction assign, reorder-by-op changes
  the popup's field order after reload, delete; cleanup ops keep the demo
  shell tidy across runs.

- **M3 (2026-07-22): Catalog + Schema Engine + Generic Data Service — build
  ops work programmatically, replay-exact works, no LLM involved.  465/465
  JUnit green; live-verified through the REST API (employee entity with
  encrypted SSN built by ops, ciphertext confirmed in the raw column,
  decrypted round-trip, nav row served).**  Tenant migration
  `V002__catalog.sql`: app_entity/app_field/app_lookup(_value)/
  app_relationship (junction column names fixed at creation)/app_form(_field)/
  app_nav/app_build_log.  New engine code: `com.llmbase.catalog.Catalog`
  (in-memory model, per-schema cache auto-revalidated against
  max(app_build_log.seq)) + `CatalogJson` (canonical describe() string for
  replay equality — JSON key order is unreliable — plus toJson for
  frontend/LLM); `com.llmbase.builder.*` — Identifiers (sanitize + reserved
  words + app_/llm_/d_ prefixes + fixed columns), TypeSystem (11 types → PG
  columns), OpValidator (walks the batch on a Catalog copy so later ops see
  earlier ones; collects ALL problems; NORMALIZES ops in place — sanitized
  names and filled defaults are what the engine applies and the build log
  stores, so replay is immune to future defaulting changes), SchemaEngine
  (DDL via plain Statement + catalog rows, one transaction per instruction),
  BuildEngine.applyInstruction (llmbase.admin; pg_advisory_xact_lock per
  tenant; dense seq; audited), ReplayService (export {formatVersion 1,
  instructions[{seq, instruction, ops}]}; exact replay requires an empty
  build log, commits per instruction), BuildException (all problems);
  `com.llmbase.data.DynamicDataService` (catalog-driven list/get/save/delete/
  choices/junctionList/junctionSet — coercion per type, required/lookup/
  reference validation, encrypted fields via `FieldCrypto` ↔
  `org.kissweb.Crypto` with the `LlmBaseEncryptionKey` ini key (D-M5; Base64
  256-bit key or passphrase), search over unencrypted text/longtext/lookup
  only, audit rows carry field names never values).  Ops vocabulary v1 per
  LLMBase-Spec.md §5 + remove_relationship/drop_relationship_data/alter_entity.
  Endpoints: `AppBuild.groovy` (applyInstruction/catalog/log/exportScript/
  applyScript, admin) and `AppData.groovy` (nav/describeForm/list/get/choices/
  save/del/junctionList/junctionSet).  SafetyCheck gained the "Field
  encryption key" item; `Config.setInstance()` added for tests.  Tests:
  BuildEngineTest (narrative end-to-end + validator guards + atomicity via a
  catalog-blind physical table + admin gate), ReplayTest (export → replay →
  canonical-catalog equality + working copy + fresh-log guard),
  DynamicDataServiceTest (coercion, required/unknown, search-excludes-
  encrypted, partial updates, permissions) — in dedicated tenants (b1/r1/r2/
  d1) so t1/t2 keep their master shape.  Notes: required is enforced at the
  service layer, NOT as NOT NULL DDL (adding a required column to a populated
  table would otherwise fail); add_field appends the new field to every
  existing form of the entity; get()/list() return only active fields.

- **M2 (2026-07-22): THE STRIP — the second incarnation's kernel
  (LLMBase-Spec.md; owner approved the morph plan 2026-07-22).  444/444 JUnit +
  8/8 Playwright (chromium and firefox) green; live-verified on a recreated
  dev database.**  Removed every first-incarnation domain module: precompiled
  packages accounting/applicant/approval/crm/document/graph/hr/importer/
  invoice/procedure/project/time/ui, the universal-memory services (case
  files, entities, facts, events, tasks, documents, sources, decisions),
  DashboardService, all static tools except `memory.remember`, 18 Groovy
  services, 13 screens, SafePanel.js, GraphRefresh cron, docs/ and
  user-manual/ (M10 rewrites docs), and their tests/specs.  The tenant
  migration stream was **re-baselined**: V001–V021 replaced by one
  `V001__kernel_baseline.sql` (users, roles/permissions/audit with the slimmed
  5-permission set, llm_settings with mock|ollama|openai embeddings,
  conversations without case scope, memories with pgvector embedding,
  llm_tool_call without procedure linkage); the admin stream is unchanged; the
  dev database was recreated (owner: nothing retained).  Slimmed: LlmClient to
  classifyIntent (question|system_question|remember|unknown) +
  renderUserAnswer; AgentOrchestrator to system-knowledge answers,
  remember/recall, and memory-grounded questions (case scope gone —
  handleUserMessage(db, actor, message[, conversationId])); RetrievalService
  to memories + conversation turns; WorkingContext/ContextBudget accordingly;
  VectorIndexService to isAvailable/embedQuery/toVectorLiteral (memory
  embeddings only); SystemKnowledge rewritten for the kernel (4 topics + the
  builder-oriented overview); Permissions to read/write/admin/tool.execute/
  user.admin; SafetyCheck (approval/email/payroll items dropped); Config
  (DocumentDir, AllowSelfApproval keys dropped); Metrics/Observability
  (approvals + ad-hoc runs gone); LlmSettings.reindexEmbeddings re-embeds
  memories only; Shell nav = Dashboard/Chat/Memories/Users/LLM Settings/
  Audit/Observability/Tenants/Password/Logout; Dashboard = system status
  only.  **Generic Kiss core fix (flagged for upstreaming, documented in
  AI/KnowledgeBase.md):** primary-key metadata lookups
  (`Connection.getPrimaryColumnName/getPrimaryColumns`,
  `Command.getPriColumns`) are now schema-scoped with schema-qualified cache
  keys, and Command delegates to Connection so `Record.update()`'s statement
  and bindings always agree — the old unscoped `getPrimaryKeys(null, null,
  table)` returned one duplicate PK row per schema in a schema-per-tenant
  database, corrupting UPDATEs as schemas were created (surfaced by SecurityTest
  after the strip changed test ordering).  Playwright suite pruned to
  smoke/chat/memories (user-creation spec now fills the confirm-password
  field).  Docs: README leads with LLMBase-Spec.md; DEPLOYMENT.md rewritten for
  the kernel.  Live acceptance (fresh `llmbase` DB): boot provisions
  admin+demo, login works, chat answered "What is this system?" from the
  self-model, remembered "My name is Blake." and recalled it; Health.status
  reports both mock providers up.

- **Post-plan (2026-07-13): Placeholder sweep — real Task Board, dead chat
  action buttons fixed, stale docs corrected (owner asked what else was
  "missing like this" after the dashboard placeholder).**  Task Board
  (`/llmbase/tasks`) is now a real screen: `TaskService.board` (tasks across all
  cases with case title/id, open-only or all, HR privacy exclusion like the
  dashboard) behind `Tasks.board`; grid with Open/All filter,
  Complete/Reopen (`Tasks.updateStatus`, statuses open|done), double-click
  opens the task's case.  Chat's recommended-action buttons handled only
  `open_case` — "Review invoice" (`open_invoice`) and "Review procedure"
  (`open_procedures`) rendered but did nothing; they now route to their list
  screens.  Route map corrected (approvals + tasks no longer marked
  placeholder).  Remaining known gap deferred for an owner decision: the
  mobile experience is still the stock Kiss welcome page (`mobile/page1`).
  Tests: `TaskBoardTest` (board query, HR privacy, status filter);
  `taskboard.spec.js` (create → board → complete → reopen view → navigate).

- **Post-plan (2026-07-13): Real dashboard (owner report: the screen still said
  "Placeholder — the real dashboard arrives in later phases" after the plan
  completed).**  New `com.llmbase.obs.DashboardService.overview` +
  `services/llmbase/Dashboard.groovy`: KPI tiles (open cases, open tasks, my
  tasks, unverified facts, pending approvals — the count is included only for
  holders of `llmbase.approval.resolve`; others see "—"), an open-cases-by-type
  grid, and a 10-row recent-activity feed whose rows double-click to their
  case.  HR privacy applies everywhere: without `llmbase.hr.read`, employee
  cases are excluded from every count, the type breakdown, task counts, and
  the activity feed — same rule as retrieval.  The old system-status table
  remains at the bottom (same `hs-*` ids, so existing smoke assertions held).
  Tests: `DashboardTest` (counts + HR/approver visibility); smoke spec now
  asserts numeric tiles and a populated feed.

- **Post-plan (2026-07-13): Memories screen (owner request: the "no screen
  for memories yet" popup had to go).**  New `/llmbase/memories` screen
  (`screens/llmbase/Memories`, nav button after Chat, hidden for the admin
  tenant like all business nav): grid of the caller's own user-scoped rows +
  all tenant rows; New/Edit/Forget through `services/llmbase/Memory.groovy`
  (list/save/forget) over new engine methods `MemoryService.list` and
  `MemoryService.forget` (own user rows only; tenant rows need WRITE, denials
  audited via `actor.require`; save drops the old row first when an edit
  changes scope/key so the upsert can't strand it).  The screen offers the
  tenant scope only to users with WRITE (`canWriteTenant`).  Chat evidence:
  memory rows now open this screen (explanation popup removed); added a
  "memory" topic to SystemKnowledge ("What is a memory?").  **Also: rule-8
  classifier fallback** — when a real provider classifies a message as
  `unknown` (or fails validation), the orchestrator re-classifies with the
  mock's deterministic ruleset, so explicit imperatives ("Add a note: ...")
  never degrade to the I'm-not-sure shrug; this also fixed a flaky Playwright
  case-scoped-chat test (small Ollama models occasionally return unknown).
  Tests: `MemoryRecallTest` forget/list guards; `memories.spec.js` (add/edit/
  forget through the real UI); chat spec's memory dblclick now asserts
  navigation.

- **Post-plan (2026-07-13): Chat evidence grid double-click fixed (owner bug
  report: "nothing happens").**  The handler only navigated `case_file` rows
  and ignored every other type silently, while the hint promised "a case or
  event".  Now: evidence rows carry `case_file_id` when the orchestrator
  knows it (events — from the context's event JSON; facts and tasks — from
  the resolved target case), and `Chat.js` opens the most specific screen a
  row can name: its own case, its parent case, or its type's list screen
  (invoice/procedure/task); rows with no screen (memory, system) get a
  `Utils.showMessage` explanation — never a silent no-op.  Hint text updated.
  Tests: `AgentTest.eventEvidenceCarriesItsCaseForNavigation` + a Playwright
  spec (`chat.spec.js`: case_file dblclick navigates to CaseDetail; memory
  dblclick shows the explanation popup).

- **Post-plan (2026-07-13): Semantic (vector) memory recall — hybrid RAG
  (owner request).**  Memories now participate in vector retrieval exactly
  like document chunks: `V020__memory_embeddings.sql` adds a dimensionless
  pgvector `embedding` column to `llm_memory`; `MemoryService.remember`
  embeds on write (as `"<key with spaces>: <value>"`, non-fatal, mirroring
  `indexDocument`) and an update **nulls the stale embedding** before
  re-embedding; `MemoryService.reindexAll` joins the LlmSettings
  reindex-embeddings action (response gains `memoryCount`).  Recall merges
  up to `SEMANTIC_LIMIT` (6) cosine hits — own user-scope + tenant-scope
  rows only, never another user's — between keyword hits and the ambient
  tail, so paraphrase questions ("When do we close the books?") recall
  `fiscal_year` with zero word overlap.  Efficiency: the request's query
  embedding is computed ONCE (`VectorIndexService.embedQuery`, null when
  vector is off) and shared by memory recall and document `mergeVectorHits`
  (which now takes the precomputed vector).  Keyword + ambient remain the
  deterministic foundation (graceful degradation; deterministic
  memory answers still key-match exactly).  Tests: `MemoryVectorTest` (4,
  hand-written vectors like `VectorIndexServiceTest`).

- **Post-plan (2026-07-13): Memory recall is relevance-first and bounded
  (owner concern: memories must not overload the LLM context).**
  `MemoryService.recall(db, actor, keywords)` no longer loads newest-N: it
  SQL-searches ALL rows (own user-scope + tenant-scope) for keyword hits on
  `mem_key`/`mem_value` (`RELEVANT_LIMIT` 10/scope, newest first), adds a thin
  ambient recency tail (`AMBIENT_LIMIT` 5/scope — name/preferences stay
  present without keyword overlap), dedups, caps at `TOTAL_LIMIT` 20, and
  truncates each value to `VALUE_CHARS` 240 in the context copy (storage
  unbounded).  Ordering is most-relevant-first, and `ContextBudget` now trims
  `memories` like every retrieved section (`MAX_MEMORIES` 20, in the char
  budget), so the prompt stays bounded at any memory count — and, the inverse
  bug the old cap had, an old memory can no longer fall out of recall because
  30 newer ones exist (verified: 80 newer rows, old key still answers).
  Semantic (vector) recall for paraphrase questions ("What am I called?")
  would mirror `mergeVectorHits` and is future work; memory values are short
  key-value strings, so keyword relevance covers the practical cases.

- **Post-plan (2026-07-13): Remembered generic information, two scopes (owner
  requirement).**  New `llm_memory` table (migration `V019__memory.sql`) +
  `com.llmbase.memory.MemoryService`: key-value memory with scope `user`
  (belongs to one logged-in user; recalled only for them) or `tenant` (global
  to the tenant; recalled for every user).  Distinct from `llm_fact` (facts
  are entity assertions with verification workflow); memory is mutable —
  restating a key updates its value.  Writes go through the new
  `memory.remember` tool (registry-level permission READ; tenant scope
  additionally requires WRITE inside the tool).  Classifier gained intent
  `remember` with `scope`/`key`/`value` fields (prompt + Spec allows + mock);
  the mock/no-LLM path uses the deterministic
  `MemoryService.parseStatement()` — anchored `"(remember that) my|our <key>
  is <value>"`, so questions and `"Remember that fact: ..."` never match.
  `RetrievalService.assemble` always loads the caller's user+tenant memories
  (30/scope cap) into `WorkingContext.memories`; `answerQuestion` matches
  question keywords against memory-key tokens and, when only memory grounds
  the answer, returns the deterministic sentence directly (no LLM render — an
  unrelated keyword-matched document can no longer distort it, which is what
  produced the resume-snippet garbage in the reported "What is my name?"
  transcript).  Also rewrote `renderUserAnswerSystem` to answer the user in
  first person and never narrate/evaluate the result object (the other half
  of that garbage).  Tests: `MemoryRecallTest` (7).  Future: a `memory.forget`
  tool and a memory-management screen.

- **Post-plan (2026-07-13): Stateful conversations — the chat is no longer
  stateless (owner decision).**  Every agent dialogue now persists as an
  `llm_conversation` (owner, optional case scope, `metadata_json`,
  activity timestamps) with append-only `llm_conversation_turn` rows (role
  user|agent, message, classified intent on user turns, full response JSON on
  agent turns; DB trigger forbids update/delete, like `llm_event`) —
  migration `V018__conversations.sql`, service
  `com.llmbase.agent.ConversationService`.  `AgentOrchestrator.handleUserMessage`
  gained a fifth argument `conversationId` (4-arg overload starts a fresh
  conversation; null/unknown/not-owned ids self-heal to a new one — a foreign
  user's dialogue is never read) and returns `conversation_id` in the
  response; `Agent.ask` passes it through and `Chat.js` adopts it from the
  first reply (a screen load = a new conversation).  Recent turns (capped:
  12 rows / 500 chars each / 4000 total) ride into `WorkingContext.toJson()`
  as `conversationTurns`, and the classify prompt instructs the LLM to use
  them for pronoun/reference resolution and continued requests.  State is
  always an explicit parameter or row — `SystemKnowledge` stays deterministic:
  its new `answer(message, ctx, deliveredTopics)` overload suppresses the
  OVERVIEW paragraph **only in the nothing-matched fallback** when the
  conversation already delivered it (fixes the observed repeated-intro bug);
  explicit asks always answer.  Also taught `capabilityShaped()` the
  "what (business) functions/modules does it support/do" phrasings, so those
  route to the capabilities answer rather than the fallback.  Tests:
  `ConversationTest` (6) + 2 assertions in `SystemKnowledgeTest`; suite
  547/547 green.

- **Post-plan (2026-07-12): "Thinking..." wait popup on every LLM-bound
  call (owner request).**  Every frontend call to an endpoint that can reach
  an LLM/embeddings provider now shows the framework wait modal for the
  duration: `Utils.waitMessage('Thinking...')` before the call and
  `.finally(() => Utils.waitMessageEnd())` on the returned promise (the
  utility is stack-based, so overlapping calls are safe; `Server.call` /
  `Server.fileUploadSend` are async, so `.finally` always exists).  17 sites
  across 10 screens: Chat ask; CaseDetail run-procedure, importText, upload,
  extractFacts, panel generate + executeAction; Customers status; Projects
  status; Applicants addResume + screeningQuestions; Procedures
  draftFromSuggestion; Import run; LlmSettings testSettings +
  testEmbeddingSettings + reindexEmbeddings; Approvals resolve; Employees
  addDocument.  **Convention:** backend endpoints that may hit the LLM are
  marked `servlet.setTimeout(0)` — when adding one, wrap its frontend call
  site in the wait message the same way (grep `setTimeout(0)` under
  `services/llmbase/` for the authoritative list).  Live-verified in a real
  browser (Playwright, demo tenant on real Ollama): popup visible for the
  full ~10 s call, removed when the reply lands (150 ms close animation).

- **Post-plan (2026-07-12): System self-knowledge — the system can answer
  questions about itself; 547/547 JUnit green, live-verified against Ollama
  (gemma4).**  Owner-reported failure: "What is this system?" / "What is a
  case?" found no case files and echoed irrelevant Resume snippets (vector
  search always returns nearest-K, so an unrelated corpus document was
  quoted).  New `com.llmbase.agent.SystemKnowledge`: a deterministic self-model
  — system overview, an 18-topic concept glossary (case file, entity, fact,
  event, task, note, document, approval, procedure, invoice, customer,
  project, time entry, applicant, employee, tenant, permission, audit), and a
  capabilities answer derived live from the caller's permission-filtered tool
  catalog (families + count).  New `system_question` intent: enumerated with
  usage hints in `Prompts.classifyIntentSystem` (real providers), deterministic
  rule in `MockLlmClient` (delegates to `SystemKnowledge.isSystemQuestion`,
  which is question-gated so action phrasings never match).  Triple-layer
  routing in `AgentOrchestrator`: the intent's own handler; a fallback inside
  `answerQuestion` when nothing was retrieved but the message is system-shaped
  (real provider classified it as plain `question`); and a fallback in the
  `unknown` branch (provider down — self-knowledge needs no LLM, rule 8).
  Self-answers are returned VERBATIM (deliberately not polished through
  `renderUserAnswer`: gemma4 turned definitions into meta-review — "The agent
  provided a comprehensive definition…"); evidence rows carry type `system`
  naming the documentation topics used.  `SystemKnowledgeTest` (7 tests):
  overview/definition/capabilities answers, mock routing incl. negatives
  ("What is going on with Quasar?" stays `question`; "Create a case for the
  system upgrade" stays `create_case`), question-intent fallback,
  unknown-intent fallback, detection precision.  Live-verified on the demo
  tenant (real gemma4 classify): all three owner questions answer from the
  self-model with correct evidence; business questions still ground in
  records.  Docs: UserGuide chat section + Architecture agent section.

- **Phase 26 (2026-07-12): Vector retrieval over PostgreSQL/pgvector.**
  Embeddings are now USED: document chunks are embedded at ingest
  (`writeChunks` → `VectorIndexService.indexDocument`) into the new
  dimensionless `embedding public.vector` column on `llm_document_chunk`
  (tenant V017; admin V002 installs the extension into public — pgvector
  package required on the server, see DEPLOYMENT.md), and
  `RetrievalService.assemble` merges the top semantic chunk hits into the
  document context (snippet + cosine score; HR employee-case filter enforced
  inside the vector query).  Per D6's graceful-degradation rule everything
  no-ops/logs back to keyword search when the global flag is off, the tenant
  has no embeddings provider, or the provider fails.  Qdrant was dropped in
  favor of PostgreSQL by decision (2026-07-12): tenant isolation and backup
  come free with the schema, and no extra server is needed.  Reindex Documents
  button on /llmbase/llm-settings (`reindexEmbeddings`, audited) re-embeds the
  corpus — needed after enabling vectors with existing documents or changing
  the embedding model.  `LlmBaseVectorEnabled = true` now set in
  application.ini; `LlmBaseQdrantUrl`/`LlmBaseEmbeddingModel` keys removed.
  Tests: `VectorIndexServiceTest` (cosine ordering, HR filter, availability
  gate, keyword-only degradation) with hand-written vectors — no live
  provider needed.

- **Phase 25 (2026-07-12): Per-tenant LLM provider selection.**  Each tenant
  picks and configures its own LLM — mock | ollama | openai | anthropic |
  openrouter — on the new `/llmbase/llm-settings` screen (llmbase.admin; nav
  button "LLM Settings"); settings live in the tenant schema's new
  `llm_settings` row (tenant-stream V016), API keys write-only.  New
  provider clients OpenAiLlmClient / AnthropicLlmClient / OpenRouterLlmClient
  (Kiss org.kissweb.llm classes; system prompt prepended — the Kiss cloud
  classes own the envelope); OllamaLlmClient gained per-tenant server URL /
  model / timeout.  LlmClients holds a per-tenant client cache warmed by the
  connection preparer (`ensureLoaded`); `LlmBaseTenantLlmRequired = true`
  makes per-tenant setup mandatory — unconfigured tenants get
  `LlmNotConfiguredException`, the shell's login-time status check and chat's
  `llmSetupRequired` flag both route an administrator to the settings screen
  (others are told to contact one).  External-provider guard now honors the
  tenant's own recorded consent (checkbox on the screen).  The settings row
  also stores an independent embeddings provider (ollama | openai — the two
  with an embeddings API in Kiss) used by vector retrieval; a separate Test
  Embeddings button (`testEmbeddingSettings`) runs one real embedding
  round-trip via `com.llmbase.llm.Embeddings.embed` and reports the vector
  dimension.  Validation is split (`validateChat` / `validateEmbeddings`):
  saving requires both clean, but runtime chat gating and the setup redirect
  consult only the chat side, so an embeddings problem never blocks chat.
  Settings changes are audited (`llm_settings.save`).

**Vector retrieval (PostgreSQL/pgvector — NOT Qdrant, by decision 2026-07-12):**
  embeddings live in the `embedding` pgvector column on `llm_document_chunk`
  (admin V002 installs the extension into public; tenant V017 adds the
  dimensionless column) — inside each tenant schema, so they are structurally
  isolated and travel with a schema backup.  `VectorIndexService`:
  `isAvailable` (global `LlmBaseVectorEnabled` AND tenant embeddings
  configured), `indexDocument` (the `writeChunks` ingest hook; never throws —
  a failure logs and keyword search carries on, rule 8), `search`/
  `searchByVector` (cosine via `<=>`, `1 - distance` as score, same HR
  employee-case filter as keyword document retrieval), `reindexAll`
  (`LlmSettings.reindexEmbeddings`, the screen's Reindex Documents button —
  required after enabling vectors with existing documents or changing the
  embedding model, since that changes the vector space).
  `RetrievalService.mergeVectorHits` merges the top 6 chunk hits into the
  keyword-branch document context: a new document arrives with
  `snippet`/`score`/`retrieval:"vector"`, a keyword-found document gains its
  closest chunk as `snippet`.  The old `LlmBaseQdrantUrl` /
  `LlmBaseEmbeddingModel` keys were removed.  pgvector must be installed on
  the PostgreSQL server (Fedora: postgresql-pgvector; or build from source).

- **Post-plan (2026-07-10): bld handles stopping an already-stopped Tomcat
  (GENERIC change to the Kiss build file Tasks.java, flagged for upstreaming).**
  `develop` (keypress) and `stop-backend` used to run `shutdown.sh`
  unconditionally; with Tomcat already gone (now normal after a fatal startup
  error such as a missing database) that logged a SEVERE ConnectException
  stack trace.  New `Tasks.shutdownTomcat()` sends the SHUTDOWN command
  straight to the shutdown port (cross-platform, no script): running Tomcat
  stops as before; not-running prints one clear line pointing at
  catalina.out (with one 2s retry in case Tomcat is mid-start).  Verified
  all three paths live.  (`stopdebug.cmd`/`shutdown.sh` are still generated
  for manual use.)

- **Post-plan (2026-07-10): Fatal exit on unreachable database at startup
  (GENERIC core change, flagged for upstreaming to the canonical Kiss repo).**
  A configured-but-missing database used to fail only the web context, leaving
  Tomcat up as a zombie whose every response looked like a browser CORS
  failure.  `MainServlet.databaseConnectionFatal()` now logs a FATAL banner
  naming the database and error, then exits the JVM ~2s later
  (delayed daemon thread; opt-out `ExitOnDatabaseFailure = false` for shared
  containers).  Documented generically in `AI/KnowledgeBase.md`.  Verified
  live: boot with `llmbase` dropped shows the banner and Tomcat exits cleanly,
  port freed; no Tomcat thread-leak warning.

- **Post-plan (2026-07-10): SchemaMigrator fails loudly on missing/empty script
  streams — 444/444 JUnit green.**  `loadStream` silently returned an empty
  list when a stream directory (`scripts/llmbase/schema/{admin,tenant}`) was
  missing, so a misresolved script root (bad `KISS_ROOT`, incomplete checkout,
  scripts not deployed) made a fresh boot half-create the database: bare
  `admin`/`master` schemas containing nothing but empty `llm_schema_version`
  tables, then a crash at `TenantRegistry.load`.  Now a missing or script-less
  stream directory throws an error naming the directory, and `migrate()` loads
  both streams before touching the database, so nothing is created at all.
  (Reminder: `admin.llm_schema_version` is by design — every schema, admin
  included, carries its own version log; master legitimately holds template
  seed rows — roles, seed procedures, chart of accounts — not zero data.)

- **Post-plan (2026-07-10): User manual (user-manual/).**  A comprehensive
  LaTeX book (documentclass book, 11pt, twoside, openright; mirrored
  binding margins, fancyhdr running heads — chapter on verso / section on
  recto, emptypage, makeidx index, hyperref): title/copyright pages,
  preface, 7 parts / 17 chapters covering philosophy, getting started,
  chat, cases, documents, customers, projects, time, invoicing,
  accounting, applicants, employees, approvals, procedures,
  panels/graph, administration, and the safety checklist, plus 3
  appendices (permission reference, complete 46-tool catalog, glossary)
  and an index.  Build: `make` in user-manual/ (pdflatex x3 + makeindex;
  requires TeX Live).  64 pages, letter, clean build (0 errors,
  0 undefined refs, 0 overfull boxes).  manual.pdf is committed;
  intermediates gitignored.

- **Post-plan (2026-07-10): Manual Ollama verification — PASSED.**  Blake
  brought up Ollama with gemma4:latest; application.ini now runs
  LlmBaseProvider = ollama, LlmBaseModel = gemma4:latest.  Verified live
  against the real model in the demo tenant: (1) the MVP story — "Prepare
  a draft invoice for Northwind Cafe … but do not send it" — classified
  correctly, drafted DRAFT-1 with deterministic 437.50 (3.5h x 125),
  excluded 3.0 unapproved hours with the reason, nothing sent (5.8s);
  (2) a grounded customer question answered from retrieved cases with
  evidence (8.6s); (3) Projects.status exercised summarizeCase — the
  model's JSON passed validation (5.3s).  Fix made during verification:
  Prompts.classifyIntentSystem only enumerated the original six intents —
  draft_invoice and create_procedure are now listed with usage hints (the
  mock had its own rules, so only real providers were affected).
  NOTE: the Playwright chat tests assume the deterministic mock — since
  per-tenant LLM selection (Phase 25), set the DEMO TENANT's provider to mock
  on /llmbase/llm-settings (as tenant admin kiss) before the browser suite; no
  restart needed, and the global LlmBaseProvider no longer matters for chat.

- **Phase 24 (2026-07-10): Documentation — complete; 443/443 JUnit + 30/30
  Playwright green.  ALL 24 PLANNED PHASES DONE.**  docs/ (concise markdown,
  per the Kiss altitude rule — the framework manual stays in manual/):
  Architecture.md (developer setup, code layout, tenancy, universal memory,
  agent flow, tool registry, approval gates, LLM layer), Tools.md (all 46
  tools by family with permissions + the rules that hold for every tool),
  UserGuide.md (chat, case files, tasks, time/invoices, approvals,
  applicants/employees), AdminGuide.md (tenants, roles/permissions, LLM
  config, audit/observability, import), Procedures.md (definition shape,
  step types, lifecycle, learning, authoring rules), SafetyModel.md (the
  eight-layer safety architecture).  README.md now opens with an LLMBase
  section linking every document (the Kiss framework README follows
  beneath).  Remaining known follow-ups for Blake: manual Ollama
  verification of the MVP story (Ollama was not running on this machine);
  openai/anthropic providers are declared but unimplemented; email/payroll
  intentionally absent; dev demo-tenant data accumulates from browser test
  runs (recreate the dev DB when it gets slow).

- **Phase 23 (2026-07-10): Deployment & configuration — complete; 443/443
  JUnit + 30/30 Playwright green.**  DEPLOYMENT.md (repo root): database
  setup (role/db creation; startup migrations handle every schema), full
  application.ini reference, LLM provider configuration (mock vs ollama +
  Ollama install/model guidance; external-provider data rule), tenant/user/
  permission setup (roles, HR privacy, tenant provisioning from the admin
  tenant, LlmBaseSeedDevTenants=false in production), build/WAR deployment
  (+ this checkout's shifted ports note), backup/restore (single pg_dump
  covers all tenant schemas + documents dir + oauth.db; acknowledge with
  BackupConfigured=true), logging (log4j2, prompt-logging levels, durable
  DB records), and the production safety checklist.  **The checklist is
  LIVE, not just a document**: com.llmbase.SafetyCheck computes every item
  from the running configuration (auth/database, provider != mock,
  external-LLM flag, self-approval off, dev seeding off, prompt logging
  != full, backups acknowledged, email/payroll not-implemented statements)
  and Health.safetyCheck (admin) serves it; the Observability screen shows
  it as a grid.  Verified live: the dev deployment warns on exactly mock
  provider, dev seeding, and unacknowledged backups — all else ok.

- **Phase 22 (2026-07-10): ERP import — complete; 442/442 JUnit + 30/30
  Playwright green.**  V015 llm_external_id_map (unique on source_system +
  coalesce(source_table,'') + source_id + target_type) — provenance AND
  idempotency: re-runs find the mapping and skip.  ImportService
  (com.llmbase.importer): importCustomer (contacts + notes),
  importProject (rate), importTask, importTimeEntry (approved arrives
  approved — importer needs approval.resolve), importInvoice (historical:
  direct deterministic rows, status sent/posted/paid, lines with
  quantity/unit_price defaults, metadata provenance), importApplicant
  (+status +resume), importEmployee (hr.write), importDocument (into the
  mapped case's memory).  Everything else goes through the REAL services,
  so entities/cases/memory come along.  runImport (ADMIN) processes
  collections in dependency order, **commits per record** (a later
  record's failure — some denial paths roll the transaction back — can
  never undo imported ones), collects per-record errors, and generates
  initial summaries for imported case files (LLM with deterministic
  fallback).  Imports.groovy endpoint + Import screen (admin-gated:
  system + JSON payload + results).  ImportTest: full-payload run with
  provenance/mapping asserts, byte-identical re-run imports nothing,
  unknown references collected as errors, admin required.
  **Critical latent bug found & fixed: PostgreSQL's SET search_path is
  transactional — TenantSchema.use never committed the switch, so the
  first rollback before any commit (e.g. a permission-denial audit path)
  silently reverted the connection to the public schema for the rest of
  the request.  TenantSchema.use now commits the switch immediately
  (durable against any later rollback; nothing meaningful is pending at
  its call sites).**

- **Phase 21 (2026-07-10): Observability & evaluation — complete; 439/439
  JUnit + 30/30 Playwright green.**  No schema change — durable per-tenant
  records already existed (llm_tool_call, llm_approval, llm_audit, ad-hoc
  runs); this phase adds the JVM-wide in-memory counters
  (com.llmbase.obs.Metrics, reset on restart by design): LLM calls by
  operation+provider (count/errors/avg latency/last error — recorded by the
  new MeteredLlmClient decorator that LlmClients wraps around EVERY
  provider, mock included), retrieval assemblies with per-section hit
  totals, tool outcomes (ok/error/denied) from ToolRegistry.record, and
  approval resolutions.  Observability.groovy (admin): snapshot + agentRuns
  (this tenant's ad-hoc run log with tool-call counts).  Observability
  screen (/llmbase/observability, admin-gated): LLM ops grid, tool outcomes
  grid, agent interactions grid, retrieval/approval summary line.
  **EvaluationTest**: the spec's ten scenarios as one mock-driven
  regression suite — customer status (grounded, evidence), project case
  from chat, task from meeting-note phrasing, deterministic invoice draft
  (300.00 = 2.5h x 120 computed by code), send-without-approval refused +
  recorded, unbalanced entry blocked at validate/request/post, insufficient
  context -> missing information (never invention), permissionless action
  blocked + audited, resume facts source-linked + unverified, learned
  procedure is always a draft.  MetricsTest covers the counters.  Fixes
  found by the evals: the mock create_procedure rule was too greedy
  (matched "Create a customer case for Procedure Seed Co" — now requires
  turn/reusable/standard); ProcedureService.list now returns newest-first
  with a 500 cap (review drafts surface on top; also fixes AG-Grid row
  virtualization hiding new rows from tests as data accumulates).

- **Phase 20 (2026-07-10): Generated situational UI — complete; 428/428 JUnit
  + 28/28 Playwright green.**  Three-layer safety:
  (1) **SafePanel.js** — an application module at
  `src/main/frontend/SafePanel.js`, loaded by `index.js` before
  `Router.start()` (2026-07-12: moved OUT of `kiss/` and out of the
  bootstrap.js load list by owner decision — its section vocabulary,
  e.g. approval_request/"approval inbox", is this application's domain,
  so it is app code, not framework).  Renders the declarative panel
  schema with a section-type whitelist (summary, evidence, checklist,
  form, table, timeline, approval_request, actions) and ONLY text-safe
  insertion (DOMUtils.text/textContent — never innerHTML), so untrusted
  descriptions cannot inject executable client code; unknown types
  render as a visible notice; action buttons only call the
  caller-supplied onAction callback (built-in confirmation when
  requiresConfirmation); SafePanel.formValues collects form fields.
  NOTE: as app code it calls DOMUtils directly, an exception to the
  "only kiss/ uses DOMUtils" layering rule — kept because its security
  purpose (textContent-only rendering) requires low-level DOM access.
  (2) **PanelValidator** (com.llmbase.ui): allow-list validation — approved
  section types only; recursive scan rejecting markup/script vectors
  (<tag, javascript:, on*=) in every string; actions must name REGISTERED
  tools and are annotated allowed per viewer (registry re-checks at
  invocation regardless).  (3) New LlmClient op **proposePanel(context)**
  (interface/AbstractLlmClient/Prompts/Mock; the mock's deterministic
  default builds summary + open-task checklist + recent timeline + a
  case.addNote action from the context, so the feature works offline).
  Panels.groovy: generate (retrieve context -> propose -> validate; invalid
  -> {ok:false, issues}; admins also get rawJson debug view) and
  executeAction (ToolRegistry.invoke — same validation/permission/audit as
  everything).  CaseDetail gains a Situation Panel popup (SafePanel render,
  action wiring with refresh, Regenerate, admin View JSON).  PanelTest:
  every section type validates, unsupported type rejected, markup/script
  rejected everywhere (plain < > math text passes), unknown tool rejected +
  permission annotation + registry blocks the press anyway, and the mock
  proposal passes the validator.  panel.spec.js drives render + confirmed
  action -> note lands on the timeline.  Ops notes: Playwright expect
  timeout raised to 15s (two workers share one dev backend); learning.spec
  now targets the draft named in the agent's answer (parallel browsers
  share the kiss user, so "newest draft" was a race).  Dev-tenant data
  accumulates across suite runs (~400 cases) and slows grids — recreating
  the dev database restores speed when it gets annoying.

- **Phase 19 (2026-07-10): Financial foundation — complete; 423/423 JUnit +
  26/26 Playwright green.**  V014: llm_account (chart of accounts; V014
  seeds 1000 Cash / 1100 AR / 4000 Services Revenue), llm_journal_entry
  (draft -> pending_post_approval -> posted; source_type/source_id;
  reversal_of self-FK), llm_journal_line (debit XOR credit per line,
  decimal(14,2)), llm_payment (pending_approval -> recorded, linked to its
  journal entry).  AccountingService (all BigDecimal HALF_UP): createAccount
  (ADMIN), createJournalEntryDraft (one-sided non-negative lines; balance
  enforced at posting), validateJournalEntry (deterministic: balance,
  active accounts, status), requestPostApproval (validates, ->
  pending_post_approval, post_journal_entry approval whose proposed action
  is accounting.postApprovedJournalEntry), postApprovedJournalEntry
  (INVOICE_POST + approved-approval deterministic gate + re-validation +
  guarded first-poster-wins UPDATE; source-linked settlement: invoice ->
  'posted' + invoice_posted event; payment -> 'recorded' + invoice 'paid'
  once fully covered), reverse (posted-only, one reversal max, swapped
  lines, linked draft that must pass the SAME gate), postInvoice (sent
  invoice -> AR-debit/revenue-credit draft + approval),
  recordPaymentWithApproval (payment row + Cash-debit/AR-credit draft +
  approval; ledger untouched until approved), accountsReceivable (posted
  invoiced - recorded paid per customer), trialBalance (posted only).
  **Posted entries are immutable — no edit path exists; the only correction
  is a reversing entry.**  Five accounting.* tools (catalog 46; readonly
  gains accounting.validateJournalEntry -> 11).  Accounting screen
  (/llmbase/accounting, nav gated on invoice.post): journal grid + detail/
  validate/request-approval/reverse, Post Invoice and Record Payment popups,
  AR + trial-balance grids.  AccountingTest covers the spec's five tests
  plus the gate (direct post refused), immutability, reversal via the same
  gate, invoice->post->payment->paid end-to-end with exact ledger lines,
  and trial-balance invariants.

- **Phase 18 (2026-07-10): Graph projection — complete; 417/417 JUnit +
  24/24 Playwright green.**  V013 llm_graph_edge (spec DDL + subject/object/
  fact indexes) — **derived data only**: the projection of verified,
  temporally-valid entity-to-entity facts (subject_entity_id +
  object_entity_id + verification_status='verified' + valid_from/valid_to
  window), each edge carrying source_fact_id + confidence.
  GraphService: refresh() (full delete+rebuild, idempotent — the single
  ELIGIBLE_FACTS predicate drives both paths), projectFact(factId)
  (incremental delete+reinsert, best-effort/logged), neighbors(entityId)
  (both directions with names/types), neighborhood(entityId, depth<=2)
  (BFS nodes+edges).  Incremental hooks: FactService.add (when
  object_entity_id present) and setVerification (verify->edge,
  reject->gone); CRMService's direct verified contact facts also project.
  Nightly full rebuild: CronTasks/GraphRefresh.groovy (static start(Object)
  receives the framework Connection, iterates TenantRegistry.all() with
  TenantSchema.use per tenant, commit/rollback per tenant) scheduled
  `0 2 * * * GraphRefresh` in CronTasks/crontab.  Graph.groovy endpoints:
  neighbors, neighborhood, refresh (admin).  CaseDetail gains a
  Relationships popup (grid of predicate/direction/entity/type/source fact,
  Expand Selected re-centers on a neighbor, Back returns to the case
  entity).  GraphTest: verify->edge / reject->gone, who-is-connected +
  depth-2 traversal, expired facts drop on refresh, refresh reproduces the
  projection exactly (tamper rows removed).

- **Phase 17 (2026-07-10): Procedure learning & promotion — complete; 413/413
  JUnit + 24/24 Playwright green.**  No schema change.  **Ad-hoc run
  tracking:** every tool-invoking chat interaction (create_case, add_note,
  create_task, add_fact, draft_invoice) is recorded as an ad-hoc run — an
  llm_procedure_run row with procedure_id NULL, goal_text = the message,
  state_json {adHoc, intent}, result_json = the structured response — and the
  orchestrator passes the run id into every ToolContext, so the run's tool
  calls are linked via the existing llm_tool_call.procedure_run_id.
  ProcedureLearningService: beginAdHocRun/completeAdHocRun (best-effort,
  never breaks chat), recentAdHocRuns, suggest() (deterministic grouping of
  completed ad-hoc intents, threshold 3, intents already covered by an
  ACTIVE procedure excluded), draftFromRuns/draftFromIntent (run goals +
  tool calls -> LlmClient.draftProcedure; deterministic fallback draft that
  replays the run's tool calls when the LLM is down; **result is ALWAYS a
  draft** — activation is a separate human act), versions(name).  Chat:
  "Turn what we just did into a reusable procedure" -> create_procedure
  intent (mock rule checked first) -> actCreateProcedure drafts from the
  caller's recent same-intent ad-hoc runs and answers with the
  review-required notice.  Procedures screen additions: Suggested
  Procedures grid + draft-from-suggestion, Edit (New Version) popup (steps
  JSON validated client-side; ProcedureService.newVersion), Versions popup
  (history per name), all admin-gated; Recent Runs now includes ad-hoc runs
  ('(ad hoc)').  Endpoints: suggestions, draftFromSuggestion, newVersion,
  versions.  ProcedureLearningTest (6 tests): tracking with tool-call
  linkage, LLM-fixture draft, suggestion threshold + coverage exclusion,
  edit->activate->run lifecycle with version history, chat entry point,
  no-fixture mock default; learning.spec.js drives chat->draft->activate in
  the browser.

- **Phase 16 (2026-07-10): HR employee cases — complete; 407/407 JUnit +
  22/22 Playwright green.**  Employees on the universal memory (employee
  entity + employee case; case status IS the employment status:
  onboarding/active/on_leave/terminated).  **New HR privacy permissions**
  (V012 grants to tenant_admin only): llmbase.hr.write gates every HR
  mutation; llmbase.hr.read gates seeing employee content ANYWHERE —
  RetrievalService now filters employee cases/entities/facts/documents from
  keyword search, returns an empty context for case-scoped requests on an
  employee case (as if it did not exist), and CaseFileService.list (+
  case.searchCases tool, Cases screen) hides employee cases; searchCases/
  searchEntities/searchFacts/searchDocuments and CaseFileService.list now
  take the Actor.  HRService: createEmployee (+role_title fact),
  setRoleTitle (superseding fact with history + event), updateStatus
  (evented + audited + employment_status fact; **termination approval-gated**
  via the standard self-gating pattern — terminate_employee approval whose
  proposed action re-invokes hr.updateEmployeeStatus), createOnboardingTasks
  (default 5-item checklist or custom, metadata onboarding:true),
  addDocument (pipeline type hr_document), list (hr.read).  Four hr.* tools,
  all hr.write (catalog 41).  Employees screen (/llmbase/employees, nav gated on
  hr.read): grid with title + status, create, onboarding checklist,
  set-title, status flow (terminated -> approval notice), HR document popup,
  open case.  HRTest (8 tests) incl. the privacy matrix (staff vs HR
  visibility across retrieval, case-scoped context, case lists, fact
  search) and the termination gate through ApprovalService.resolve;
  employees.spec.js drives the UI incl. the gate; readonly gating test
  asserts the Employees nav is hidden.

- **Phase 15 (2026-07-10): Applicant tracking MVP — complete; 399/399 JUnit +
  20/20 Playwright green.**  No new tables — applicants live on the universal
  memory: applicant entity + applicant case file (case status IS the
  applicant status: new/screening/interview/offer_possible/rejected/hired),
  role as a job_requisition entity (found-or-created by name) linked by an
  applied_for fact.  Resumes go through the Phase 9 document pipeline
  (importText type 'resume'), so extracted candidate facts (skills,
  years_experience, education, location, compensation, availability,
  concerns) are **unverified + source-linked** for human review in the
  existing facts panel.  New LlmClient op screeningQuestions(ctx) ->
  {questions:[...]} (interface + AbstractLlmClient validation + Prompts +
  Mock deterministic default: one question per skill/concern fact + basics);
  generated questions are appended to the timeline
  (screening_questions_generated).  Status changes are evented
  (applicant_status_changed) + audited + projected as an applicant_status
  fact (prior fact closed via valid_to).  **Rejection is approval-gated**:
  updateStatus('rejected') without an approved reject_applicant approval for
  that case only CREATES the approval request; approving in the inbox
  re-invokes applicant.updateApplicantStatus through the ToolRegistry and
  the deterministic gate then passes (same self-gating pattern as invoice
  send).  Six applicant.* tools (catalog 37; fullActor 32).  Agent:
  "Start an applicant case for NAME for the ROLE role" routes create_case
  intent with caseType applicant through applicant.createApplicantCase
  (regex name/role parse).  Applicants screen (/llmbase/applicants): grid with
  role + status, new-applicant popup, resume popup (store + auto fact
  extraction), screening-questions popup, status popup (rejected -> approval
  notice), interview-task popup, open case.  ApplicantTest (8 tests) covers
  the spec's five plus the rejection gate end-to-end (resolve -> registry ->
  status), requisition reuse, and the chat entry point;
  applicants.spec.js covers the UI flows incl. the rejection-needs-approval
  notice.

- **Phase 14 (2026-07-10): Approval inbox + consequential-action gates —
  INITIAL MVP COMPLETE; 391/391 JUnit + 16/16 Playwright green.**
  ApprovalService.resolve: llmbase.approval.resolve required (denial audited);
  four-eyes rule — the requester can never resolve their own request
  (`LlmBaseAllowSelfApproval` overrides, default false; attempts audited);
  atomic first-resolver-wins via a guarded raw-PreparedStatement
  `UPDATE ... WHERE status = 'pending'` (loser gets "already approved/rejected
  by X").  On approve: a linked procedure run resumes through the engine, or
  the stored proposed action executes **through the ToolRegistry only** — a
  failed execution throws, rolling the whole resolution back so the approval
  stays pending and retryable.  On reject: linked run marked rejected.
  Resolution is deliberately NOT an agent tool — only a human via the UI.
  The resolver must themselves hold the permissions of the action they
  approve (the tool re-checks against the resolver) — approving executes
  under the approver's name.  InvoiceService.sendApprovedInvoice: requires
  llmbase.invoice.send AND an *approved* send_invoice approval naming that
  exact invoice (deterministic gate — even direct tool invocation cannot
  bypass it); guarded status flip pending_send_approval -> sent; time
  entries -> billed; invoice_sent event.  "Sent" = durably recorded as sent
  (delivery integration arrives with accounting).  invoice.sendApprovedInvoice
  tool (catalog 31).  Approvals.groovy (inbox/pendingCount/resolve) +
  Approvals screen (pending + recently-resolved grids, review popup showing
  the verbatim proposed action, approve/reject with reason, reject requires a
  reason, open-case); Shell nav gated on approval.resolve with a pending-count
  badge.  ApprovalTest covers the spec's four safety tests (gate-not-execute,
  unauthorized blocked, approve resumes run, reject stops run) plus
  first-resolver-wins, self-approval blocked, registry-only execution, direct
  send refused, and the MVP checkpoint story (chat draft -> human-approved
  send) with MockLlmClient.  Manual verification with a real Ollama provider
  is pending (Ollama not running on this machine).  Ops note: dev
  application.ini now pins the C3P0 pool to min 5 / initial 5 / max 30 — the
  auto-sized pool (32 cores -> initial 64) exhausted PostgreSQL's ~100
  connection slots and made the JUnit suite fail to connect while the dev
  backend was up.

- **Phase 13 (2026-07-10): Draft invoicing MVP — complete; 381/381 JUnit +
  14/14 Playwright green.**  V011: llm_project.hourly_rate, llm_invoice,
  llm_invoice_line with a partial unique index on time_entry_id (the DB-level
  backstop against double billing), and activates the seeded 'Draft invoice
  from approved time' procedure.  InvoiceService: validateDraftInvoice
  (readiness + excluded-work counts by reason), createDraftInvoice —
  BigDecimal setScale(2, HALF_UP) totals computed in code (never the LLM),
  each time entry claimed by a guarded raw-PreparedStatement UPDATE
  (`... where billing_status = 'unbilled'`, rolls back unless exactly 1 row),
  invoice_drafted event on the customer case; getInvoice/listInvoices;
  requestSendApproval -> pending_send_approval + ApprovalService request
  whose proposedAction is the invoice.sendApprovedInvoice tool (Phase 14
  executes it); cancelDraft releases entries to unbilled.  Five invoice.*
  tools (catalog 30; readonly sees 10).  AgentOrchestrator draft_invoice
  intent + actDraftInvoice: resolves the customer from message keywords via
  CRMService.search, validate -> create through the ToolRegistry only,
  answer explains exclusions and ends "No invoice was sent or posted." (the
  the first incarnation's MVP story, covered end-to-end by
  InvoiceTest.endToEndStory_prepareDraftInvoiceThroughChat).  Invoices
  screen (/llmbase/invoices): readiness check, create draft, detail popup with
  lines, request-send-approval, cancel.  **Regression found & fixed:**
  ContextBudget measured the whole serialized context, so the (untrimmable)
  30-tool catalog alone exceeded the 12,000-char budget and drained every
  retrieved section — including the case file a case-scoped chat depends on,
  which silently skipped chat_message/agent_response timeline events.  The
  budget now measures only the six trimmable sections (test:
  fixedToolCatalogNeverEvictsEvidence).  Also stabilized the readonly-gating
  Playwright test (wait for grid rows, not just the grid shell).

- **Phase 12 (2026-07-10): Time tracking MVP — complete; 374/374 tests
  green.**  V010 llm_time_entry; TimeTrackingService with deterministic
  validation the LLM can never bypass (positive hours <= 24, work date,
  project, worker person-entity required); approval flow draft -> submitted
  -> approved|rejected (approve/reject need llmbase.approval.resolve); ONLY
  approved + billable + unbilled entries are invoice-eligible
  (searchApprovedUnbilledTime, project- or customer-scoped); deterministic
  per-status hour summaries.  Six time.* tools (catalog 25).  Time screen
  (/llmbase/time): project picker, entries grid, new/submit/approve/reject,
  totals line.

- **Phase 11 (2026-07-10): Project management MVP — complete; 368/368 tests
  green.**  V009 llm_project (customer-linked, own project entity + case
  file); ProjectService: blockers recorded as fact ('blocked_by' on the
  project entity) + open high-priority task + project_blocked event; risks as
  facts + events; milestones as typed dated tasks (metadata milestone:true)
  + events; evidence-grounded status summaries; status changes evented +
  audited.  Seven project.* tools via the ProjectTools factory (catalog now
  19).  Projects screen (/llmbase/projects): search, create (customer dropdown),
  blockers/milestones popups, status popup, open case.

- **Phase 10 (2026-07-10): CRM MVP — complete; 363/363 tests green.**
  V008 llm_customer (entity + case file joined); CRMService: createCustomer
  (entity + record + case in one op, duplicate-name guard), contacts as
  person entities linked by relationship facts (contact_of /
  decision_maker_for / billing_contact_for; rejected facts drop off),
  evidence-grounded status summary via LLM over retrieved case memory,
  status updates evented + audited.  Five crm.* tools registered (catalog
  now 12 tools).  Agent gains procedure auto-selection for intents without a
  built-in handler (findForIntent -> run engine; waiting states surface as
  missing_information / requires_approval).  Customers screen
  (/llmbase/customers): search, create->case, contacts panel, status popup.

- **Phase 9 (2026-07-10): Document ingestion + fact extraction — complete;
  357/357 tests green.**  DocumentIngestService: text import and multipart
  upload (files under the tenant's external_file_root beneath
  LlmBaseDocumentDir, hash-named); PDF text extraction via PDFBox (added its
  missing transitive dep commons-logging to foreignLibs); deterministic
  paragraph chunking into llm_document_chunk (V007) with keyword chunk search
  (vector indexing hook marked for when LlmBaseVectorEnabled);
  LLM fact extraction -> UNVERIFIED facts linked to the document's source,
  unknown subjects become reviewable 'mention' entities.  CaseDetail gains a
  Documents panel (import/upload/view/extract) and fact Verify/Reject buttons
  (llmbase.fact.verify).  Endpoint services/llmbase/Documents.

- **Phase 8 (2026-07-10): Procedure engine — complete; 351/351 tests green.**
  ProcedureService (CRUD, versioning: new version = new draft row, activation
  deprecates prior active of same name; findForIntent trigger matching) and
  ProcedureRunEngine (durable state in llm_procedure_run.state_json persisted
  after every step; step types retrieve_context / llm_plan / tool_call /
  approval_request [pauses waiting_approval] / human_input [pauses
  waiting_input] / llm_response; resume() continues after approval or with
  supplied input; failed tools fail the run cleanly; run lifecycle events on
  the case).  Tool arguments: run input is a pool filtered to each tool's
  schema; declared step arguments win.  V006 seeds six procedures (invoice/
  applicant ones as drafts until their phases).  Procedures screen (view/
  activate/deprecate + runs viewer), Run Procedure from CaseDetail.  Agent
  auto-selection of procedures is deferred to Phase 10 where it becomes
  meaningful (customer status).

- **Phase 7 (2026-07-10): Agent orchestrator MVP — complete; 344/344 JUnit +
  14/14 Playwright green; live-verified.**  AgentOrchestrator.handleUserMessage:
  retrieve context -> classify intent (validated LLM output) -> read-only
  answers grounded in evidence, or safe actions through the ToolRegistry only
  (create case / add note / create task / add fact via extraction + entity
  resolution); ambiguous targets become missing_information, never guesses;
  case-scoped chats append chat_message/agent_response events.  Endpoint
  services/llmbase/Agent.ask (setTimeout(0)).  Chat workspace screen:
  transcript, evidence grid, recommended-action buttons (open_case), case-
  scoped chat at /llmbase/chat/:id reachable from CaseDetail's Chat button.

- **Phase 6 (2026-07-10): Tool registry — complete; 337/337 tests green.**
  com.llmbase.tool: BusinessTool (name/description/JSON-Schema args/required
  permission/execute), ToolContext, ToolResult (model-visible failures),
  ArgValidator (typed properties + required + enum; unknown args rejected),
  ToolRegistry (validate -> permission -> execute; every invocation recorded
  in llm_tool_call + audited; catalog permission-filtered for the planner and
  wired into WorkingContext.availableTools).  Initial tools:
  case.createCaseFile/addNote/searchCases, entity.findOrCreateEntity,
  fact.addFact, task.createTask, approval.requestApproval (creates a pending
  llm_approval via the new com.llmbase.approval.ApprovalService — resolution
  arrives in Phase 14).  No generic SQL/code tool exists, ever.

- **Phase 5 (2026-07-10): Retrieval and context assembly — complete; 330/330
  tests green.**  com.llmbase.retrieval: WorkingContext (message, user, perms,
  cases/entities/facts/events/documents/tasks + hooks for procedures/tools),
  RetrievalService.assemble (case-scoped load, or keyword search over cases/
  entities/facts/documents with the top case's recent activity pulled in;
  read-permission checked; vector merge point stubbed until Phase 9),
  ContextBudget (per-section caps + deterministic char-budget trimming,
  newest kept).  Evidence drawer UI lands with the Phase 7 chat.

- **Phase 4 (2026-07-10): LLM abstraction + mock — complete; 324/324 tests
  green.**  com.llmbase.llm package: LlmClient interface, AbstractLlmClient
  (validate + one retry + external guard + prompt logging), LlmJsonValidator
  (fence/prose-tolerant extraction, typed field specs), Prompts (centralized,
  injection defense), MockLlmClient (fixtures + deterministic defaults),
  OllamaLlmClient (framework chat API), LlmClients factory.  No test touches
  a network or model.
- **Phase 3 (2026-07-10): Permission and audit foundation — complete;
  311/311 tests green; live-verified end to end on Tomcat (shifted ports,
  running alongside the other project).**  Live checks: admin tenant can
  list tenants+versions; demo tenant is denied provisioning; a readonly user
  can read but is denied case creation, and the
  denial lands durably in llm_audit (found+fixed live: denials must
  rollback-then-commit their audit row or the failed request's rollback erases
  it — see Actor.require).
  V005 security/audit schema (roles seeded per tenant); Actor/Permissions/
  PermissionService/AuditService/UserAdminService (com.llmbase.security);
  all mutating engine methods permission-checked + audited; login loads and
  refreshes the permission set; endpoints Security/UserAdmin/TenantAdmin/Audit;
  screens: role-aware Users, Tenants (provisioning + per-tenant schema
  versions), Audit; permission-gated navigation and case-screen actions.
  Also: package renamed org.llmbase → com.llmbase (owner's decision).
- **Phase 2 (2026-07-10): Universal business memory + multi-tenant foundation —
  complete; 305/305 tests green; live-verified end to end on Tomcat**
  (tenant login demo+admin, case/note/task with event trail, cross-tenant
  isolation on the live pool, failed-login logging).
  PostgreSQL switch (dev db; separate test db); admin/master/UUID
  tenant schemas with `SchemaMigrator` (sequential versions, SQL+Groovy,
  per-schema catch-up, gap/duplicate rejection), `TenantRegistry`,
  `TenantProvisioner`, `Seeder`; core `RequestConnectionPreparer` hook +
  `LlmBaseConnectionPreparer`; tenant-aware `Login.groovy` (company field on
  login screens); memory services (Entity/CaseFile/Source/Fact/Event/Task/
  Document/Decision/BusinessMemory) with events on every case-visible change
  and a DB trigger enforcing append-only events; endpoints (CaseFiles,
  Entities, Facts, Tasks); Cases + CaseDetail screens with `/llmbase/case/:id`
  route.  Dev db migrated + seeded via the production code path (tenants
  `admin`/`demo`, user kiss/password each).
- **Phase 1 (2026-07-10): Application skeleton — complete and verified.**
  Created `com.llmbase` Config/LlmBase + placeholder engine classes
  (BusinessMemoryService, CaseFileService, EntityService, FactService,
  EventService, ProcedureService, ToolRegistry, AgentOrchestrator),
  `services.llmbase.Health` (ping/status), the `/llmbase` shell + five placeholder
  screens, routes, the LlmBase* config block, and `com.llmbase.ConfigTest`.
  Verified live: dotted service paths (`services/llmbase/Health`) resolve;
  unauthenticated `ping` and authenticated `status` return correct JSON;
  precompiled `com.llmbase` classes callable from Groovy services; all new
  screen files served on :8000; full test suite 287/287 green.
  Gotcha found: `MainServlet.getEnvironment` returns `Object`, not `String` —
  convert with `toString()`.

## Ports (shifted so another Kiss project never clashes)

**This project's default ports are the consecutive 8100 block** (`portBase =
8100` in `src/main/precompiled/Tasks.java`, owner's decision): frontend
**8100**, backend **8101**, Tomcat shutdown **8102**, debug **8103**.  A plain
`./bld develop` / `./bld startBackend` uses them — no flags needed; browse to
**http://localhost:8100**.  `index.js` pairs the backend to the frontend port
by convention (backend = frontend + 1), so the browser calls the right
backend automatically.  The 8000-8099 and 9000-9099 ranges belong to the
owner's other project (tomcat 8080, several static frontends 8000/8001/...,
debug 9000) — never bind anything there.  Unit tests bind no ports;
PostgreSQL is shared safely (separate databases).

## Dev Notes

- Default sample login: user `kiss` / `password`.
- Long LLM calls from services must call `servlet.setTimeout(0)` (see
  `services/OllamaQuery.groovy`).
- `./bld develop` waits on a keypress and stops Tomcat on EOF — for detached
  operation use `./bld startBackend` / `./bld startFrontend`
  (`stopBackend` / `stopFrontend` to stop). If Tomcat logs
  `Failed to initialize component [Connector["http-nio-8080"]]`, a previous
  instance still holds the port.
