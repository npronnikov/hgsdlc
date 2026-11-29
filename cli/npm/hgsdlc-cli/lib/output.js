'use strict';

const STATUS_COLORS = {
  OK: 32,
  OPTIONAL: 33,
  REQUIRED: 31,
};

function formatStatus(status, options = {}) {
  const label = `[${status}]`;
  const color = options.color ?? Boolean(process.stdout.isTTY && !process.env.NO_COLOR);
  const code = STATUS_COLORS[status];
  return color && code ? `\x1b[${code}m${label}\x1b[0m` : label;
}

function usage() {
  console.log(`Usage: hgsdlc <command> [options]

Commands:
  hgsdlc install             Install the CLI for the current user and run diagnostics
  hgsdlc uninstall           Remove the user-installed CLI while preserving application data
  hgsdlc run [options]       Start the application JAR
  hgsdlc logs                Show logs for the running application
  hgsdlc stop                Stop the application started by run
  hgsdlc configure [options] Configure application environment (PostgreSQL, encryption key, callback URL)
  hgsdlc setup [--agent id] Choose and install a coding agent (setup --help for details)
  hgsdlc doctor             Check local prerequisites
  hgsdlc update             Update hgsdlc CLI from the hgsdlc distribution server
  hgsdlc version, -v, --version    Show CLI version

Run options:
  --version <version>       App JAR version to run (default: latest)
  --port <port>             HTTP port for the application (default: 8080)

Run behavior:
  Checks for the latest app version; uses a verified local JAR if the server is unavailable.
  Downloads the first version automatically. Later updates ask for Yes / No in a terminal.
  Without a terminal, keeps the local version. Use --version <version> for CI deployments.
  hgsdlc update updates the CLI itself, not the application JAR.

Run examples:
  hgsdlc run
  hgsdlc run --version 7.8.9
  hgsdlc run --port 8081`);
}

function runUsage() {
  console.log(`Usage: hgsdlc run [options]

Options:
  --version <version>       App JAR version to run (default: latest)
  --port <port>             HTTP port for the application (default: 8080)
  -h, --help                Show this help

Behavior:
  Checks the remote version and falls back to a verified local JAR if unavailable.
  No usable local JAR and no reachable version: exits with an error.
  First download is automatic; later updates require Yes / No (Enter means No).
  Without a terminal, runs the local version without waiting for input.
  --version <version> runs or downloads exactly that version without prompting.

Examples:
  hgsdlc run
  hgsdlc run --version 7.8.9
  hgsdlc run --port 8081`);
}

function configureUsage() {
  console.log(`Usage: hgsdlc configure

Starts an interactive configuration chat.

Stores DB_URL, DB_USERNAME, DB_PASSWORD, HGSDLC_SECRET_STORE_ENCRYPTION_KEY and
HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL in ~/.hgsdlc/config.env.
The encryption key is required for backend startup (Base64-encoded 32 bytes).
Its input is hidden. Enter keeps the saved/environment key, or generates one
once if absent. Back up the key and reuse it for the same database.
Every variable from that file is passed to the application on 'hgsdlc run';
other KEY='value' lines you add manually are preserved and forwarded too.

Options:
  -h, --help                 Show this help`);
}

function die(message) {
  console.error(`hgsdlc: ${message}`);
  process.exit(1);
}

module.exports = {
  configureUsage,
  die,
  formatStatus,
  runUsage,
  usage,
};
