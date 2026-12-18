-- liquibase formatted sql

-- changeset authz:069-01
alter table teams add column if not exists default_team boolean not null default false;

update teams
set default_team = true
where id = '00000000-0000-0000-0000-000000000001';

-- changeset authz:069-02 dbms:postgresql
alter table teams add column if not exists default_team_guard integer
    generated always as (case when default_team then 1 else null end) stored;

create unique index if not exists uq_teams_single_default
    on teams(default_team_guard);

-- changeset authz:069-03 dbms:h2
alter table teams add column if not exists default_team_guard integer
    as (case when default_team then 1 else null end);

create unique index if not exists uq_teams_single_default
    on teams(default_team_guard);

-- changeset authz:069-04
alter table teams drop column if exists team_key;
