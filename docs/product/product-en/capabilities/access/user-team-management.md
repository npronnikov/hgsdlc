---
key: capabilities/access/user-team-management
title: User and team management
group: Access
order: 10
status: implemented
last_updated: 2026-09-25
id: ACC-002
domain: access
---

# User and team management

This is where an administrator builds a team: creates accounts, assigns roles, and chooses which projects each member will work with.

## Who can use it

- `ADMIN` manages users and teams.
- Other roles use their assigned permissions and see only the teams available to them.

## Before you begin

- The administrator is authenticated.
- An active team exists before a team role can be assigned.

## How it works

1. Create a team or select an existing one.
2. Add a user: enter a name, password, and role.
3. For a team role, select the team the user belongs to.
4. Update the profile when permissions change. Reset the password or disable the account if needed.
5. Check the assigned roles: they determine access to subsequent actions.

## Things to consider

- You cannot assign a team role without an available team.
- Knowing a project's ID alone does not grant access to another team's project.
- Deleting or deactivating a user does not delete the audit records they created.

## Parameters and result

- Parameters: user or team details, a global or team role, and the team ID.
- Result: accounts and roles that the platform uses to check access.

## Permissions

User management and the administrative team registry are available only to `ADMIN`. A regular user can retrieve a list of teams within their scope.

## Where to find it

- In the application: `/users`.

## Further reading

- [Authentication](authentication.md)
- [Project management](../projects/project-management.md)
- [Role matrix](../../roles.md)
