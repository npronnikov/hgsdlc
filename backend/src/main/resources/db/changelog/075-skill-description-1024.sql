-- liquibase formatted sql

-- changeset skill:075-01 dbms:postgresql
ALTER TABLE skills ALTER COLUMN description TYPE VARCHAR(1024);

-- changeset skill:075-02 dbms:h2
ALTER TABLE skills ALTER COLUMN description VARCHAR(1024);
