# LLMBase — Specification

This document specifies LLMBase. It also records the repository-grounded plan by
which the pre-built ERP this system grew out of was converted into it — a
conversion that is complete (§8 marks every phase DONE). That earlier system's
specification and marketing description have been removed from the repository;
its architecture decisions survive in `LLMBase-Plan.md` (D1-D12) and still
govern this system. `AI/ApplicationDetails.md`
continues to hold running application-specific notes and the phase log.

---

## 1. Purpose

Morph the system into a **self-building application platform**. The delivered
system is a near-empty **kernel** containing only:

1. An LLM (chat provider, per tenant)
2. An embeddings LLM (per tenant)
3. PostgreSQL

plus the minimum surrounding machinery: login/tenancy, users/roles/audit,
LLM settings, and a chat. Everything else — tables, columns, encryption of
particular columns, CRUD forms, navigation buttons, relationships — is created
by **talking to the system**. Nothing domain-specific is code.

### The canonical narrative (drives design and acceptance testing)

1. *"I have employees. I keep their name, home address, personal phone number,
   personal email address, and start date."* → the system creates whatever SQL
   tables it needs.
2. *"I also store the employee's social security number. That number must be
   encrypted."* → the system adds the column and ensures it is stored encrypted.
3. *"I need an input form for these employees — a CRUD form."* then *"Add a
   button to get to the form."* → the system builds the form and the nav button.
4. *"I like the fields in a different order."* → the system reorders the fields
   on the screen. No code.
5. *"I want to track projects"* (+ fields) → new entity, form, button, as asked.
6. *"I assign employees to projects."* → the system builds the required tables
   (a junction table), columns, and CRUD forms.

Ultimately, given enough instructions, the system must be able to do everything
the first-incarnation ERP did.

### Two kinds of conversation

- **Build mode** — instructions about what the application *is* and how it
  should work ("I have employees…", "reorder the fields"). Every applied build
  instruction is durably logged and replayable.
- **Use mode** — actually using the built application ("add employee John
  Smith…"), plus the generated forms themselves.

Build instructions are saved so the application can be **replayed** into a
fresh tenant to produce another copy (see §5, Replay).

---

## 2. Non-Negotiable Architectural Rules

1. **The LLM never emits SQL, DDL, HTML, or identifiers that are executed or
   rendered directly.** In Build mode the LLM *compiles* English into a small,
   fixed vocabulary of structured **build ops** (JSON). Deterministic engines
   validate the ops against the catalog and generate all SQL and UI themselves.
   (Same philosophy the first incarnation proved with PanelValidator and
   deterministic invoice math: LLM proposes, deterministic code disposes.)
2. **Nothing is applied without the user's confirmation.** The builder shows a
   plan (plain English + the ops); the user confirms; then it is applied.
   Destructive ops (physical drop of data) require a second, explicit
   confirmation naming what will be destroyed.
3. **The build log is append-only and stores BOTH forms** of every applied
   instruction: the user's English and the compiled ops. Replay supports both
   modes — exact (ops) and reinterpret (English). Failed/cancelled compilations
   are not part of the replayable log.
4. **Ops reference names, never database ids**, so an exported script is
   portable to a fresh tenant.
5. **Namespace separation.** Kernel tables keep their existing names
   (`llm_*`, `users`); catalog tables are `app_*`; dynamically built user
   tables are prefixed `d_` (e.g. `d_employee`). Generated identifiers are
   sanitized snake_case, checked against reserved words and existing names —
   never taken raw from the LLM.
6. **Secrets and keys live in `application.ini`** (Kiss rule). One
   installation-wide encryption key for encrypted fields.
7. **Everything is audited** (existing `llm_audit` + `Actor.require`
   machinery), and every build op application is additionally recorded in the
   build log with actor and timestamp.
8. **Deterministic mock LLM** rules keep the whole system runnable and the
   entire test suite green with no LLM server (existing `MockLlmClient`
   pattern extends to build-op compilation).
9. **Kiss conventions preserved**: engine in `src/main/precompiled/com/llmbase`
   (build + restart), thin hot-reloaded Groovy endpoints in
   `src/main/backend/services/llmbase`, screens under
   `src/main/frontend/screens/llmbase`, secrets in `application.ini`,
   PostgreSQL date/time integer conventions, `BigDecimal` HALF_UP for money.
10. **Tenant = application instance.** The schema-per-tenant runtime is kept
    exactly as built; each tenant carries its own catalog, build log, and
    dynamic tables, and moves/backs up as one schema (`pg_dump --schema`).

---

## 3. Terminology

- **Kernel** — the code that ships: tenancy, security, LLM plumbing, chat,
  catalog machinery, schema engine, generic data service, dynamic UI renderer.
- **Catalog** — per-tenant metadata describing the built application:
  entities, fields, relationships, forms, nav items (`app_*` tables).
- **Entity** — a user-defined record type (e.g. *employee*); stored in one
  dynamic table `d_<name>`.
- **Field** — a typed column of an entity, with flags (required, encrypted)
  and a display order.
- **Relationship** — many-to-one (a *reference* field) or many-to-many
  (a junction table `d_<name>`).
- **Form** — a CRUD screen definition over one entity (grid + edit popup),
  with its own field order.
- **Nav item** — a button in the shell that opens a form.
- **Build instruction** — one confirmed, applied Build-mode utterance;
  one row in the build log holding the English and the compiled ops.
- **Build op** — one structured operation from the fixed vocabulary (§5).
- **Build script** — the exported, ordered build log (JSON file).
- **Replay** — applying a build script to a fresh tenant. *Exact* replay
  executes the ops (identical copy, no LLM). *Reinterpret* replay re-compiles
  the English through the current LLM (a fresh derivation; may differ).
- **Build mode / Use mode** — the two chat modes (§2, rule and §6.6).

---

## 4. The Strip — what survives, what is removed

Nothing from the old data model needs to be retained (owner decision,
2026-07-22). Work happens on trunk. Strip first (M2), then build up — the
stripped system is exactly the near-empty kernel described in §1.

### Kernel — kept (largely as-is)

| Area | Pieces |
|---|---|
| Tenancy | `com.llmbase.tenant.*` (TenantProvisioner, TenantRegistry, TenantSchema, TenantId, LlmBaseConnectionPreparer, Seeder slimmed), `services/llmbase/TenantAdmin.groovy`, Tenants screen, admin tenant |
| Security | `com.llmbase.security.*` (Actor, PermissionService, Permissions slimmed, AuditService, UserAdminService), Users + Audit screens, `Security.groovy`, `UserAdmin.groovy`, `Audit.groovy` |
| LLM plumbing | `com.llmbase.llm.*` — LlmClient/AbstractLlmClient/MockLlmClient/Metered + all provider clients, LlmClients cache, TenantLlmSettings, Embeddings, ProviderProbe, Prompts (rewritten), LlmJsonValidator; LLM Settings screen |
| Chat | `AgentOrchestrator` (heavily slimmed), `ConversationService` + turns, Chat screen, `Agent.groovy`; `SystemKnowledge` (rewritten for the new system in M6) |
| Memories | `MemoryService` (user/tenant scopes, embeddings, recall), Memories screen, `Memory.groovy` |
| Vector infra | pgvector extension (admin stream), memory embeddings, `VectorIndexService` core (document parts removed) |
| Observability | `Metrics`, Observability screen (slimmed: LLM ops + tool outcomes) |
| Tool machinery | `ToolRegistry`, `BusinessTool`, `ToolContext`, `ToolResult`, `ArgValidator` — the registry survives; all 46 static tools are removed except `memory.remember`. M9 registers catalog-generated tools here |
| Ops/infra | Health (ping/status), Dashboard screen (system status section only), SafetyCheck (slimmed), Config, Json, SchemaMigrator, ChangePassword, Login, KissInit |

### Removed (SVN history keeps everything)

- **Precompiled packages**: accounting, applicant, approval, crm, document,
  graph, hr, importer, invoice, procedure, project, time, ui
  (SafePanel/PanelValidator), tool/tools (all static tools except memory), and
  from memory/: BusinessMemoryService, CaseFileService, DecisionService,
  DocumentService, EntityService, EventService, FactService, SourceService,
  TaskService.
- **Services**: Accounting, Applicants, Approvals, CaseFiles, Crm, Documents,
  Employees, Entities, Facts, Graph, Imports, Invoices, Panels, Procedures,
  Projects, Tasks, Time.
- **Screens**: Accounting, Applicants, Approvals, Cases, CaseDetail,
  Customers, Employees, Import, Invoices, Procedures, Projects, TaskBoard,
  Time. `SafePanel.js`.
- **Retrieval**: RetrievalService/WorkingContext/ContextBudget are slimmed to
  memories + conversation turns (+ catalog context from M6 on); document/case
  retrieval goes away with the data model.
- **Cron**: GraphRefresh.
- **Tests**: all domain-module JUnit + Playwright specs; kernel tests kept.
- **Migrations**: the tenant stream V001–V021 is **re-baselined** (D-M3) into
  a fresh kernel-only V001; the dev database is recreated.
- **Docs**: docs/*, user-manual/, DEPLOYMENT.md sections describing removed
  features — updated in M2 (minimal) and fully rewritten in M10.

---

## 5. Build Ops — the vocabulary (v1)

Ops are JSON objects. Every op references entities/fields/forms **by name**.
The vocabulary is deliberately small; it grows in later phases (M11+).

```json
{"op":"define_entity","name":"employee","label":"Employee",
 "fields":[
   {"name":"name","type":"text","required":true},
   {"name":"home_address","type":"text"},
   {"name":"personal_phone","type":"text"},
   {"name":"personal_email","type":"text"},
   {"name":"start_date","type":"date"}]}

{"op":"add_field","entity":"employee",
 "field":{"name":"ssn","type":"text","encrypted":true,
          "label":"Social Security Number"}}

{"op":"alter_field","entity":"employee","field":"ssn",
 "set":{"required":true}}                  // also: label, encrypted (see D-M8)

{"op":"rename_field","entity":"employee","from":"ssn","to":"ssan"}

{"op":"remove_field","entity":"employee","field":"ssan"}   // soft: hidden,
                                                           // column retained
{"op":"drop_field_data","entity":"employee","field":"ssan"} // physical drop;
                                                           // double-confirmed

{"op":"define_lookup","name":"employee_status",
 "values":[{"value":"active","label":"Active"},
           {"value":"inactive","label":"Inactive"}]}

{"op":"add_field","entity":"employee",
 "field":{"name":"status","type":"lookup","lookup":"employee_status"}}

{"op":"define_relationship","name":"employee_project",
 "kind":"many_to_many","from":"employee","to":"project"}
 // many-to-one is not a relationship op; it is a field:
 // {"name":"department","type":"reference","entity":"department"}

{"op":"define_form","name":"employees","entity":"employee",
 "label":"Employees"}                       // defaults: all active fields,
                                            // catalog display order
{"op":"reorder_form_fields","form":"employees",
 "order":["name","start_date","personal_email","personal_phone",
          "home_address","ssn"]}

{"op":"add_nav_item","label":"Employees","form":"employees"}
{"op":"remove_nav_item","form":"employees"}

{"op":"rename_entity","from":"employee","to":"staff_member"}
{"op":"remove_entity","name":"staff_member"}      // soft
{"op":"drop_entity_data","name":"staff_member"}   // physical; double-confirmed
```

**Field type system** (fixed set; each type maps to a PostgreSQL column and a
Kiss component — the LLM only ever picks from this list):

| type | PostgreSQL | Kiss component | Notes |
|---|---|---|---|
| text | text | text-input | |
| longtext | text | textbox-input | multiline |
| integer | integer | numeric-input | |
| money | decimal(14,2) | numeric-input (dollar) | BigDecimal HALF_UP |
| decimal | decimal(18,6) | numeric-input | general numeric |
| date | integer | date-input | Kiss YYYYMMDD convention |
| time | integer | time-input | Kiss HHMM convention |
| datetime | timestamp | text render v1 | editing UI later phase |
| boolean | boolean | check-box | |
| lookup | text | drop-down | values from `app_lookup_value` |
| reference | bigint FK | drop-down | rows of the target entity, shown by its label field |

**Encrypted fields**: any `text` field may set `"encrypted": true`. Stored as
text (encrypted + Base64) via `org.kissweb.Crypto` with the installation key
(`application.ini`); encrypt/decrypt happens ONLY inside the generic data
service. Documented limitation: no SQL search/sort on encrypted columns; they
are excluded from grid search and from embeddings/retrieval.

**Identifier rules** (enforced by the engine, never by the LLM): lowercase
snake_case matching `[a-z][a-z0-9_]{0,47}`; PostgreSQL reserved words and the
prefixes `app_`, `llm_`, `d_` rejected; uniqueness enforced per scope. The LLM
proposes labels and names; the engine derives/sanitizes final names and the
plan shown to the user displays them.

**Dynamic tables**: `d_<entity>` with `id bigint generated always as identity
primary key`, `created_at timestamp default now()`, `updated_at timestamp`,
plus the fields. Junction: `d_<relationship>` with the two FK columns, unique
pair constraint, `id` PK. Every entity has a **label field** (first required
text field by default; overridable via `alter_entity` set `label_field`) used
wherever a record is shown as a dropdown choice or reference.

---

## 6. Architecture — new kernel components

All new engine code in `src/main/precompiled/com/llmbase/`; new endpoints in
`src/main/backend/services/llmbase/`; screens under
`src/main/frontend/screens/llmbase/`.

### 6.1 Catalog (`com.llmbase.catalog`)

Kernel tables (per tenant schema, in the new V001 baseline):

```
app_entity        (entity_id identity PK, name unique, label, table_name,
                   label_field, active bool)
app_field         (field_id PK, entity_id FK, name, label, type, required,
                   encrypted, lookup_id NULL, ref_entity_id NULL,
                   display_order, active bool; unique (entity_id, name))
app_lookup        (lookup_id PK, name unique)
app_lookup_value  (value_id PK, lookup_id FK, value, label, display_order)
app_relationship  (rel_id PK, name unique, kind 'many_to_many',
                   from_entity_id FK, to_entity_id FK, junction_table)
app_form          (form_id PK, name unique, entity_id FK, label, active bool)
app_form_field    (form_id FK, field_id FK, display_order;
                   PK (form_id, field_id))
app_nav           (nav_id PK, label, form_id FK, display_order, active bool)
app_build_log     (seq integer PK — dense, ordered per tenant;
                   instruction_text, ops_json, applied_at, applied_by,
                   status 'applied')
```

`Catalog` loads/serves the tenant's definition (cached per tenant, invalidated
on any applied op — same pattern as `LlmClients.ensureLoaded`).
`CatalogJson.describe()` renders the catalog compactly for LLM context and for
the frontend (forms, nav).

### 6.2 Schema Engine (`com.llmbase.builder.SchemaEngine`)

Translates validated ops into DDL + catalog rows, in **one transaction** per
instruction (PostgreSQL DDL is transactional — an op batch either fully
applies or fully rolls back, catalog and tables always consistent). Build-op
application is serialized per tenant (advisory lock). Soft removes only flag
`active=false`; physical drops are separate double-confirmed ops. Rename ops
issue `ALTER ... RENAME` and update the catalog; ordered replay handles
renames naturally because ops are applied in sequence.

### 6.3 Build Op Validator (`com.llmbase.builder.OpValidator`)

Deterministic validation of an op batch against the current catalog +
identifier rules + type system: unknown entity/field/form/lookup, duplicate
names, bad types, encrypted on non-text, reference to missing entity,
reorder list not a permutation of the form's fields, etc. Returns precise,
per-op errors — these feed the LLM's one validation-retry (existing
`AbstractLlmClient` pattern) and, if still failing, the user sees the errors.

### 6.4 Generic Data Service (`com.llmbase.data.DynamicDataService` + `services/llmbase/AppData.groovy`)

One service for all entities, driven by the catalog:
`list(entity, search)`, `get(entity, id)`, `save(entity, id?, values)`,
`delete(entity, id)`, `junctionList/junctionSet(relationship, fromId, toIds)`.
Responsibilities: type coercion per the type table, required validation,
lookup/reference existence checks, encryption/decryption of flagged fields,
`Actor.require` permission checks (v1: `llmbase.read` / `llmbase.write` —
per-entity permissions are a later-phase op), audit rows. All SQL built with
the Kiss Record/Command API against `d_*` tables — identifiers come from the
catalog (already sanitized), values are always parameterized.

### 6.5 Dynamic UI

- **DynamicForm** (`screens/llmbase/DynamicForm/`) — ONE generic screen:
  AG-Grid list (columns from the form definition; encrypted fields masked in
  the grid) + edit popup whose inputs are built from Kiss components per the
  type table, in the form's field order. Driven entirely by
  `AppData.describeForm(form)` — no per-entity frontend files, so "reorder
  the fields" is a catalog change and a browser refresh.
- **Route**: one registered route `/llmbase/app/:form` (Router path params,
  already supported) loading DynamicForm.
- **Nav**: Shell renders `app_nav` items (via `AppData.nav`) after the
  kernel buttons; a new nav item appears on the next shell refresh.

### 6.6 Builder conversation (`com.llmbase.builder.BuilderService` + `services/llmbase/Builder.groovy`)

Chat gains an explicit **Build / Use** toggle (default Use; a classifier
guard suggests switching when an utterance looks like the other mode —
never silently switches). Build-mode flow:

```
instruction → LlmClient.compileBuildOps(instruction, catalogContext,
                                        recentBuildTurns)
            → OpValidator (errors → one LLM retry with feedback)
            → PLAN shown in chat: English summary + final identifiers + ops
            → user confirms (Apply button; destructive ops require typing
              the entity/field name)
            → SchemaEngine.apply (one transaction)
            → app_build_log row (instruction + ops)  → catalog cache refresh
```

`compileBuildOps` is a new `LlmClient` operation (Prompts + JSON validation +
mock). The **mock** compiles a small deterministic instruction grammar
(anchored patterns, `MemoryService.parseStatement` style) sufficient for the
whole test suite; tests may also inject op batches directly.

### 6.7 Replay & export (`com.llmbase.builder.ReplayService`)

- **Export**: the build log as a JSON build script —
  `{"formatVersion":1,"exportedAt":…,"instructions":[{seq, instruction,
  ops}…]}`. Endpoint + download button (Builder screen area in Chat or LLM
  Settings; final placement in M8).
- **Exact replay**: apply each instruction's **ops** in order to a fresh
  tenant — no LLM, deterministic, identical catalog guaranteed (asserted in
  tests by comparing `CatalogJson.describe()` of source and copy).
- **Reinterpret replay**: feed each instruction's **English** through
  `compileBuildOps` against the evolving catalog of the new tenant —
  interactive (confirm each plan) or batch (auto-apply; stop on validation
  failure). Output may legitimately differ from the original; the new
  tenant's build log records the new compilation.
- **Provisioning**: `TenantProvisioner.createTenant(..., buildScript?)` —
  kernel migrations first, then replay (exact by default).

### 6.8 Use mode over built apps (M9)

`DynamicTools` synthesizes registry tools per active entity —
`app.<entity>.create/update/list/find` (+ junction assign) — wrapping
`DynamicDataService`, so Use-mode chat operates the built application through
the same validated, audited tool path the old system used. Use-mode retrieval
context = catalog summary + memories + conversation turns (+ later, record
search).

---

## 7. Decisions (D-M series)

- **D-M1. Strip early, on trunk.** M2 reduces the system to the kernel before
  anything new is built (owner: "whichever is easier and cleaner"; trunk
  confirmed). SVN history is the archive.
- **D-M2. Replay: both modes.** The build log stores English + ops for every
  instruction (owner decision 2026-07-22). Exact replay (ops; deterministic,
  identical copy) is the default; reinterpret replay (English through the
  LLM) is a supported alternative producing a fresh derivation.
- **D-M3. Re-baseline migrations.** The tenant stream collapses to a fresh
  kernel-only `V001__kernel_baseline.sql` (+ V002 catalog tables if kept
  separate); the admin stream is kept as-is (organization/tenant/pgvector).
  Old migrations are deleted with the strip; dev/test databases are
  recreated. No production tenants exist to upgrade.
- **D-M4. Old data model fully removed** — cases, facts, events, procedures,
  approvals, graph, panels, documents, and all domain modules. Memories and
  conversations stay (kernel: the LLM's own working memory). Approval-inbox
  machinery is removed; the builder's confirm step and double-confirmation on
  destructive ops replace it. If gated approvals are wanted later they return
  as a buildable/op-level feature.
- **D-M5. One installation encryption key** in `application.ini`
  (`LlmBaseEncryptionKey`), used via `org.kissweb.Crypto` only inside
  `DynamicDataService`. Key present = SafetyCheck item green; missing key
  with encrypted fields defined = loud failure at op time, not silent
  plaintext.
- **D-M6. Names, prefixes, packages stay `llmbase`/`LlmBase*`/`com.llmbase`** for
  now — a cosmetic global rename is cheap later and would pollute the morph
  diffs now.
- **D-M7. Ops reference names, not ids** (portability); the engine owns final
  identifier derivation (sanitization rules in §5).
- **D-M8. Encryption flag changes on existing data**: v1 allows
  `encrypted:false→true` (one-time in-transaction re-write of the column) and
  rejects `true→false` (decrypt-in-place) until a later phase decides it.
- **D-M9. Soft remove by default; physical drops are separate ops** with
  double confirmation. Exports/replays include soft-removed elements (they
  are part of history; replay yields the same end state).
- **D-M10. Per-entity permissions deferred** — v1 uses global
  `llmbase.read`/`llmbase.write` for all dynamic data; a `set_entity_permission`
  op arrives in M11+.

---

## 8. Phase Plan

Every phase ends: `./bld -v build` clean, full JUnit suite green
(`./bld unit-tests` + ConsoleLauncher), Playwright green where UI changed,
`AI/ApplicationDetails.md` phase log updated. Nothing is committed without the
owner asking.

### M1 — This document  *(DONE 2026-07-22)*
Owner reviews/approves. Done when approved.

### M2 — The Strip  *(DONE 2026-07-22)*
**Goal**: reduce to the kernel; the system runs, logs in, chats (system
questions + memories), administers tenants/users/LLM settings — nothing else.
- Remove everything in §4 "Removed"; slim AgentOrchestrator (intents:
  system_question, remember, question-over-memories; all domain intents gone),
  RetrievalService (memories + turns), Permissions (read/write/admin/
  user.admin + tenant gate), SafetyCheck, Prompts, SystemKnowledge (temporary
  minimal self-description; full rewrite in M6), Seeder (admin/demo, no
  business data), Dashboard (system status only), Shell nav.
- Re-baseline tenant migrations (D-M3); recreate dev DB; verify fresh boot
  provisions admin+demo and login works.
- Update TestDb + kernel tests; delete domain tests; prune Playwright to
  login/dashboard/users/llm-settings/memories/chat-basics.
- Minimal doc touch-ups (README pointer to this file; DEPLOYMENT.md strip).
**Acceptance**: fresh database → boots, logs in, chat answers a system
question and remembers a memory; suite green; no `d_`/`app_` anything yet.

### M3 — Catalog + Schema Engine + Generic Data Service (no LLM)  *(DONE 2026-07-22)*
**Goal**: ops applied programmatically produce working tables + CRUD via
service calls. Replay-exact works before the builder exists.
- Catalog tables (V-baseline addition), `Catalog`, `CatalogJson`.
- `BuildOp` parsing, `OpValidator`, `SchemaEngine.apply`, `BuildLog`,
  `ReplayService.applyScript` (exact mode) + export.
- `DynamicDataService` + `AppData.groovy` (list/get/save/delete/junction,
  encryption, validation, audit).
- Config: `LlmBaseEncryptionKey`.
**Tests (JUnit, the heart of the morph)**: every op happy path + every
validator rejection; the §1 narrative as an op script — employee entity,
encrypted ssn (verify: value round-trips decrypted via the service AND is not
plaintext in the raw column), form + reorder, project, junction assign;
rename/soft-remove/physical-drop; exact replay into a second tenant schema →
`CatalogJson.describe()` identical; op batch atomicity (failing op rolls back
whole instruction).
**Acceptance**: narrative script builds a working employee/project app
end-to-end through service calls alone.

### M4 — Dynamic UI  *(DONE 2026-07-22)*
**Goal**: the built app is usable in the browser.
- DynamicForm screen (grid + popup from `describeForm`), `/llmbase/app/:form`
  route, Shell nav from `app_nav`, encrypted-field masking in grids.
**Tests**: Playwright — script-built employee app: open form via new nav
button, create/edit/delete an employee, reorder ops change the popup order
after refresh, junction UI assigns an employee to a project.
**Acceptance**: the narrative app is fully operable by mouse.

### M5 — Builder agent (Build mode)  *(DONE 2026-07-22)*
**Goal**: English in, confirmed ops applied, logged.
- `LlmClient.compileBuildOps` (interface, Prompts, JSON validation + retry,
  deterministic mock grammar), `BuilderService`, `Builder.groovy`.
- Chat: Build/Use toggle, plan rendering (summary + identifiers + ops),
  Apply/Cancel, destructive double-confirm, classifier mode-guard.
**Tests**: JUnit (mock) — each narrative sentence compiles to the expected
ops; validation-retry path; destructive confirm required; build log rows
carry both forms. Playwright — build the employee app by typing the
narrative into Build mode.
**Acceptance**: §1 steps 1–4 work conversationally with the mock.

### M6 — The narrative as the acceptance suite + live verification  *(DONE 2026-07-22 — live-verified against Ollama/gemma4)*
**Goal**: lock the canonical story in as regression; prove it on a real model.
- One JUnit end-to-end (mock) executing the full §1 narrative through
  BuilderService; one Playwright equivalent.
- SystemKnowledge rewritten: the system can explain what it is, Build vs Use,
  the type system, encryption, replay.
- Live manual verification against Ollama (owner + Claude, dev box): the
  narrative typed in English, results inspected.
**Acceptance**: suite green with mock; live run produces a working app;
deviations found live are fixed and mock rules updated to match.

### M7 — Replay & export, tenant-from-script  *(DONE 2026-07-22)*
**Goal**: "build another copy of the application."
- Export button/endpoint; `TenantProvisioner.createTenant(..., script)`;
  Tenants screen gains "create from build script" (file upload) with mode
  choice exact/reinterpret; reinterpret batch mode with stop-on-error.
**Tests**: exact replay of the narrative export into a new tenant → identical
catalog + working UI; reinterpret replay with the mock → equivalent app;
tampered script (unknown op / bad name) fails loudly, tenant left clean
(provisioning rolls back).
**Acceptance**: export from tenant A, create tenant B from the file, log into
B, use the employee app.

### M8 — Builder UX hardening  *(DONE 2026-07-22 — deterministic plan lines, recent-build context; further polish owner-driven)*
**Goal**: the conversational rough edges found in M5–M7.
- Ambiguity questions ("Which form did you mean?"), referring to prior
  instructions (embeddings over build log + catalog for context), viewing
  the build history in the UI (read-only build-log screen with the English
  and ops per row), better plan diffs ("this will add 1 column to
  d_employee").
**Acceptance**: owner-driven; punch list from M6 live session cleared.

### M9 — Use mode over built apps  *(DONE 2026-07-22)*
**Goal**: "add employee John Smith…" works in chat.
- `DynamicTools` (catalog-generated registry tools), Use-mode intent routing
  to them, use-mode retrieval context (catalog + memories + turns).
**Tests**: JUnit (mock) create/list/find through chat; encrypted field never
appears in LLM context; permission denial audited. Playwright happy path.
**Acceptance**: conversational CRUD on a script-built app.

### M10 — Documentation rewrite  *(DONE 2026-07-22 — docs/ + README + DEPLOYMENT; a full LaTeX user manual remains an owner decision)*
docs/ + user manual + DEPLOYMENT.md rewritten for the builder; README leads
with it. SafetyCheck items reviewed (encryption key, providers, seeding,
backups).

### M11+ — The long tail (each item = new ops + engine + UI, same pattern)
Validations (regex/range/uniqueness), computed fields, defaults, per-entity
permissions (D-M10), grid column choices & sorting, record search in Use
mode, reports/exports (CSV first), workflow states, scheduled rules,
document/file fields, and — the north star — a maintained build script that
reconstructs the first incarnation's ERP capabilities by instruction alone.

---

## 9. Testing Strategy

- **JUnit against `llmbase_test`** (recreated per run by TestDb) with the mock
  LLM: ops, validator, schema engine, data service, encryption, replay,
  builder compilation (mock grammar), use-mode tools. The M3 op-level suite
  is the foundation everything later leans on.
- **Playwright** against the dev servers: the narrative built and used
  through the real UI (mock provider on the demo tenant, as before).
- **Live LLM verification** at M6 and before any release: the narrative on a
  real model (Ollama), since compile quality is the one thing mocks cannot
  attest.
- **Replay determinism**: every replay test asserts catalog equality via
  `CatalogJson.describe()` string comparison.

## 10. Risk Register

| Risk | Mitigation |
|---|---|
| LLM compiles English to wrong ops | Plan+confirm before apply; ops are inspectable; validator catches structural errors; live verification phase; mock keeps tests deterministic |
| DDL corruption / half-applied instruction | One transaction per instruction (PG transactional DDL); per-tenant advisory lock; atomicity test in M3 |
| Identifier collisions/injection | Engine-owned sanitization (§5); values always parameterized; identifiers only from catalog |
| Encrypted data lock-in | Key in application.ini; D-M8 one-way flag rule until decrypt path is designed; SafetyCheck item |
| Replay drift (exact) | Ops reference names; ordered application; catalog-equality assertions |
| Reinterpret replay surprises | Explicitly documented as a fresh derivation; interactive mode confirms each step |
| Strip breaks something kernel depends on | M2 acceptance = boot/login/chat/admin all green before any new code |
| Scope creep toward the old ERP in code | Rule: nothing domain-specific in code, ever — domains arrive only as build scripts |

---

*Created 2026-07-22 (owner decisions: strip timing delegated → strip early;
trunk; replay both modes; nothing retained from old data model; one
encryption key in application.ini).*
