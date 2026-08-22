# Deployment and Configuration

How to take this application from a checkout to a safe production deployment.
The application is a Kiss-framework WAR: one PostgreSQL database, one servlet
container (the embedded Tomcat or your own), and optionally a local Ollama
server for real LLM reasoning and embeddings.

This is the **kernel** of the second incarnation (see `LLMBase-Spec.md`): chat
with persistent conversations, remembered information (memories), multi-tenant
users/roles/audit, and per-tenant LLM settings.  The application-building
capability arrives phase by phase.

## 1. Prerequisites

- Java 17+ (the build uses the JDK found on the PATH)
- PostgreSQL 13+ (the only supported database)
- [pgvector](https://github.com/pgvector/pgvector) extension package on the
  PostgreSQL server (Fedora/RHEL: `postgresql-pgvector`; Debian/Ubuntu:
  `postgresql-<ver>-pgvector`) — the schema migration runs
  `create extension vector`, so the package must be present; embeddings for
  semantic memory recall are stored in the database itself
- Optional: [Ollama](https://ollama.com) for a local LLM and/or embeddings
- Optional: groff (PDF report generation)

## 2. Database setup

Create the role and database once; the application creates and migrates every
schema itself at startup:

```sql
create role llmbase login password 'CHANGE-ME' createdb;
create database llmbase owner llmbase;
```

Schema layout (multi-tenant, schema-per-tenant):

- `admin` — the control plane: organizations, tenants, login_errors
- `master` — the template every tenant is cloned from
- one schema per tenant, named by a modified UUID

On every startup `SchemaMigrator` applies any pending numbered scripts
(`src/main/backend/scripts/llmbase/schema/`) to `admin`, `master`, and every
tenant — tenants may be at different versions and each catches up independently.
No manual schema work is ever needed.

### Connection settings (`src/main/backend/application.ini`)

`application.ini` is not in version control — it holds the database password,
the field-encryption key, and the first administrator's password.  Create it
from the sample and edit every `CHANGE-ME` / `GENERATE-ME` value:

```sh
cp src/main/backend/application.ini.sample src/main/backend/application.ini
```

```ini
DatabaseType = PostgreSQL
DatabaseHost = localhost
DatabasePort = 5432
DatabaseName = llmbase
DatabaseUser = llmbase
DatabasePassword = CHANGE-ME

# Size the pool for your load; PostgreSQL's default max_connections is ~100.
DatabaseMinPoolSize = 5
DatabaseInitialPoolSize = 5
DatabaseMaxPoolSize = 30
MaxWorkerThreads = 30
```

Every secret, URL, key, and per-deployment value lives in `application.ini` —
never in source.  Keep the production copy out of version control.

## 3. LLM provider configuration

There is **no installation-wide LLM provider**: every tenant configures its own
chat AND embeddings providers on its LLM Settings screen, and both are
required.  `application.ini` carries only the defaults for the per-tenant
numeric knobs and the global policies:

```ini
LlmBaseTimeoutSeconds = 120
LlmBaseMaxTokens = 2048
LlmBaseTemperature = 0.2

# Semantic (vector) memory recall; requires pgvector on the server.
LlmBaseVectorEnabled = true

# Business data may ONLY be sent to non-local providers when this is true
# (each tenant can also record its own consent on the LLM Settings screen).
LlmBaseExternalLlmAllowed = false

# off | metadata | full  ('full' logs prompt content — never in production)
LlmBasePromptLogging = metadata
```

Providers per tenant: **mock** (deterministic, offline — evaluation and tests),
**ollama** (local models), **openai**, **anthropic**, **openrouter** (cloud;
API key required, and business text is refused without external-provider
consent).  Embeddings: mock | ollama | openai.

### Ollama setup

```bash
curl -fsSL https://ollama.com/install.sh | sh
ollama pull llama3.1:8b        # or any instruct-tuned model that fits your host
ollama serve                    # usually installed as a service already
```

Pick `ollama` with the pulled model on the tenant's LLM Settings screen.  The
dashboard's System status shows live reachability of both configured
providers.  Because Ollama is local, external-provider consent is not needed.

## 4. Tenants, users, and permissions

- Provision tenants from the **admin tenant** (login company `admin`) on the
  Tenants screen — membership in the admin tenant is the gate.
- Every tenant is seeded with three roles:
  - `tenant_admin` — everything, including user administration and settings
  - `staff` — read/write; no administration
  - `readonly` — read only
- Manage users and role assignments per tenant on the Users screen.
- Dev seeding: `LlmBaseSeedDevTenants = true` creates the `admin` and `demo`
  tenants with a `kiss` user at startup.  **Set it to `false` in production.**
- The admin tenant's first login comes from `LlmBaseAdminUser` /
  `LlmBaseAdminPassword` (no login is created until the password is set).

## 5. Building and deploying

```bash
./bld -v build          # compile everything
./bld -v unit-tests     # build the test jar (run it with the JUnit console launcher)
./bld war               # produce work/Kiss.war (stamps cache-busting version)
```

Deploy the WAR to any Jakarta-EE servlet container, or run the embedded server:

```bash
./bld start-backend     # this checkout is configured for backend :8101
```

This development checkout permanently uses the shifted ports (frontend 8100,
backend 8101, shutdown 8102, debug 8103) so it never clashes with other Kiss
projects on the machine; a WAR deployment uses whatever port its container is
configured for.  For TLS termination and reverse-proxy notes
(X-Forwarded-Proto, CORS), see the Kiss framework guidance in
`AI/KnowledgeBase.md`.

## 6. Backup and restore

Everything lives in the one PostgreSQL database (all tenant schemas included):

```bash
# Nightly dump (all schemas: admin, master, every tenant)
pg_dump -h localhost -U llmbase -Fc llmbase > llmbase-$(date +%F).dump

# OAuth server/client state, if OAuth is enabled (oauth.db SQLite file)
```

Restore:

```bash
createdb -h localhost -U llmbase llmbase
pg_restore -h localhost -U llmbase -d llmbase llmbase-YYYY-MM-DD.dump
```

After configuring backups, set `BackupConfigured = true` in `application.ini` —
the safety checklist warns until you acknowledge it.

## 7. Logging

- Log4j 2 configuration: `src/main/backend/log4j2.xml` (hot-reloadable).
  Backend log: `tomcat/logs/catalina.out` in the embedded server.
- LLM prompt logging is governed by `LlmBasePromptLogging` (see section 3);
  `full` writes business content into logs — keep it `metadata` or `off`.
- The durable records are in the database regardless of log level: `llm_audit`
  (every mutation and denial), `llm_tool_call` (every tool invocation), and
  the append-only conversation turns.
- Live counters (LLM latency/errors, retrieval hits, tool outcomes) are on the
  admin Observability screen.

## 8. Production safety checklist

The application computes this checklist from its LIVE configuration:
**Observability screen → Production Safety Checklist**, or
`services/llmbase/Health.safetyCheck` (admin).  Deploy when every item is `ok`
or consciously accepted:

```text
[ ] Authentication enabled          (a database is configured; without one the
                                     framework accepts any credentials)
[ ] Permissions configured          (always on; verify role assignments per tenant)
[ ] LLM provider configured         (a real provider, not mock, per tenant)
[ ] Embeddings provider configured  (a real provider, not mock, per tenant)
[ ] External LLM data sharing       (off unless deliberately consented)
[ ] Audit logging enabled           (always on)
[ ] Field encryption key            (LlmBaseEncryptionKey set before any encrypted
                                     fields are defined; never change it afterward)
[ ] Database backups configured     (section 6; acknowledge with BackupConfigured)
[ ] Prompt logging access-controlled(LlmBasePromptLogging != full)
[ ] Dev tenants not seeded          (LlmBaseSeedDevTenants = false)
```

The LLM cannot execute anything except registered, permission-checked tools,
and business data never leaves the server unless an external provider is
explicitly allowed.
