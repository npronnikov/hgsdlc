-- liquibase formatted sql

-- changeset authz:067-01
create table if not exists teams (
    id uuid primary key,
    team_key varchar(128) not null unique,
    name varchar(255) not null,
    status varchar(32) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null,
    resource_version bigint not null default 0
);

create index if not exists idx_teams_status on teams(status);
create index if not exists idx_teams_name on teams(name);

-- changeset authz:067-02
alter table users add column if not exists global_role varchar(64);
alter table users add column if not exists team_role varchar(64);
alter table users add column if not exists team_id uuid;

-- changeset authz:067-03
alter table projects add column if not exists team_id uuid;

-- changeset authz:067-04
insert into teams (id, team_key, name, status, created_at, updated_at, resource_version)
select
    '00000000-0000-0000-0000-000000000001',
    'default',
    'Default Team',
    'ACTIVE',
    current_timestamp,
    current_timestamp,
    0
where not exists (
    select 1
    from teams
    where id = '00000000-0000-0000-0000-000000000001'
);

-- changeset authz:067-05
update user_roles
set role = 'TEAM_MEMBER'
where role = 'TECH_APPROVER';

update users
set role = 'TEAM_MEMBER'
where role = 'TECH_APPROVER';

-- changeset authz:067-06
update users
set global_role = 'ADMIN'
where global_role is null
  and (
      role = 'ADMIN'
      or exists (
          select 1
          from user_roles ur
          where ur.user_id = users.id
            and ur.role = 'ADMIN'
      )
  );

update users
set global_role = 'FLOW_CONFIGURATOR'
where global_role is null
  and team_role is null
  and (
      role = 'FLOW_CONFIGURATOR'
      or exists (
          select 1
          from user_roles ur
          where ur.user_id = users.id
            and ur.role = 'FLOW_CONFIGURATOR'
      )
  );

update users
set team_role = 'PRODUCT_OWNER',
    team_id = '00000000-0000-0000-0000-000000000001'
where global_role is null
  and team_role is null
  and (
      role = 'PRODUCT_OWNER'
      or exists (
          select 1
          from user_roles ur
          where ur.user_id = users.id
            and ur.role = 'PRODUCT_OWNER'
      )
  );

update users
set team_role = 'TEAM_MEMBER',
    team_id = '00000000-0000-0000-0000-000000000001'
where global_role is null
  and team_role is null;

-- changeset authz:067-07
update projects
set team_id = '00000000-0000-0000-0000-000000000001'
where team_id is null;

-- changeset authz:067-08
alter table users
    add constraint fk_users_team
    foreign key (team_id) references teams(id);

alter table projects
    add constraint fk_projects_team
    foreign key (team_id) references teams(id);

-- changeset authz:067-09
create index if not exists idx_users_global_role on users(global_role);
create index if not exists idx_users_team_role on users(team_role);
create index if not exists idx_users_team_id on users(team_id);
create index if not exists idx_projects_team_id on projects(team_id);

-- changeset authz:067-10
alter table projects alter column team_id set not null;
