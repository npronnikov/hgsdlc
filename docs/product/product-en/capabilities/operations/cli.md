---
key: capabilities/operations/cli
title: User CLI
group: Installation and operations
order: 32
status: implemented
last_updated: 2026-12-12
id: OPS-001
domain: operations
---

# User CLI

The CLI is useful if you want to run a prebuilt HG SDLC distribution without building from source. A few commands let you check the environment, start the application, view its log, and stop it.

## Before you begin

Prepare Node.js 18+ and npm, Java 21+, Git, a distribution server URL, PostgreSQL, and a worker workspace. On Linux and WSL, set up the process supervisor. For a quick H2 check, supply an explicit JDBC URL. [Configure the application for CLI use](../../../../user-guide/getting-started/cli-installation.md)

## How it works

1. Obtain the distribution server address from your administrator and run the CLI installation command provided there.
2. Run `hgsdlc doctor` to check the environment.
3. Save your PostgreSQL settings and encryption key with `hgsdlc configure`. If you use GigaCode, set it up with `hgsdlc setup`.
4. Run `hgsdlc run`. The CLI selects and verifies the JAR, starts Java, and waits for the application health check to respond.
5. Use `hgsdlc logs` to view the log and `hgsdlc stop` to stop the application.

## Versions and updates

- `hgsdlc update` updates the CLI itself; the application JAR is selected during `hgsdlc run`.
- On the first installation, a usable JAR is downloaded automatically.
- If a new version is detected in an interactive terminal, the CLI offers an update; the default response is to keep the local version.
- Without an interactive terminal, a usable local JAR is launched when available, without waiting for an answer. A verified local copy can also be launched when the server is unavailable.
- `hgsdlc run --version <version>` uses exactly the specified published version, without substituting another build.
- A download or verification error for an accepted update terminates the command; the previous verified JAR is retained.
- `run` does not restart an already running process: run `stop` first.

## Connecting an agent

GigaCode is not required to start the application: `run` does not install or check it. `setup` prepares GigaCode separately; agent authentication and runtime configuration remain mandatory for AI workflows that use it. Other supported CLI/ACP adapters are installed separately.

## Parameters and result

- Parameters: distribution URL, application version, port, and database settings.
- Result: an installed CLI and a managed local application process with configuration, cache, and logs in the user directory.

## Further reading

- [Detailed CLI guide](../../../../../cli/README.md)
- [Installing through the CLI](../../../../user-guide/getting-started/cli-installation.md)
- [AI agent connections](../integrations/platform-connections.md)
