import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const sources = [
  {
    alias: 'backend',
    url: 'https://github.com/npronnikov/multi-back.git',
    sha: '12b02e50f68db230c8410c0c77b4e2249b9a1eb9',
    probe: 'pom.xml',
    expectedText: '<project',
  },
  {
    alias: 'frontend',
    url: 'https://github.com/npronnikov/multi-front.git',
    sha: 'c150676edcbae3625b013db7f2ad8a9370dce1a7',
    probe: 'package.json',
    expectedText: '"scripts"',
  },
] as const;

function checkoutPinnedSource(root: string, source: typeof sources[number]): string {
  const path = join(root, source.alias);
  const run = (args: string[]) => execFileSync('git', args, {
    encoding: 'utf8',
    env: { ...process.env, GIT_TERMINAL_PROMPT: '0' },
    timeout: 90_000,
  }).trim();
  run(['init', '-q', '-b', 'main', path]);
  // The worker fetches from this local repository and needs the pinned commit's ancestry.
  run(['-C', path, 'fetch', source.url, source.sha]);
  run(['-C', path, 'update-ref', 'refs/heads/main', source.sha]);
  run(['-C', path, 'checkout', '-f', 'main']);
  expect(run(['-C', path, 'rev-parse', 'HEAD'])).toBe(source.sha);
  return `file://localhost${path}`;
}

test('public GitHub snapshots check out as two repositories in one Run without push', async ({ request }) => {
  test.setTimeout(240_000);
  const world = new World(request);
  const root = mkdtempSync(join(tmpdir(), 'hgsdlc-live-multirepo-'));
  try {
    const repositories = sources.map((source) => ({
      alias: source.alias,
      repo_url: checkoutPinnedSource(root, source),
      default_branch: 'main',
    }));
    await world.withProject({ repositories });
    await world.importFlow('smoke');
    await world.launchRun({ repositoryAliases: ['backend', 'frontend'], flowRepositoryAlias: 'backend' });
    await world.waitForFirstGate(60_000);

    const runRepositories = await world.runRepositories();
    expect(runRepositories).toHaveLength(2);
    for (const source of sources) {
      const checkedOut = runRepositories.find((repo) => repo.alias === source.alias);
      expect(checkedOut?.base_head_sha).toBe(source.sha);
      const file = await world.runFile(`${source.alias}/${source.probe}`);
      expect(file.content).toContain(source.expectedText);
    }
  } finally {
    if (world.runId && (await world.getRun()).status === 'waiting_gate') await world.cancelRun();
    rmSync(root, { recursive: true, force: true });
  }
});
