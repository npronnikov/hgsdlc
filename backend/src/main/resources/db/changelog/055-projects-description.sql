-- liquibase formatted sql

-- changeset project:055
ALTER TABLE projects
    ADD COLUMN description VARCHAR(2000);
