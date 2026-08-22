# Architecture

The system is a **self-building application kernel** on the Kiss framework
(spec: `LLMBase-Spec.md`).  It ships nearly empty — an LLM, an embeddings LLM,
PostgreSQL, chat, memories, multi-tenant users/roles/audit — and the
application itself (record types, forms, navigation) is BUILT by instruction.

## The one rule that matters

**The LLM never emits SQL, DDL, HTML, or identifiers that are executed or
rendered.**  It compiles English into a small fixed vocabulary of **build
ops**; deterministic code validates, applies, and renders everything.  The LLM
proposes; deterministic code disposes.

## Code layout

```
src/main/precompiled/com/llmbase/   engine (compiled; ./bld -v build + restart)
  catalog/     Catalog (in-memory model, per-schema cache keyed on build seq),
               CatalogJson (canonical describe() string + JSON form)
  builder/     Identifiers, TypeSystem, OpValidator, SchemaEngine, BuildEngine,
               BuilderService, ReplayService, OpDescriber, MockBuildCompiler
  data/        DynamicDataService (generic CRUD), DynamicTools (app.* tools),
               FieldCrypto (encrypted fields), MockDataPlanner
  agent/       AgentOrchestrator, ConversationService, SystemKnowledge
  llm/         LlmClient + providers (mock|ollama|openai|anthropic|openrouter),
               per-tenant settings, Prompts, validation
  security/    Actor, permissions, audit          tenant/   schema-per-tenant
  tool/        ToolRegistry (static + dynamic layers)
src/main/backend/services/llmbase/  thin hot-reloaded endpoints
src/main/frontend/screens/llmbase/  kernel screens + the ONE generic DynamicForm
src/main/backend/scripts/llmbase/schema/  kernel migrations (admin + tenant V001/V002)
```

## The build pipeline

```
English instruction (Build mode, admins)
  → LlmClient.compileBuildOps(instruction, catalog + recent builds)
  → OpValidator: whole batch on a Catalog copy — every problem reported;
    one compile retry with the findings fed back; ops NORMALIZED in place
  → the PLAN: LLM summary + OpDescriber's deterministic per-op lines
  → user confirms (destructive ops: type the target's name)
  → BuildEngine.applyInstruction: per-tenant advisory lock, SchemaEngine DDL +
    catalog rows in ONE transaction, app_build_log row (English + ops), audit
```

Dynamic tables are `d_<entity>` (id identity PK + created_at/updated_at +
fields); junctions are `d_<relationship>`.  Ops reference names, never ids.
`required` is enforced by the data service, not NOT NULL DDL.  Encrypted
fields (text only) are encrypted/decrypted exclusively in the data service
with the one `LlmBaseEncryptionKey` (see AdminGuide).

## Runtime

- **DynamicDataService** — the one CRUD service for every entity: coercion per
  type, required/lookup/reference validation, encryption, search over
  unencrypted text fields, audit (field names, never values).
- **DynamicForm** — the one screen: grid + editor rendered from
  `AppData.describeForm`; route `/llmbase/app/:form`; shell nav from the catalog.
- **Use mode chat** — `planDataAction` maps "Add an employee named Jane" onto
  the catalog; catalog-generated `app.<entity>.create/list` tools execute it
  (the list tool returns only id+label, so record values never enter the LLM
  context).
- **Replay** — the build log exports as a script; a new tenant can be
  provisioned from it exactly (ops; identical catalog, asserted by the
  canonical `CatalogJson.describe()` string) or by reinterpretation (English
  recompiled; a fresh derivation).  A failed provisioning removes the tenant
  entirely.

## Tenant isolation — enforced by code, not convention

Every tenant lives in its own PostgreSQL schema, and the guarantee that no
tenant can see or change another tenant's data is structural:

1. **The tenant comes from the session, never the request.**  Login resolves
   the company server-side and stores the tenant id in server-side UserData;
   no request field can name a tenant or schema.  `checkLogin` re-validates
   the user AND the tenant about every two minutes.
2. **The connection preparer is the only door.**  Core calls
   `LlmBaseConnectionPreparer.prepare()` after authentication and before ANY
   service code; it fail-closes (no resolvable enabled tenant → the request
   aborts; unauthenticated-allowed calls get only `public`, which holds no
   application tables).  `release()` resets to `public` on every connection
   checkin, so a pooled connection never carries a schema forward.
3. **All application SQL is unqualified** and therefore resolves against the
   request's schema.  The only schema-qualified statements in the codebase
   touch the `admin` control plane and are membership-gated (administration
   tenant) or startup-only.
4. **No identifier reaches SQL unchecked.**  Schema names pass
   `TenantSchema.validated` (tenant-id pattern or the fixed three); every
   dynamic-table identifier comes from the catalog, which only ever holds
   `Identifiers`-sanitized names — dots are stripped, so a built identifier
   can never be schema-qualified.  Values are always parameterized.
5. **The current tenant is a ThreadLocal**, cleared at prepare and release —
   concurrent requests cannot observe each other's tenant, and reused worker
   threads start clean.
6. **Prepared-statement caching is refused by code.**  A pooled
   PreparedStatement pins unqualified table names to the schema active at
   prepare time; the preparer refuses to run any request while
   `DatabaseMaxStatements`/`...PerConnection` is configured.
7. **JVM-wide metrics carry no tenant vocabulary** (dynamic tool names are
   collapsed to `app.*.<action>`); everything tenant-specific — tool calls,
   audit, build log, conversations, memories, data — lives inside the
   tenant's schema and moves with it.

`TenantIsolationTest` proves the model end to end (same entity names and the
same record ids in two tenants never cross — data, junctions, catalog, build
log, tools, memories, conversations — plus the guard rails), and
`isolation.spec.js` proves it over HTTP with two live sessions.

## Security and testing

Permissions v1: `llmbase.read`/`llmbase.write` for data, `llmbase.admin` for
building; every mutation and denial audited.  The deterministic mock LLM
(grammars in MockBuildCompiler / MockDataPlanner + per-test fixtures) keeps
the entire JUnit + Playwright suite green with no LLM server;
`NarrativeTest` locks the owner's canonical story in as the acceptance test.
