-- Kernel baseline (second incarnation — see LLMBase-Spec.md).
--
-- The kernel ships with only: authentication (users), roles/permissions/audit,
-- per-tenant LLM settings (chat + embeddings providers), persistent chat
-- conversations, remembered generic information (memories, with pgvector
-- embeddings for semantic recall), and the tool-call record.  Everything
-- domain-specific (entities, forms, navigation) is BUILT by instruction from
-- M3 on — the application catalog (app_*) and dynamic tables (d_*) arrive
-- with the catalog phase, not here.
--
-- Tenant-neutral: runs with search_path set to the target schema (master or a
-- tenant); must not name any schema.

-- ---------------------------------------------------------------- users

create table users (
    user_id       serial primary key,
    user_name     varchar(50) not null unique,
    user_password varchar(255) not null,          -- PasswordHash (PBKDF2) values
    user_active   character(1) not null check (user_active in ('Y','N'))
);

-- ------------------------------------------------- roles / permissions / audit

create table llm_role (
    id          bigserial primary key,
    name        varchar(60) not null unique,
    description varchar(300)
);

create table llm_user_role (
    user_id integer not null references users(user_id) on delete cascade,
    role_id bigint  not null references llm_role(id) on delete cascade,
    primary key (user_id, role_id)
);

create table llm_role_permission (
    role_id    bigint not null references llm_role(id) on delete cascade,
    permission varchar(80) not null,
    primary key (role_id, permission)
);

create table llm_audit (
    id            bigserial primary key,
    actor         varchar(120),
    occurred_at   timestamp with time zone not null default current_timestamp,
    action        varchar(120) not null,
    target_type   varchar(80),
    target_id     varchar(80),
    args_summary  varchar(500),
    result_status varchar(40) not null,
    detail_json   text
);

create index llm_audit_time_idx on llm_audit (occurred_at desc);
create index llm_audit_actor_idx on llm_audit (actor, occurred_at desc);

-- Seed the standard roles.
insert into llm_role (name, description) values
    ('tenant_admin', 'All tenant permissions, including user and role management'),
    ('staff',        'Read/write; no administration'),
    ('readonly',     'Read-only access');

-- Seed role permissions.  (Tenant administration is NOT a permission: it is gated by
-- membership in the special 'admin' tenant, so no role is granted it here.)
insert into llm_role_permission (role_id, permission)
    select r.id, p.perm
    from llm_role r
    cross join unnest(array[
        'llmbase.read', 'llmbase.write', 'llmbase.admin',
        'llmbase.tool.execute', 'llmbase.user.admin'
    ]) as p(perm)
    where r.name = 'tenant_admin';

insert into llm_role_permission (role_id, permission)
    select r.id, p.perm
    from llm_role r
    cross join unnest(array[
        'llmbase.read', 'llmbase.write', 'llmbase.tool.execute'
    ]) as p(perm)
    where r.name = 'staff';

insert into llm_role_permission (role_id, permission)
    select r.id, 'llmbase.read'
    from llm_role r
    where r.name = 'readonly';

-- ------------------------------------------------------------ llm_settings

-- Per-tenant LLM provider configuration.  Each tenant configures BOTH its chat
-- and its embeddings provider (the kernel's two LLMs); there is no
-- installation-wide provider or fallback.  One row per tenant (id = 1
-- enforced); the row lives inside the tenant schema so it travels with the
-- tenant on backup/restore.  Null timeout_seconds / max_tokens / temperature
-- mean "use the application.ini default".

create table llm_settings (
    id                  integer primary key check (id = 1),

    -- chat / completion provider
    provider            varchar(20) not null
                            check (provider in ('mock','ollama','openai','anthropic','openrouter')),
    model               varchar(120),
    server_url          varchar(200),   -- Ollama server URL, e.g. http://localhost:11434
    api_key             varchar(300),   -- cloud providers only
    timeout_seconds     integer,
    max_tokens          integer,
    temperature         numeric(4,2),

    -- consent: business text may be sent to a non-local (cloud) provider
    external_allowed    character(1) not null default 'N'
                            check (external_allowed in ('Y','N')),

    -- independent embeddings provider (semantic recall; required like chat)
    embedding_provider  varchar(20)
                            check (embedding_provider in ('mock','ollama','openai')),
    embedding_model     varchar(120),
    embedding_url       varchar(200),
    embedding_api_key   varchar(300),

    updated_by          varchar(50),
    updated_at          timestamp not null default current_timestamp
);

-- ------------------------------------------------------------ conversations

-- Persistent chat memory: each dialogue is one llm_conversation owned by one
-- user, with append-only turns.  Recent turns feed back into the LLM context
-- so references resolve across turns.

create table llm_conversation (
    id                bigserial primary key,
    created_by        varchar(120) not null,
    metadata_json     text,
    started_at        timestamp not null default current_timestamp,
    last_activity_at  timestamp not null default current_timestamp
);

create index llm_conversation_user_idx on llm_conversation (created_by, last_activity_at);

create table llm_conversation_turn (
    id               bigserial primary key,
    conversation_id  bigint not null references llm_conversation(id),
    seq              integer not null,
    role             varchar(10) not null check (role in ('user', 'agent')),
    message          text not null,
    intent           varchar(60),
    response_json    text,
    created_at       timestamp not null default current_timestamp,
    unique (conversation_id, seq)
);

create index llm_conversation_turn_conv_idx on llm_conversation_turn (conversation_id, seq);

-- Turns are append-only: enforced at the database level too.
create function llm_conversation_turn_immutable() returns trigger as $$
begin
    raise exception 'llm_conversation_turn is append-only';
end
$$ language plpgsql;

create trigger llm_conversation_turn_no_update_delete
    before update or delete on llm_conversation_turn
    for each row execute function llm_conversation_turn_immutable();

-- ---------------------------------------------------------------- memories

-- Remembered generic information (two scopes): key-value memory the agent
-- retains from chat — 'user' rows belong to one logged-in user, 'tenant' rows
-- are global to the whole tenant.  Mutable by design: restating a key updates
-- its value.  The embedding column (pgvector, dimensionless — the dimension
-- follows the tenant's embedding model) enables semantic recall; null means
-- not indexed (the row stays fully recallable by keyword).

create table llm_memory (
    id           bigserial primary key,
    scope        varchar(10) not null check (scope in ('user', 'tenant')),
    username     varchar(120),
    mem_key      varchar(160) not null,
    mem_value    text not null,
    embedding    public.vector,
    created_by   varchar(120),
    created_at   timestamp not null default current_timestamp,
    updated_at   timestamp not null default current_timestamp,
    check ((scope = 'user' and username is not null) or (scope = 'tenant' and username is null))
);

create unique index llm_memory_scope_key_idx
    on llm_memory (scope, coalesce(username, ''), lower(mem_key));

-- --------------------------------------------------------------- tool calls

-- Durable record of every tool invocation (the registry's audit trail; the
-- registry is the only door through which the agent acts).

create table llm_tool_call (
    id                  bigserial primary key,
    tool_name           varchar(160) not null,
    arguments_json      text not null,
    result_json         text,
    status              varchar(60) not null,
    actor               varchar(120),
    error_text          text,
    created_at          timestamp not null default current_timestamp,
    completed_at        timestamp
);

create index llm_tool_call_name_idx on llm_tool_call (tool_name, created_at);
