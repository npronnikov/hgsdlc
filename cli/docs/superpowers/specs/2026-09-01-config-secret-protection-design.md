# Configuration Secret Protection Design

## Goal

Prevent PostgreSQL passwords from appearing in terminal output and guarantee restrictive permissions without risking the existing configuration during a failed write.

## Prompt Behavior

`DB_URL` and `DB_USERNAME` keep their current prompt behavior. `DB_PASSWORD` never includes its value in a prompt, status message, or error. When a password is already present, the prompt displays only `[configured]`; pressing Enter preserves it. On first configuration, pressing Enter keeps the existing default password behavior.

In a TTY, password input is read without echoing characters. With piped stdin, the CLI consumes the password without repeating it to stdout or stderr. The prompt logic will accept injected input/output streams so its visible behavior can be tested without logging secrets.

## Atomic Configuration Writes

`writeConfig` serializes the complete configuration to a unique temporary file in `~/.hgsdlc`, created with mode `0600`. It then atomically renames that file over `config.env` and explicitly applies mode `0600` to the result. This corrects permissions when replacing an existing `0644` file.

If serialization, write, or rename fails, the temporary file is removed and the previous `config.env` remains intact. Windows keeps the same flow even though POSIX mode bits are not enforced by the platform.

## Tests

Tests will verify that old and newly entered passwords never appear in command output, Enter preserves an existing password, a new password is stored correctly, an existing permissive file becomes `0600`, and a simulated write failure preserves the old file. `server.py` remains unchanged.
