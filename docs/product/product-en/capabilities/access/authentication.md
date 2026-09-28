---
key: capabilities/access/authentication
title: Authentication and sessions
group: Access
order: 9
status: implemented
last_updated: 2026-09-25
id: ACC-001
domain: access
---

# Authentication and sessions

Sign in with your account to work with projects and runs. Your assigned roles determine the actions available to you, and your team determines access to projects.

## Who can use it

Everyone working through the platform interface needs to sign in. External systems use API keys and are covered in [External API and webhooks](../integrations/webhooks-external-api.md).

## Before you begin

- The account is active and has a password.
- The user submits a username and password on the sign-in page.

## How it works

1. Open the sign-in page and enter your username and password.
2. After sign-in, HG SDLC loads your profile and the sections available to you.
3. Work with projects: the server checks permissions on every request.
4. Sign out when you finish. The session token becomes invalid.

## Things to consider

- Invalid credentials do not reveal whether the user exists.
- An expired or invalid token requires authentication again.
- An inactive account cannot obtain a new session.

## Parameters and result

- Parameters: username and password.
- Result: a session token and the current user's profile with roles and team scope.

## Permissions

Sign-in does not require an active session. All product features require authentication, except health/version checks and integration requests protected separately.

## Where to find it

- In the application: `/login`.

## Further reading

- [Roles and permissions](../../roles.md)
- [User and team management](user-team-management.md)
