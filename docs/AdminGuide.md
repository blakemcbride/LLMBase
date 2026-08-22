# Administration Guide

Deployment, database, and backup procedures live in `DEPLOYMENT.md`; this is
the day-to-day administration reference.

## Tenants

Log into the **administration company** (`admin`) to provision tenants — its
users see only Tenants and Admin Users, and membership in it is the sole gate
for tenant administration.  Each tenant is one isolated workspace (its own
schema): users, memories, LLM settings, and its own BUILT application.  A new
tenant can be created empty or **from a build script** (see docs/Builder.md);
its initial login is the "First admin user" entered at creation (who receives
the `tenant_admin` role and creates everyone else).  **Export Tenant** downloads
a tenant's built functionality as a build-script file — never its data;
select a prior export file in New Tenant (initial functionality) or push it
into an existing unbuilt tenant with **Import Script**.  **Disable** a tenant to
lock out its logins reversibly; **Delete** removes a tenant TOTALLY —
schema, records, users, build history, everything — behind an are-you-sure
confirmation.  Deletion is irreversible (take a `pg_dump --schema` first if
in doubt), the administration tenant itself can never be deleted, and live
sessions of a deleted tenant die fail-closed on their next request.

## Users, roles, permissions

Per tenant, on the Users screen.  Seeded roles: `tenant_admin` (everything,
including Build mode and user administration), `staff` (read/write data),
`readonly`.  Kernel permissions: `llmbase.read`, `llmbase.write`,
`llmbase.admin` (Build mode, settings, audit, observability, build log),
`llmbase.tool.execute`, `llmbase.user.admin`.  The server enforces permissions
on every call; screens merely hide what a user cannot do.

## LLM settings (per tenant)

Every tenant configures BOTH of its LLMs on the LLM Settings screen: the chat
provider (mock | ollama | openai | anthropic | openrouter) and the embeddings
provider (mock | ollama | openai).  API keys are write-only.  Business text
goes to a cloud provider only when the tenant records that consent (or the
installation sets `LlmBaseExternalLlmAllowed`).  `mock` is deterministic and
offline — real for evaluation, not for reasoning.  The dashboard shows live
reachability of both providers; Reindex Memories re-embeds after changing the
embeddings model.

## The encryption key

`LlmBaseEncryptionKey` in `application.ini` encrypts every field flagged
encrypted, across all tenants.  Set it BEFORE building encrypted fields
(building one without it fails loudly), and NEVER change it once encrypted
data exists — old values become unreadable.  Generate one with
`org.kissweb.Crypto.generateKeyBase64()`.

## Watching the system

- **Build Log** — every applied build instruction (words + operations);
  export the build script here.
- **Audit** — every mutation, denial, settings change, and build, per tenant.
- **Observability** — LLM call counts/latency/errors by operation and
  provider, tool outcomes, and the LIVE production safety checklist (also at
  `Health.safetyCheck`): authentication, real providers, external-data
  consent, encryption key, backups acknowledged, prompt logging, dev seeding.
