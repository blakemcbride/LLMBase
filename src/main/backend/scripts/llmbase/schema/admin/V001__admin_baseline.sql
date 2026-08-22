-- LLMBase control plane (admin schema).
-- Runs with search_path set to admin; must not name any schema.

create table organization (
    organization_id character(36) primary key,
    name            varchar(50) not null unique,
    contact         varchar(40),
    phone           varchar(12),
    email           varchar(60),
    date_created    timestamp with time zone not null default current_timestamp
);

create table tenant (
    tenant_id           character(36) primary key,   -- = the tenant's schema name (modified UUID)
    organization_id     character(36) not null references organization(organization_id),
    name                varchar(50) not null,
    short_name          varchar(10) not null unique, -- what the user logs in with
    contact             varchar(40),
    phone               varchar(12),
    email               varchar(60),
    enabled             character(1) not null default 'N' check (enabled in ('Y','N')),
    external_file_root  varchar(80) not null unique, -- per-tenant document storage root
    date_created        timestamp with time zone not null default current_timestamp
);

create table login_errors (
    id                  bigserial primary key,
    tenant_short_name   varchar(10),
    user_name           varchar(50),
    remote_address      varchar(60),
    occurred_at         timestamp with time zone not null default current_timestamp
);
