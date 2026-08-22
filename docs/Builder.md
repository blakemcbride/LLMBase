# Building Your Application

You build the application by talking to it.  Switch chat to **Build mode**
(administrators only), describe what you want, review the plan, press Apply.
Nothing is ever applied without your confirmation, and operations that destroy
data additionally require typing the name of what would be destroyed.

## The canonical conversation

```
I have employees. With these employees, I keep their name, home address,
personal phone number, personal email address, and start date.

I also store the employee's social security account number.
That number must be encrypted.

I need an input form for these employees. Add a button to get to the form.

I like the fields in a different order: name, start date, ...

I want to track projects. For each project I keep a name and a description.

I assign employees to projects.
```

Each instruction shows a PLAN — one deterministic line per operation, derived
from the operations themselves — and applies only on Apply.  Every applied
instruction is saved in the **Build Log** (your words + the exact operations).

## Field types

| type | stored as | edited with |
|---|---|---|
| text | text | text input (encryptable) |
| longtext | text | multi-line text |
| integer | integer | numeric |
| money | numeric(14,2) | numeric, 2 places |
| decimal | numeric(18,6) | numeric, 6 places |
| date | integer YYYYMMDD | date picker |
| time | integer HHMM | time input |
| datetime | timestamp | display-only (v1) |
| boolean | boolean | checkbox |
| lookup | text | dropdown from a defined choice list |
| reference | link to another record type | dropdown of that type's records |

A text field marked **encrypted** is stored unreadable (one installation key —
see AdminGuide) and decrypted only for authorized screens; it is excluded from
search and masked in grids.

## The operations (what instructions compile into)

`define_entity`, `add_field`, `alter_field` (label/required/encrypt),
`rename_field`, `remove_field` (hide, reversible), `drop_field_data`
(DESTROYS), `define_lookup`, `define_relationship` (many-to-many;
many-to-one is a reference field), `remove_relationship`,
`drop_relationship_data`, `define_form`, `reorder_form_fields`,
`set_form_scope`, `add_nav_item`, `remove_nav_item`, `rename_entity`,
`alter_entity`, `remove_entity` (hide), `drop_entity_data` (DESTROYS).

Names are engine-sanitized lowercase snake_case; reserved words and the
prefixes `app_`/`llm_`/`d_` are rejected; `id`, `created_at`, `updated_at`
are taken.  Soft removes hide things reversibly and keep the data; only the
`drop_*_data` operations destroy anything, and they demand the typed
confirmation.

## Screens scoped by a parent ("select the client first")

A form may be **scoped** by one of its record type's reference fields
(`define_form`'s `scope_field`, or `set_form_scope` on a form that already
exists).  The scoped screen puts that reference on the screen itself, above
the list, as the first thing the user selects: until one is chosen the list is
empty and nothing on the screen does anything; choosing a parent lists only
that parent's records, and new records are filed under it.  The field is
implied for every record on the screen, so it appears neither as a column nor
in the add/edit popup.  Say it in any of these ways:

> *"I first select the client with a dropdown; then a grid shows all of the
> projects for the selected client."*
> *"On the projects screen, the client selection must be the first thing
> selected — it is not on a popup."*

Without a scope, a many-to-one reference renders as a dropdown inside the
add/edit popup, which is the plain-list screen.  `set_form_scope` with an
empty field returns a scoped screen to that.

## Using what you built

- Every form is a navigation button (or `/llmbase/app/<form>` directly): a list
  with search, an editor, and — where a relationship exists — an Assign
  button.  A **scoped** form additionally leads with its parent selector.
- Chat works on your records too: *"Add an employee named Jane Roe."*,
  *"List the projects."*, *"Show employees containing smith."*, and
  *"Edit employees"* — which points at the right form (and says so when the
  form has no navigation button yet); double-click its evidence row to open
  it.

## Replaying and sharing the application

**Export Build Script** (Build Log) — or, for the administrator, **Export
Tenant** on the Tenants screen — downloads the application's build script as a
JSON file.  The file is the application DEFINITION plus the build conversation
— **never any records, memories, or dialogue**, so giving someone the file
gives them the functionality and nothing else.

Where an export file can go (browse and select it):

- **A new tenant** — Tenants screen (administration company) → New Tenant →
  select the file as its initial functionality; a provisioning that fails
  part-way removes the new tenant entirely.
- **An existing tenant** — the administrator pushes it (Tenants → select the
  tenant → Import Script → choose the file), or the tenant's own administrator
  imports it (Build Log → Import Build Script).  The receiving tenant keeps
  its users and memories and gains the whole application, empty; importing
  requires that it has not built anything yet (there is no catalog merging).

Replay modes, everywhere a script is applied:

- **Exact** — the recorded operations re-execute; the copy's structure is
  identical, guaranteed, no LLM involved.
- **Reinterpret** — your English is re-compiled by the LLM; a fresh
  derivation that may make different (equally valid) naming choices.
