-- liquibase formatted sql

-- changeset project:122-product-owner-launch-profiles
ALTER TABLE project_launch_profile
    ADD COLUMN shared_with_product_owner BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE project_launch_profile
    ADD COLUMN product_owner_repository_alias VARCHAR(255);
