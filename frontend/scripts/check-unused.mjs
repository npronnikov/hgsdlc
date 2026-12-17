import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const knip = fileURLToPath(new URL('../node_modules/knip/bin/knip.js', import.meta.url));

function name(issue) {
  if (typeof issue?.name !== 'string') {
    throw new Error('Unrecognized Knip issue format');
  }
  return issue.name;
}

function issueKeys(report) {
  const keys = new Set(report.files.map((file) => `${file} | files`));
  for (const { file, owners, ...categories } of report.issues) {
    for (const [kind, items] of Object.entries(categories)) {
      const add = (symbol) => keys.add(`${file} | ${kind} | ${symbol}`);
      if (kind === 'duplicates') {
        items.forEach((group) => add(group.map(name).sort().join(', ')));
      } else if (kind === 'enumMembers' || kind === 'classMembers') {
        for (const [parent, members] of Object.entries(items)) {
          members.forEach((member) => add(`${parent}.${name(member)}`));
        }
      } else {
        items.forEach((item) => add(name(item)));
      }
    }
  }
  return [...keys].sort();
}

function analyze(args) {
  const result = spawnSync(process.execPath, [knip, '--reporter', 'json', '--no-exit-code', ...args], {
    cwd: root,
    encoding: 'utf8',
    maxBuffer: 10 * 1024 * 1024,
  });
  if (result.stderr) process.stderr.write(result.stderr);
  if (result.error || result.status !== 0) {
    throw result.error ?? new Error(`Knip failed (${result.status}): ${result.stdout}`);
  }
  return issueKeys(JSON.parse(result.stdout));
}

// Knip's normal mode includes tests while production mode detects code that only
// tests reach. Keep the two baselines independent and discard line/column metadata.
const current = {
  all: analyze([]),
  production: analyze(['--production']),
};

if (process.argv.includes('--report')) {
  console.log(JSON.stringify(current, null, 2));
} else {
  const baseline = JSON.parse(readFileSync(new URL('../knip-baseline.json', import.meta.url), 'utf8'));
  for (const [mode, issues] of Object.entries(current)) {
    const known = new Set(baseline[mode]);
    const introduced = issues.filter((issue) => !known.has(issue));
    const remaining = new Set(issues);
    const removed = baseline[mode].filter((issue) => !remaining.has(issue));
    console.log(`Knip ${mode}: ${issues.length - introduced.length} known, ${introduced.length} new, ${removed.length} resolved`);
    if (removed.length > 0) {
      console.log('Resolved issues may be removed from knip-baseline.json:');
      removed.forEach((issue) => console.log(`  ${issue}`));
    }
    if (introduced.length > 0) {
      console.error('New unused-code issues:');
      introduced.forEach((issue) => console.error(`  ${issue}`));
      process.exitCode = 1;
    }
  }
}
