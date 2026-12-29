# LLMBase

**Build a database application by describing it.**

- **Home:** <https://github.com/blakemcbride/LLMBase>
- **Built on:** the [Kiss Web Development Framework](https://github.com/blakemcbride/Kiss)

LLMBase ships nearly empty on purpose. There are no customers, no invoices, no
tickets — no business domain at all. What you get is a kernel: an LLM, an
embeddings LLM, PostgreSQL, and the machinery around them (login, multi-tenancy,
users, roles, auditing, chat with persistent memory), all built on the
[Kiss Web Development Framework](https://github.com/blakemcbride/Kiss).

You then tell it what your application is, in English, and it builds it —
tables, columns, encrypted fields, CRUD forms, navigation buttons,
relationships. No code, no schema design, no deployment step.

The interesting part is what *doesn't* happen. The LLM never writes SQL, DDL,
HTML, or an identifier that gets executed. It only translates your sentence into
a small vocabulary of build operations; a deterministic, audited Java engine
validates those operations and applies them. Every applied instruction is stored
in both forms — your English and the normalized operations — so an application
can be replayed exactly into a fresh tenant, handed to another tenant with none
of its data, or read back as a plain history of how it came to exist.

---

## The idea, in one conversation

This is the canonical build conversation, and it is also the acceptance test
suite (`NarrativeTest`):

> **You:** I have employees. I keep their name, home address, personal phone
> number, personal email address, and start date.
>
> **LLMBase:** *creates the table and columns.*
>
> **You:** I also store the employee's social security number. That number must
> be encrypted.
>
> **LLMBase:** *adds the column and encrypts it at rest.*
>
> **You:** I need an input form for these employees — a CRUD form. Add a button
> to get to the form.
>
> **LLMBase:** *builds the form and the navigation button.*
>
> **You:** I like the fields in a different order.
>
> **LLMBase:** *reorders them on the screen.*
>
> **You:** I want to track projects, with a name, a start date, and a budget.
> I assign employees to projects.
>
> **LLMBase:** *creates the entity, its form, and the junction table behind the
> assignment.*

Then you switch out of Build mode and simply use what you built — through the
generated screens, or by talking to it: *"Add a courier named Bob."*

## How a sentence becomes a schema change

```mermaid
flowchart LR
    A["Your sentence<br/><i>'the SSN must be encrypted'</i>"] --> B["LLM<br/>compiles to ops"]
    B --> C["Validator<br/>names, types, catalog"]
    C -->|invalid| B
    C --> D["Plan shown to you<br/>in plain English"]
    D -->|you approve| E["Engine applies<br/>DDL + catalog, one transaction"]
    E --> F["Build log<br/>English + normalized ops"]
    F --> G["Replay into<br/>another tenant"]
```

Four properties fall out of this design:

- **The model cannot damage anything.** It emits operations, not statements.
  Identifiers are sanitized and checked against reserved words; unknown
  operations are rejected; destructive ones require you to type the name of what
  will be destroyed.
- **You confirm English, not JSON.** The numbered plan you approve is generated
  from the validated operations themselves, not from the model's description of
  them.
- **A failed build changes nothing.** Each instruction is one transaction, under
  a per-tenant advisory lock.
- **The application is portable.** The build script contains functionality and
  never data, so you can hand someone your entire application without handing
  them a single record.

## What's in the kernel

| | |
|---|---|
| **Build mode** | English → validated build operations → your confirmation → applied |
| **Use mode** | Conversational record entry and lookup over whatever you built |
| **Generated UI** | One generic screen renders every built form: list, search, editor, relationship assignment, scoped "pick the client first" forms |
| **Multi-tenancy** | Schema-per-tenant PostgreSQL; tenants are isolated structurally, not by convention, and that isolation is proven by tests |
| **Security** | Roles and permissions per tenant, full audit trail, PBKDF2 password storage, per-field encryption at rest |
| **Memory** | Per-user and per-tenant remembered facts, with semantic recall via pgvector |
| **Replay & transfer** | Export a build script; provision a new tenant from it, or import it into an existing one — exactly, or reinterpreted from the English |
| **Observability** | LLM/tool counters, per-tenant tool-call log, and a live production safety checklist |

**Field types:** text, longtext, integer, decimal, money, boolean, date, time,
datetime, lookup (a fixed list of choices), and reference (a link to another
record type).

**Build operations:** `define_entity`, `add_field`, `alter_field`,
`rename_field`, `remove_field`, `alter_entity`, `rename_entity`,
`remove_entity`, `define_lookup`, `define_relationship`, `remove_relationship`,
`define_form`, `reorder_form_fields`, `set_form_scope`, `add_nav_item`,
`remove_nav_item`, and the explicitly destructive `drop_entity_data`,
`drop_field_data`, `drop_relationship_data`.

## Bring your own model

Each tenant configures its own chat and embeddings providers on its **LLM
Settings** screen — nothing is installation-wide, and API keys are write-only.

- **Chat:** mock, [Ollama](https://ollama.com) (local), OpenAI, Anthropic, OpenRouter
- **Embeddings:** mock, Ollama, OpenAI

The `mock` provider is fully deterministic, so the system runs — and its entire
test suite passes — with no model server and no API key.

## Quick start

Requires **Java 17+** and **PostgreSQL** (plus the `pgvector` package if you
want semantic memory recall). Tomcat is embedded, and the build system is
Kiss's own `bld` — no Maven or Gradle invocation is needed.

```sh
# 1. Database — the application creates and migrates every schema itself
psql -U postgres -c "create role llmbase login password 'CHANGE-ME' createdb"
psql -U postgres -c "create database llmbase owner llmbase"

# 2. Configuration — application.ini is not in version control
cp src/main/backend/application.ini.sample src/main/backend/application.ini
#    Set DatabasePassword, generate LlmBaseEncryptionKey, set LlmBaseAdminPassword.
#    On a dev machine also set LlmBaseSeedDevTenants = true for a demo tenant.

# 3. Build and run
./bld -v build
./bld start-backend      # port 8101
./bld start-frontend     # port 8100
```

Browse to <http://localhost:8100> and log in with your tenant's short name,
username, and password. Open **LLM Settings**, choose a provider, then switch
Chat to **Build mode** and describe your application.

> **Note on the encryption key.** `LlmBaseEncryptionKey` encrypts every field
> you mark encrypted. Generate one per deployment and never change it once
> encrypted data exists — the existing values become unreadable.

## Tests

```sh
./bld unit-tests
java -cp "work/KissUnitTest.jar:libs/*" \
     org.junit.platform.console.ConsoleLauncher execute --select-package com.llmbase
```

138 JUnit tests, all against a real PostgreSQL database that is dropped and
recreated per run, and all driven by the deterministic mock provider — no
network, no model. The browser suite (Playwright, 11 specs) drives the real UI:

```sh
cd playwright-tests && npm install && npm run test:chromium
```

## Architecture

```text
src/main/precompiled/com/llmbase/    the engine (Java) — catalog, builder,
                                     schema engine, data service, LLM adapter,
                                     security, tenancy, retrieval
src/main/backend/services/llmbase/   JSON-RPC endpoints (Groovy, hot-reloaded)
src/main/backend/scripts/llmbase/    versioned schema migrations
src/main/frontend/screens/llmbase/   kernel screens + the generic built-form screen
src/test/core/com/llmbase/           JUnit suite
```

Requests are authenticated, then the connection is switched to the caller's
tenant schema before any service code runs, and reset on release — so services
contain no tenant ids and no schema names, and one tenant cannot reach another's
data even by mistake.

| Documentation | |
|---|---|
| Building your application | [docs/Builder.md](docs/Builder.md) |
| Architecture | [docs/Architecture.md](docs/Architecture.md) |
| Administration | [docs/AdminGuide.md](docs/AdminGuide.md) |
| Deployment & configuration | [DEPLOYMENT.md](DEPLOYMENT.md) |
| Specification (what LLMBase is, and why) | [LLMBase-Spec.md](LLMBase-Spec.md) |
| Architecture decisions (D1–D12) | [LLMBase-Plan.md](LLMBase-Plan.md) |
| User manual (LaTeX source; `make` builds the PDF) | [manual/](manual/) |

## Built on the Kiss Web Development Framework

**LLMBase is built on the Kiss Web Development Framework**, a Java full-stack
framework for developing web-based business applications:

- Repository: <https://github.com/blakemcbride/Kiss>
- Home page: <https://kissweb.org>

Kiss supplies everything underneath the kernel — the JSON-RPC service layer and
its hot-reloaded Groovy services, the database layer this system generates
schemas through, the front-end component library the built forms are rendered
with, the authentication and session machinery, the LLM client classes, and the
`bld` build system. The framework is included in this repository as
`libs/Kiss.jar`; `bld` unpacks its front-end part into `src/main/frontend/kiss`
and its reference into `AI/KnowledgeBase.md`. Kiss's source, README, manual, and API
documentation are not duplicated here — they live in the
[Kiss repository](https://github.com/blakemcbride/Kiss) and at
[kissweb.org](https://kissweb.org). This repository's `manual/` directory is the
**LLMBase** user manual.

## History

LLMBase began as a conventional ERP with an LLM assistant bolted on. That system
was stripped back to its kernel when it became clear the interesting product was
not the ERP but the machinery that could *build* one. Its
architecture decisions survive in [LLMBase-Plan.md](LLMBase-Plan.md) — where the
code lives, how migrations are versioned, how multi-tenancy works — and still
govern the system today.

## License

BSD 2-Clause. Copyright (c) Blake McBride. See [LICENSE.txt](LICENSE.txt).
