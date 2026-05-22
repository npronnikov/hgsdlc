-- liquibase formatted sql

-- changeset runtime:068-01
alter table runs add column if not exists launch_source varchar(32);

update runs
set launch_source = 'RUN_CONSOLE'
where launch_source is null;

alter table runs alter column launch_source set not null;
