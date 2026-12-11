-- liquibase formatted sql

-- changeset external-gate:103-external-gate-secrets
create table external_gate_secrets (
    id uuid primary key,
    ciphertext text not null,
    created_at timestamp with time zone not null
);

-- changeset external-gate:103-external-adapter-config
create table external_adapter_config (
    id varchar(194) primary key,
    team_id uuid not null references teams(id),
    provider_type varchar(64) not null,
    display_name varchar(160) not null,
    config_yaml text not null,
    config_sha256 varchar(64) not null,
    secret_ref varchar(255) not null,
    status varchar(24) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null,
    resource_version bigint not null default 0,
    constraint ck_external_adapter_id check (id ~ '^[a-z][a-z0-9_-]{1,63}@[a-z0-9][a-z0-9_-]{1,127}$'),
    constraint ck_external_adapter_id_prefix check (id like provider_type || '@%'),
    constraint ck_external_adapter_status check (status in ('PROVISIONING', 'UNVERIFIED', 'ACTIVE', 'DISABLED')),
    constraint uq_external_adapter_name unique (team_id, provider_type, display_name)
);
create index idx_external_adapter_team_type on external_adapter_config (team_id, provider_type, status);

-- changeset external-gate:103-run-external-gate-binding
create table run_external_gate_binding (
    id uuid primary key,
    run_id uuid not null,
    node_id varchar(160) not null,
    adapter_id varchar(194) not null references external_adapter_config(id),
    config_yaml text not null,
    config_sha256 varchar(64) not null,
    binding_source varchar(24) not null,
    bound_at timestamp with time zone not null,
    constraint uq_run_external_gate_binding unique (run_id, node_id),
    constraint ck_run_external_gate_binding_source check (binding_source in ('AUTO_SINGLE', 'USER_SELECTED'))
);
create index idx_run_external_gate_binding_run on run_external_gate_binding (run_id);

-- changeset external-gate:103-external-gate-execution
create table external_gate_execution (
    id uuid primary key,
    run_id uuid not null,
    node_execution_id uuid not null,
    node_id varchar(160) not null,
    binding_id uuid not null references run_external_gate_binding(id),
    adapter_id varchar(194) not null,
    provider_type varchar(64) not null,
    completion_mode varchar(16) not null,
    status varchar(32) not null,
    deadline_at timestamp with time zone not null,
    external_phase varchar(24),
    external_locator text,
    next_poll_at timestamp with time zone,
    poll_count integer not null default 0,
    dispatch_attempts integer not null default 0,
    next_dispatch_at timestamp with time zone,
    callback_token_hash varchar(128),
    callback_token_expires_at timestamp with time zone,
    terminal_exchange_id uuid,
    route varchar(32),
    step_summary_json text,
    error_code varchar(128),
    started_at timestamp with time zone not null,
    finished_at timestamp with time zone,
    resource_version bigint not null default 0,
    constraint uq_external_gate_execution unique (node_execution_id),
    constraint ck_external_gate_mode check (completion_mode in ('POLLING', 'CALLBACK'))
);
create index idx_external_gate_execution_poll on external_gate_execution (status, next_poll_at);
create index idx_external_gate_execution_deadline on external_gate_execution (status, deadline_at);
create index idx_external_gate_execution_run on external_gate_execution (run_id);

-- changeset external-gate:103-external-gate-exchange
create table external_gate_exchange (
    id uuid primary key,
    execution_id uuid not null references external_gate_execution(id) on delete cascade,
    sequence_no integer not null,
    direction varchar(12) not null,
    exchange_type varchar(40) not null,
    dedupe_key varchar(200),
    duplicate_count integer not null default 0,
    request_method varchar(12) not null,
    request_url text not null,
    request_headers_json text,
    request_body text,
    response_code integer,
    response_headers_json text,
    response_body text,
    observation varchar(24),
    error_code varchar(64),
    duration_ms bigint,
    created_at timestamp with time zone not null,
    constraint uq_external_gate_exchange_seq unique (execution_id, sequence_no),
    constraint ck_external_gate_exchange_direction check (direction in ('OUTBOUND', 'INBOUND'))
);
create index idx_external_gate_exchange_execution on external_gate_exchange (execution_id, sequence_no);
-- Дедупликация входящих callback-событий защищена БД: параллельные доставки
-- одного event-id не создают две строки (catch в TxService ловит констрейнт и
-- наращивает duplicate_count). NULL у outbound-записей проходит многократно.
create unique index uq_external_gate_exchange_dedupe
    on external_gate_exchange (execution_id, dedupe_key);

-- changeset external-gate:103-external-gate-terminal-fk
alter table external_gate_execution
    add constraint fk_external_gate_terminal_exchange
    foreign key (terminal_exchange_id)
    references external_gate_exchange(id) on delete set null;

-- changeset external-gate:103-external-gate-execution-updated-at
-- Отметка последней мутации: без неё свипер не отличает живую RESOLVING-резолюцию
-- от осиротевшей после рестарта процесса (claim взят, завершить некому)
alter table external_gate_execution add column updated_at timestamp with time zone;
update external_gate_execution set updated_at = started_at where updated_at is null;
alter table external_gate_execution alter column updated_at set not null;
create index idx_external_gate_execution_updated on external_gate_execution (status, updated_at);
