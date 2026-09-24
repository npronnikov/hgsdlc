# Verification

Date: 2026-09-24

Created `cli/README.md` in Russian, covering installation/PATH, quick start, command aliases, JAR updates and offline behavior, exact versions for Jenkins, GigaCode setup/validation limits, H2/PostgreSQL configuration, user files, diagnostics, CLI update and uninstall.

Checks completed:

- Compared command examples and aliases against `main.js`, `output.js` and actual output of `node cli/npm/hgsdlc-cli/bin/hgsdlc.js --help`, `run --help`, and `configure --help`.
- Reviewed behavior against `commands.js`, `backend-jar.js`, `update-prompt.js`, `gigacode.js`, `self-install.js`, `paths.js`, `config.js`, `server.py` and existing user guides.
- Checked 7 Markdown links (including the GigaCode section anchor), 14 paired code blocks, final newline and trailing whitespace.
- Checked that proposed but unsupported commands are absent; examples contain placeholders rather than real credentials.
- `git diff --check`: passed.
- `openspec validate add-cli-usage-readme --strict`: passed; zero spec deltas accepted via `skip_specs: true`.
- Compared SHA-256 checksums of all 16 previously changed files outside this change: unchanged.

Only documentation was written. No installation, setup, application launch, backend/frontend build, test suite, commit, release or deployment was performed. Design remains deliberately omitted as recorded in tasks.md; apply instructions allow the documentation tasks to proceed.
