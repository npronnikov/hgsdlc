-- liquibase formatted sql

-- changeset auth:102-auth-bootstrap
create table auth_bootstrap_state (
    id smallint primary key,
    status varchar(32) not null,
    completed_at timestamp with time zone,
    admin_user_id uuid references users(id) on delete set null,
    constraint ck_auth_bootstrap_singleton check (id = 1),
    constraint ck_auth_bootstrap_status check (status in ('PENDING', 'CREATED', 'ADOPTED_EXISTING'))
);

insert into auth_bootstrap_state (id, status, completed_at, admin_user_id)
values (1, 'PENDING', null, null);
