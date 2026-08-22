-- The application catalog (LLMBase-Spec.md M3): per-tenant metadata describing
-- the BUILT application — entities, fields, relationships, forms, navigation —
-- plus the append-only build log holding every applied instruction in both
-- forms (the user's English and the compiled ops).
--
-- Dynamic user tables are created as d_<entity name> by the schema engine and
-- are deliberately NOT part of this migration stream: they are products of the
-- build log.  Ops reference names, never ids, so an exported build script is
-- portable to a fresh tenant.
--
-- Tenant-neutral: runs with search_path set to the target schema; must not
-- name any schema.

create table app_entity (
    entity_id    bigserial primary key,
    name         varchar(48) not null unique,
    label        varchar(120) not null,
    table_name   varchar(51) not null unique,    -- 'd_' + name
    label_field  varchar(48),                    -- field shown when a record is referenced
    active       boolean not null default true
);

create table app_lookup (
    lookup_id  bigserial primary key,
    name       varchar(48) not null unique
);

create table app_lookup_value (
    value_id      bigserial primary key,
    lookup_id     bigint not null references app_lookup(lookup_id) on delete cascade,
    value         varchar(120) not null,
    label         varchar(120) not null,
    display_order integer not null,
    unique (lookup_id, value)
);

create table app_field (
    field_id      bigserial primary key,
    entity_id     bigint not null references app_entity(entity_id) on delete cascade,
    name          varchar(48) not null,
    label         varchar(120) not null,
    type          varchar(20) not null check (type in
                      ('text','longtext','integer','money','decimal','date',
                       'time','datetime','boolean','lookup','reference')),
    required      boolean not null default false,
    encrypted     boolean not null default false,
    lookup_id     bigint references app_lookup(lookup_id),
    ref_entity_id bigint references app_entity(entity_id),
    display_order integer not null,
    active        boolean not null default true,
    unique (entity_id, name)
);

create table app_relationship (
    rel_id          bigserial primary key,
    name            varchar(48) not null unique,
    kind            varchar(20) not null check (kind in ('many_to_many')),
    from_entity_id  bigint not null references app_entity(entity_id),
    to_entity_id    bigint not null references app_entity(entity_id),
    junction_table  varchar(51) not null unique,  -- 'd_' + name
    from_column     varchar(51) not null,         -- column names are fixed at creation,
    to_column       varchar(51) not null,         -- so entity renames never touch them
    active          boolean not null default true
);

create table app_form (
    form_id    bigserial primary key,
    name       varchar(48) not null unique,
    entity_id  bigint not null references app_entity(entity_id) on delete cascade,
    label      varchar(120) not null,
    active     boolean not null default true
);

create table app_form_field (
    form_id       bigint not null references app_form(form_id) on delete cascade,
    field_id      bigint not null references app_field(field_id) on delete cascade,
    display_order integer not null,
    primary key (form_id, field_id)
);

create table app_nav (
    nav_id        bigserial primary key,
    label         varchar(120) not null,
    form_id       bigint not null references app_form(form_id) on delete cascade,
    display_order integer not null,
    unique (form_id)
);

-- The build log: one row per APPLIED instruction, holding the user's English
-- and the compiled ops.  seq is dense and ordered (assigned under the
-- per-tenant build lock); exact replay re-executes ops_json in seq order.
create table app_build_log (
    seq              integer primary key,
    instruction_text text not null,
    ops_json         text not null,
    applied_by       varchar(120),
    applied_at       timestamp not null default current_timestamp,
    status           varchar(20) not null default 'applied'
);
