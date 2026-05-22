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
  hgsdlc configure [options] Configure PostgreSQL connection
  hgsdlc setup              Install required managed tools
  hgsdlc doctor             Check local prerequisites
  hgsdlc update             Update hgsdlc CLI from the hgsdlc distribution server
  hgsdlc version, -v, --version    Show CLI version

Run options:
  --version <version>       App JAR version to run (default: latest)
  --port <port>             HTTP port for the application (default: 8080)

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

Examples:
  hgsdlc run
  hgsdlc run --version 7.8.9
  hgsdlc run --port 8081`);
}

function configureUsage() {
  console.log(`Usage: hgsdlc configure

Starts an interactive configuration chat.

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
